package cz.soukr.lria

import android.app.KeyguardManager
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Volání jádra, která Android v Java API nemá (`src/main/jni/usbctl.c`). */
object UsbControl {
    external fun reset(fd: Int): Int
    external fun attachDriver(fd: Int, iface: Int): Int
}

/**
 * Softwarové přepojení čtečky po výpadku. Když linka spadne, jádro označí disk za `offline or changed` a karta nečte,
 * dokud se nezaloží znovu. Appka proto čtečku na chvíli vezme systému (odpojí se ovladač úložiště) a zase ji vrátí;
 * Android pak kartu připojí jako po novém zapojení. Kartě se neposílá žádný příkaz, nic se z ní takhle nečte
 * a nic se na ni nezapisuje. Kdy co zkusit, rozhoduje [RecoveryPlan].
 */
object ReaderRecovery {
    private const val KEY = "auto_reconnect"
    private const val POLL_MS = 3_000L
    /** Událost do téhle doby po kroku je jeho následek, ne nový výpadek. */
    private const val AFTERMATH_MS = 15_000L

    /** Kolik oprav právě probíhá; zkušební čtení a hlášení ztráty karty mezitím mlčí. */
    private val sessions = java.util.concurrent.atomic.AtomicInteger()
    private val busy = AtomicBoolean(false)
    @Volatile private var lastStepAt = 0L

    /** Kolikrát se od startu appky karta po přepojení zase rozečetla. */
    @Volatile var recovered = 0
        private set

    val active: Boolean get() = sessions.get() > 0 || busy.get()

    /** Čtečka právě mizí a vrací se kvůli appce, ne kvůli výpadku. */
    val causedByApp: Boolean get() = busy.get() || (lastStepAt != 0L && SystemClock.elapsedRealtime() - lastStepAt < AFTERMATH_MS)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean(KEY, true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit { putBoolean(KEY, on) }

    private fun state(ctx: Context, uuid: String?): RecoveryState {
        val usb = ctx.getSystemService(UsbManager::class.java)
        val readers = UsbPing.massStorage(usb)
        val volumes = VolumeFinder.removable(ctx).map { it.uuid }
        return RecoveryState(
            readers = readers.size,
            access = readers.isNotEmpty() && readers.all { usb.hasPermission(it) },
            mounted = uuid in volumes,
            otherVolumes = volumes.any { it != uuid },
            locked = ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked,
        )
    }

    /** Jeden výpadek jedné karty. [tick] se volá opakovaně, dokud karta nečte; nečeká, krok běží ve vlastním vlákně. */
    class Attempt(private val ctx: Context, private val uuid: String) : AutoCloseable {
        private val plan = RecoveryPlan(enabled(ctx))
        private val started = SystemClock.elapsedRealtime()
        private var advice: RecoveryAdvice? = null

        init { sessions.incrementAndGet() }

        fun tick(): RecoveryAdvice {
            if (busy.get()) return RecoveryAdvice.RECONNECTING
            val d = plan.next(SystemClock.elapsedRealtime(), state(ctx, uuid))
            if (d.advice != advice) {
                advice = d.advice
                ReaderEvents.log(ctx, "reader recovery: " + when (d.advice) {
                    RecoveryAdvice.RECONNECTING -> "trying to reconnect the reader by software"
                    RecoveryAdvice.UNLOCK -> "the phone is locked, Android mounts the card only after it is unlocked"
                    RecoveryAdvice.ALLOW_ACCESS -> "no USB access to the reader, cannot reconnect it"
                    RecoveryAdvice.REPLUG -> "cannot help (off, no reader, more storage devices, or ${RecoveryPlan.MAX_TRIES} tries used); replug by hand"
                })
                // Dialog systému se ukáže nejvýš jednou za připojení čtečky.
                if (d.advice == RecoveryAdvice.ALLOW_ACCESS) UsbPing.requestIfNeeded(ctx)
            }
            if (d.step != RecoveryStep.WAIT && busy.compareAndSet(false, true)) {
                thread(name = "reader-recovery", isDaemon = true) {
                    try { cycle(ctx, d.step, "try ${plan.tries}") } finally {
                        plan.stepDone(SystemClock.elapsedRealtime())
                        busy.set(false)
                    }
                }
            }
            return d.advice
        }

        /** Karta zase čte. */
        fun succeeded() {
            val s = (SystemClock.elapsedRealtime() - started) / 1000
            if (plan.tries > 0) recovered++
            ReaderEvents.log(ctx, if (plan.tries > 0) "reader recovery: card reads again after $s s, software reconnects used: ${plan.tries}"
                else "reader recovery: card reads again after $s s without a software reconnect")
        }

        override fun close() { sessions.decrementAndGet() }
    }

    /**
     * Oprava mimo import, volá ji zkušební čtení. Blokuje, dokud karta nečte, nebo dokud se nedá pomoct. Na odemčení
     * telefonu a povolení přístupu čeká bez limitu ([tellUser] o tom dá jednou vědět). Vrací `null` při úspěchu
     * nebo když práci převzal import, jinak radu pro uživatele.
     */
    fun repairIdle(
        ctx: Context, uuid: String, maxMs: Long, giveUp: () -> Boolean, tellUser: (RecoveryAdvice) -> Unit, readable: () -> Boolean,
    ): RecoveryAdvice? =
        Attempt(ctx, uuid).use { a ->
            var until = SystemClock.elapsedRealtime() + maxMs
            var advice = RecoveryAdvice.RECONNECTING
            while (SystemClock.elapsedRealtime() < until && !giveUp()) {
                if (readable()) { a.succeeded(); return null }
                val was = advice
                advice = a.tick()
                if (advice == RecoveryAdvice.REPLUG) return advice
                if (advice != RecoveryAdvice.RECONNECTING) {
                    if (advice != was) tellUser(advice)
                    until = SystemClock.elapsedRealtime() + maxMs
                }
                Thread.sleep(POLL_MS)
            }
            if (giveUp()) null else RecoveryAdvice.REPLUG
        }

    /** Ruční přepojení z Reader diagnostics: ověří na zdravé kartě, že to na telefonu vůbec funguje. Vrací text výsledku. */
    fun manual(ctx: Context): String {
        val uuid = VolumeFinder.removable(ctx).singleOrNull()?.uuid
        val s = state(ctx, uuid)
        val refusal = when {
            DisconnectAlert.shouldAlert(ImportState.progress) -> "an import is running"
            s.readers == 0 -> "no reader is connected"
            s.readers > 1 || s.otherVolumes -> "more than one storage device is connected"
            !s.access -> "allow reader access first"
            sessions.get() > 0 || !busy.compareAndSet(false, true) -> "a reconnect is already running"
            else -> null
        }
        if (refusal != null) return "Not reconnected: $refusal."
        val from = SystemClock.elapsedRealtime()
        var gone = false
        try {
            cycle(ctx, RecoveryStep.REPLUG, "manual") { gone = uuid != null && VolumeFinder.removable(ctx).none { it.uuid == uuid } }
            while (SystemClock.elapsedRealtime() - from < 30_000) {
                val back = VolumeFinder.removable(ctx).singleOrNull()?.uuid
                // Bez zmizení svazku by „karta je zpět" mohl být jen starý stav.
                if (gone && back != null) {
                    val text = "The reader was reconnected, card back after ${(SystemClock.elapsedRealtime() - from) / 1000} s."
                    ReaderEvents.log(ctx, "reader recovery: $text")
                    return text
                }
                if (!gone && uuid != null && back == null) gone = true
                if (uuid == null && back != null) gone = true
                Thread.sleep(300)
            }
        } finally { busy.set(false) }
        val text = if (gone) "The card did not come back within 30 s. Unlock the phone or replug the reader." else "The card did not react to the reconnect."
        ReaderEvents.log(ctx, "reader recovery: $text")
        return text
    }

    /** Vezme čtečku systému a vrátí ji. Nikdy nevyhodí výjimku; výsledek zapíše do časové osy. */
    private fun cycle(ctx: Context, step: RecoveryStep, why: String, taken: () -> Unit = {}) {
        val from = SystemClock.elapsedRealtime()
        lastStepAt = from
        val result = try { cycleChecked(ctx, step, taken) } catch (e: Throwable) { "error: ${CardProbe.causeChain(e)}" }
        lastStepAt = SystemClock.elapsedRealtime()
        ReaderEvents.log(ctx, "reader recovery ($why, ${if (step == RecoveryStep.RESET) "with port reset" else "driver only"}): $result, took ${lastStepAt - from} ms")
    }

    private fun cycleChecked(ctx: Context, step: RecoveryStep, taken: () -> Unit): String {
        val usb = ctx.getSystemService(UsbManager::class.java)
        val device = UsbPing.massStorage(usb).singleOrNull() ?: return "no single reader"
        val iface = (0 until device.interfaceCount).map { device.getInterface(it) }
            .first { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
        // Bez knihovny funguje aspoň základní přepojení přes API Androidu.
        val native = runCatching { System.loadLibrary("usbctl") }.isSuccess
        val c = usb.openDevice(device) ?: return "cannot open the reader"
        try {
            val notes = mutableListOf<String>()
            val claimed = c.claimInterface(iface, true)   // odpojí ovladač jádra, svazek karty zmizí
            notes += if (claimed) "taken over" else "take-over refused"
            try {
                if (claimed) {
                    Thread.sleep(1_000)
                    taken()
                    if (step == RecoveryStep.RESET && native) {
                        val e = UsbControl.reset(c.fileDescriptor)
                        notes += if (e == 0) "port reset done" else "port reset errno $e"
                        Thread.sleep(2_000)
                    }
                }
            } finally {
                // Vrácení musí proběhnout vždycky, jinak by karta zůstala pro Android odpojená.
                if (claimed) notes += if (c.releaseInterface(iface)) "released" else "release failed"
                if (native) {
                    val e = UsbControl.attachDriver(c.fileDescriptor, iface.id)
                    notes += when (e) {
                        0 -> "driver attached"
                        android.system.OsConstants.EBUSY -> "driver already back"
                        else -> "driver attach errno $e"
                    }
                }
            }
            return notes.joinToString(", ")
        } finally {
            c.close()
        }
    }
}
