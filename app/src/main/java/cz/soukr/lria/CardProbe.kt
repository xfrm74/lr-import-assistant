package cz.soukr.lria

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.os.storage.StorageManager

/**
 * Zkušební čtení karty: každých několik sekund přečte 4 KB jednoho souboru na kartě a do časové osy zapíše jen změnu
 * (čte se / přestalo se číst a s jakou chybou). Pozná tak čtečku, která zůstane připojená, ale přestane odpovídat
 * (Android o tom jinak nic nehlásí). Zároveň drží čtečku vzhůru; v logu je vidět, jestli to pomohlo.
 *
 * Čte se z největšího souboru, aby odpověď nepřišla z mezipaměti systému. Při selhání přijde upozornění se zvukem:
 * log jádra se rychle přepisuje, takže hlášení chyby je potřeba pořídit hned.
 */
class CardProbe(private val ctx: Context) {
    private class State(var source: FileSource? = null, var name: String = "", var since: Long = 0, var lastOk: Long = 0, var note: String? = null,
        var size: Long = 0, var reads: Int = 0, var maxMs: Long = 0, var beat: Long = 0) { val logic = ProbeLogic() }

    private val states = HashMap<String, State>()

    fun tick() {
        try { tickChecked() } catch (e: InterruptedException) { throw e } catch (e: Exception) { ReaderEvents.log(ctx, "card probe error: ${causeChain(e)}") }
    }

    private fun tickChecked() {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val uuids = sm.storageVolumes.filter { it.isRemovable && it.state == "mounted" }.mapNotNull { it.uuid }
        // Karta zmizela (odpojená čtečka): upozornění na chybu čtení už neplatí.
        if ((states.keys - uuids.toSet()).isNotEmpty()) {
            ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        }
        states.keys.retainAll(uuids.toSet())
        if (uuids.isEmpty()) last = null
        val changes = uuids.map { uuid ->
            val st = states.getOrPut(uuid) { State() }
            val failure = arrayOfNulls<Exception>(1)
            val result = read(uuid, st, failure)
            val change = st.logic.step(result)
            report(uuid, st, change, failure[0])
            change
        }
        when (ProbeLogic.outcome(changes)) {
            TickOutcome.OK -> last = Last(true, SystemClock.elapsedRealtime())
            TickOutcome.FAILED -> last = Last(false, SystemClock.elapsedRealtime())
            TickOutcome.IDLE -> {}   // trvající chyba: zůstává čas prvního selhání
        }
        ExposureTracker.record(ctx, ProbeLogic.outcome(changes))
    }

    /** Přečte 4 KB z náhodného místa souboru; příčinu chyby uloží do [failure]. */
    private fun read(uuid: String, st: State, failure: Array<Exception?>): ProbeResult {
        val tree = CardAccess.treeUri(ctx, uuid)
        if (tree == null) { note(uuid, st, "no access granted to this card, nothing to read"); return ProbeResult.SKIPPED }
        val before = readers()
        try {
            if (st.source == null) pick(tree, st)
            val source = st.source
            if (source == null) { note(uuid, st, "no readable file (4 KB or larger) found on the card yet"); return ProbeResult.SKIPPED }
            val t0 = SystemClock.elapsedRealtime()
            source.openStream().use { i ->
                // Jiné místo souboru při každém čtení, aby odpověď nepřišla z mezipaměti systému.
                val max = (st.size - 4096).coerceAtLeast(0)
                if (max > 0) i.skip(kotlin.random.Random.nextLong(max + 1))
                i.read(ByteArray(4096))
            }
            val ms = SystemClock.elapsedRealtime() - t0
            st.reads++; st.maxMs = maxOf(st.maxMs, ms)
            if (ms >= 3_000) ReaderEvents.log(ctx, "card probe $uuid: slow read, $ms ms (${st.name})")
            return ProbeResult.OK
        } catch (e: Exception) {
            failure[0] = e
            if (st.logic.ok == false) return ProbeResult.FAILED
            // Vytažení čtečky uprostřed čtení skončí stejnou chybou; systém ho ale do chvíle nahlásí jako odpojení.
            Thread.sleep(GONE_WAIT_MS)
            // Jiné jméno zařízení = mezitím zmizela a vrátila se; to zapíše ReaderMonitor jako DROPPED.
            val after = readers()
            if (after.isEmpty() || after != before) {
                note(uuid, st, "read failed because the reader was disconnected: ${causeChain(e)}")
                return ProbeResult.GONE
            }
            return ProbeResult.FAILED
        }
    }

    private fun readers() = UsbPing.massStorage(ctx.getSystemService(UsbManager::class.java)).map { it.deviceName }.toSet()

    private fun report(uuid: String, st: State, change: ProbeChange, failure: Exception?) {
        val now = SystemClock.elapsedRealtime()
        when (change) {
            ProbeChange.FIRST_OK, ProbeChange.RECOVERED, ProbeChange.STILL_OK -> {
                if (change == ProbeChange.FIRST_OK) ReaderEvents.log(ctx, "card probe $uuid: reading OK (${st.name})")
                if (change == ProbeChange.RECOVERED) ReaderEvents.log(ctx, "card probe $uuid: reading OK (${st.name}) after ${(now - st.since) / 1000} s of failure")
                st.lastOk = now
                // Pravidelný záznam, aby bylo vidět, že zkušební čtení běží (jinak se zapisuje jen změna).
                if (now - st.beat >= 5 * 60_000L) {
                    if (st.beat > 0) ReaderEvents.log(ctx, "card probe $uuid: still OK, ${st.reads} reads, slowest ${st.maxMs} ms (${st.name})")
                    st.beat = now; st.reads = 0; st.maxMs = 0
                }
            }
            ProbeChange.FAILED -> {
                FailureRecord.begin(ctx)
                val trail = ReaderEvents.trail.snapshot()
                val vol = ctx.getSystemService(StorageManager::class.java).storageVolumes.firstOrNull { it.uuid == uuid }?.state ?: "absent"
                ReaderEvents.log(ctx, "card probe $uuid: reading FAILED after ${if (st.lastOk > 0) (now - st.lastOk) / 1000 else 0} s of OK, " +
                    "file ${st.name}: ${failure?.let { causeChain(it) }}; volume state: $vol; ${ReaderEvents.sinceAttach(now)}")
                PowerTrail.format(trail, System.currentTimeMillis()).forEach { ReaderEvents.log(ctx, it) }
                // Odpovídá čtečka ještě na úrovni USB? Hned a pak ještě jednou po chvíli (stav se může změnit).
                UsbPing.run(ctx, "at read failure")
                Thread({ try { Thread.sleep(20_000); UsbPing.run(ctx, "20 s after failure") } catch (_: InterruptedException) {} }, "usb-ping").apply { isDaemon = true; start() }
                st.since = now; st.beat = 0
                st.source = null   // příště se vybere soubor znovu (po přepojení se může změnit)
                alert()
            }
            ProbeChange.STILL_FAILED, ProbeChange.NONE -> {}
        }
    }

    /** Do osy zapíše důvod, proč se nic nečte, jednou za jeho výskyt (ne každých 16 s). */
    private fun note(uuid: String, st: State, text: String) {
        if (st.note != text) { st.note = text; ReaderEvents.log(ctx, "card probe $uuid: $text") }
    }

    private fun alert() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val channel = AlertSound.channelId(ctx, AlertSound.READ_FAILURE)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = "Take a bug report now (Developer options), then unplug the reader and plug it in again."
        nm.notify(NOTIF_ID, Notification.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Card stopped reading")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .build())
    }

    private fun pick(tree: android.net.Uri, st: State) {
        largestFile(DocumentNode.root(ctx.contentResolver, tree))?.let { use(st, it) }
    }

    private fun use(st: State, n: FsNode) { st.source = n.source(); st.name = n.name; st.size = n.size; st.note = null }

    /** Poslední výsledek zkušebního čtení; u chyby čas prvního selhání. */
    class Last(val ok: Boolean, val at: Long)

    companion object {
        @Volatile var last: Last? = null
            private set

        private const val NOTIF_ID = 1100
        private const val GONE_WAIT_MS = 1_500L

        /**
         * Největší soubor (≥ 4 KB) z nejvýš [maxDirs] složek, procházených do šířky; DCIM jde první.
         * Omezuje se počet složek, ne souborů, jinak by plná složka fotek zakryla videa jinde na kartě.
         */
        fun largestFile(root: FsNode, maxDirs: Int = 60): FsNode? {
            val queue = ArrayDeque<FsNode>()
            queue.add(root)
            var listed = 0
            var best: FsNode? = null
            while (queue.isNotEmpty() && listed++ < maxDirs) {
                // Složka, kterou systém nevypíše (např. chráněná), nesmí zkušební čtení označit za chybu karty.
                val nodes = try { queue.removeFirst().children() } catch (_: FolderNotListed) { continue }
                val (dirs, files) = nodes.partition { it.isDirectory }
                queue.addAll(dirs.sortedByDescending { it.name == "DCIM" })
                for (f in files) if (f.size >= 4096 && f.size > (best?.size ?: 0)) best = f
            }
            return best
        }

        /** Text výjimky včetně příčin, např. `IOException: I/O error <- ErrnoException: read failed: EIO`. */
        fun causeChain(e: Throwable): String = generateSequence(e) { it.cause }.take(4)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
    }
}
