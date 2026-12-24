package cz.soukr.lria

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.storage.StorageManager

/**
 * Sledování čtečky a karty: broadcasty systému, 2sekundová záloha (seznam USB zařízení a svazků, vzorek napájení)
 * a zvlášť 16sekundové probe čtení karty. Probe má vlastní vlákno, protože čtení z umrlé čtečky může viset a nesmí
 * zastavit vzorkování napájení ani zápis událostí. Vlákna záměrně nedrží telefon vzhůru (wake lock by změnil odběr,
 * a tím i to, co se měří); výpadky sledování pozná a zapíše [PauseDetector].
 */
object ReaderMonitor {
    private const val SAMPLE_MS = 2_000L
    private const val PROBE_MS = 16_000L
    private var started = false

    /** Volá se z obrazovky i z [UsbNoticeListener], který systém po ukončení appky nebo restartu telefonu sám připojí. */
    @Synchronized fun start(appContext: Context) {
        if (started) return
        started = true
        val ctx = appContext.applicationContext
        ExitReasons.log(ctx)
        ReaderEvents.log(ctx, "monitoring started")
        registerReceivers(ctx)
        startSampler(ctx)
        startProbe(ctx)
    }

    private fun registerReceivers(ctx: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val extra = when (i.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED ->
                        i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.let { " " + ReaderDiagnostics.describe(it) }.orEmpty()
                    Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_UNMOUNTED,
                    Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_CHECKING -> " ${i.data}"
                    else -> ""
                }
                val name = when (i.action) {
                    Intent.ACTION_MEDIA_BAD_REMOVAL -> "BAD_REMOVAL (card pulled without unmounting)"
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> "USB device removed (broadcast)"
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> "USB device attached (broadcast)"
                    else -> i.action.orEmpty().substringAfterLast('.')
                }
                if (i.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && UsbPing.massStorage(c.getSystemService(UsbManager::class.java)).isNotEmpty())
                    ReaderEvents.attachedAt = SystemClock.elapsedRealtime()
                ReaderEvents.log(c, name + extra)
            }
        }
        val usbF = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        val mediaF = IntentFilter().apply {
            listOf(Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_UNMOUNTED,
                Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_CHECKING).forEach { addAction(it) }
            addDataScheme("file")
        }
        val powerF = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW); addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ctx.registerReceiver(receiver, usbF, Context.RECEIVER_EXPORTED)
        ctx.registerReceiver(receiver, mediaF, Context.RECEIVER_EXPORTED)
        ctx.registerReceiver(receiver, powerF, Context.RECEIVER_EXPORTED)
        ctx.getSystemService(PowerManager::class.java).addThermalStatusListener(ctx.mainExecutor) { s -> ReaderEvents.log(ctx, "thermal status changed to $s") }
    }

    /** Rezerva k broadcastům (část z nich systém jen aktivitám nedoručí) a vzorkování napájení pro `power trail`. */
    private fun startSampler(ctx: Context) {
        Thread({
            val usb = ctx.getSystemService(UsbManager::class.java)
            val sm = ctx.getSystemService(StorageManager::class.java)
            val pauses = PauseDetector()
            val drops = DropDetector()
            var waitingSince = 0L   // čtečka je připojená, telefon zamčený a karta chybí (-1 = už zapsáno)
            var readers = UsbPing.massStorage(usb).map { it.deviceName }.toSet()
            var devices = usb.deviceList.mapValues { ReaderDiagnostics.describe(it.value) }
            var vols = sm.storageVolumes.filter { it.isRemovable }.associate { (it.uuid ?: it.getDescription(ctx)) to it.state }
            while (true) {
                try {
                    Thread.sleep(SAMPLE_MS)
                    pauses.tick(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())?.let { ReaderEvents.log(ctx, it) }
                    runCatching {
                        val s = PowerTrail.sample(ctx)
                        ReaderEvents.trail.add(s)
                        ReaderEvents.notePower(UsbPower.source(s.plugged))
                    }
                    // Rezerva k broadcastu o připojení; ten bývá o až 2 s přesnější, proto se jeho čas nepřepisuje.
                    val attached = UsbPing.massStorage(usb)
                    val nr = attached.map { it.deviceName }.toSet()
                    if ((nr - readers).isNotEmpty() && SystemClock.elapsedRealtime() - ReaderEvents.attachedAt > 10_000) ReaderEvents.attachedAt = SystemClock.elapsedRealtime()
                    if (nr.isEmpty() && readers.isNotEmpty()) ReaderEvents.attachedAt = 0L
                    readers = nr
                    drops.tick(SystemClock.elapsedRealtime(), attached.associate { it.deviceName to UsbPing.id(it) })?.let { gap ->
                        if (ReaderRecovery.causedByApp) { UsbPing.inheritLinks(ctx); ReaderEvents.log(ctx, "the reader signed in again after the software reconnect") }
                        else onDrop(ctx, gap)
                    }
                    UsbPing.keepLinks(attached)
                    val nd = usb.deviceList.mapValues { ReaderDiagnostics.describe(it.value) }
                    (nd.keys - devices.keys).forEach { ReaderEvents.log(ctx, "USB device appeared: ${nd[it]}") }
                    (devices.keys - nd.keys).forEach { ReaderEvents.log(ctx, "USB device disappeared: ${devices[it]}"); if (!ReaderRecovery.active) DisconnectAlert.maybe(ctx, "The card reader") }
                    if ((nd.keys - devices.keys).isNotEmpty() && !ReaderRecovery.active) DisconnectAlert.clear(ctx)
                    devices = nd
                    val nv = sm.storageVolumes.filter { it.isRemovable }.associate { (it.uuid ?: it.getDescription(ctx)) to it.state }
                    for ((k, st) in nv) if (vols[k] != st) ReaderEvents.log(ctx, "card volume $k: ${vols[k] ?: "absent"} -> $st")
                    for (k in vols.keys - nv.keys) { ReaderEvents.log(ctx, "card volume $k: ${vols[k]} -> absent"); if (!ReaderRecovery.active) DisconnectAlert.maybe(ctx, "The card") }
                    vols = nv
                    val locked = ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked
                    if (nr.isEmpty() || nv.isNotEmpty() || !locked) waitingSince = 0L
                    else if (waitingSince == 0L) waitingSince = SystemClock.elapsedRealtime()
                    else if (waitingSince > 0 && SystemClock.elapsedRealtime() - waitingSince > 10_000) {
                        waitingSince = -1L
                        ReaderEvents.log(ctx, "the reader is connected but the card is not mounted and the phone is locked; unlock the phone once, nothing is measured until then")
                    }
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Exception) {
                    // sledování nesmí shodit appku
                }
            }
        }, "reader-events").apply { isDaemon = true; start() }
    }

    /** Čtečka zmizela a hned se vrátila. Zapíše se s průběhem napájení, stejně jako chyba čtení. */
    private fun onDrop(ctx: Context, gapMs: Long) {
        ReaderEvents.noteDrop()
        UsbPing.inheritLinks(ctx)
        FailureRecord.begin(ctx)
        ReaderEvents.log(ctx, "reader DROPPED off USB and came back within ${(gapMs + 999) / 1000} s (by itself, or a very quick replug)")
        PowerTrail.format(ReaderEvents.trail.snapshot(), System.currentTimeMillis()).forEach { ReaderEvents.log(ctx, it) }
        ExposureTracker.dropped(ctx)
    }

    private fun startProbe(ctx: Context) {
        Thread({
            val probe = CardProbe(ctx)
            while (true) {
                try {
                    Thread.sleep(PROBE_MS)
                    probe.tick()
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Exception) {
                    // probe nesmí shodit appku
                }
            }
        }, "card-probe").apply { isDaemon = true; start() }
    }
}
