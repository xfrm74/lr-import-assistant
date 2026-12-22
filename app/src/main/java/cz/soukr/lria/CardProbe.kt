package cz.soukr.lria

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
    private class State(var source: FileSource?, var name: String, var ok: Boolean?, var since: Long, var lastOk: Long, var note: String? = null,
        var size: Long = 0, var reads: Int = 0, var maxMs: Long = 0, var beat: Long = 0)

    private val states = HashMap<String, State>()

    fun tick() {
        try { tickChecked() } catch (e: Exception) { ReaderEvents.log(ctx, "card probe error: ${causeChain(e)}") }
    }

    private fun tickChecked() {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val uuids = sm.storageVolumes.filter { it.isRemovable && it.state == "mounted" }.mapNotNull { it.uuid }
        // Karta zmizela (odpojená čtečka): upozornění na chybu čtení už neplatí.
        if ((states.keys - uuids.toSet()).isNotEmpty()) {
            ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        }
        states.keys.retainAll(uuids.toSet())
        var okCount = 0
        var newFailure = false
        for (uuid in uuids) {
            val st = states.getOrPut(uuid) { State(null, "", null, 0, 0) }
            val tree = CardAccess.treeUri(ctx, uuid)
            if (tree == null) { note(uuid, st, "no access granted to this card, nothing to read"); continue }
            val now = System.currentTimeMillis()
            val failure: Exception? = try {
                if (st.source == null) pick(uuid, tree, st)
                val t0 = System.currentTimeMillis()
                st.source?.openStream()?.use { i ->
                    // Jiné místo souboru při každém čtení, aby odpověď nepřišla z mezipaměti systému.
                    val max = (st.size - 4096).coerceAtLeast(0)
                    if (max > 0) i.skip(kotlin.random.Random.nextLong(max + 1))
                    i.read(ByteArray(4096))
                }
                val ms = System.currentTimeMillis() - t0
                st.reads++; st.maxMs = maxOf(st.maxMs, ms)
                if (ms >= 3_000) ReaderEvents.log(ctx, "card probe $uuid: slow read, $ms ms (${st.name})")
                null
            } catch (e: Exception) {
                e
            }
            if (st.source == null && failure == null) { note(uuid, st, "no readable file (4 KB or larger) found on the card yet"); continue }
            if (failure == null) {
                if (st.ok != true) ReaderEvents.log(ctx, "card probe $uuid: reading OK (${st.name})" +
                    if (st.ok == false) " after ${(now - st.since) / 1000} s of failure" else "")
                if (st.ok != true) st.since = now
                st.ok = true; st.lastOk = now
                okCount++
                // Pravidelný záznam, aby bylo vidět, že zkušební čtení běží (jinak se zapisuje jen změna).
                if (now - st.beat >= 5 * 60_000L) {
                    if (st.beat > 0) ReaderEvents.log(ctx, "card probe $uuid: still OK, ${st.reads} reads, slowest ${st.maxMs} ms (${st.name})")
                    st.beat = now; st.reads = 0; st.maxMs = 0
                }
            } else if (st.ok != false) {
                newFailure = true
                FailureRecord.begin(ctx, now)
                val vol = sm.storageVolumes.firstOrNull { it.uuid == uuid }?.state ?: "absent"
                ReaderEvents.log(ctx, "card probe $uuid: reading FAILED after ${if (st.lastOk > 0) (now - st.lastOk) / 1000 else 0} s of OK, " +
                    "file ${st.name}: ${causeChain(failure)}; volume state: $vol; ${ReaderEvents.sinceAttach()}")
                // Odpovídá čtečka ještě na úrovni USB? Hned a pak ještě jednou po chvíli (stav se může změnit).
                PowerTrail.format(ReaderEvents.trail.snapshot(), System.currentTimeMillis()).forEach { ReaderEvents.log(ctx, it) }
                UsbPing.run(ctx, "at read failure")
                Thread({ try { Thread.sleep(20_000); UsbPing.run(ctx, "20 s after failure") } catch (_: InterruptedException) {} }, "usb-ping").apply { isDaemon = true; start() }
                st.ok = false; st.since = now; st.beat = 0
                st.source = null   // příště se vybere soubor znovu (po přepojení se může změnit)
                alert()
            }
        }
        // Statistika expozice: jednou za tik, ne za kartu. Po chybě i bez čitelné karty se měření přeruší.
        when {
            newFailure -> ExposureTracker.failed(ctx, System.currentTimeMillis())
            okCount > 0 -> ExposureTracker.ok(ctx, System.currentTimeMillis())
            else -> ExposureTracker.idle(ctx)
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

    private fun pick(uuid: String, tree: android.net.Uri, st: State) {
        largestFile(DocumentNode.root(ctx.contentResolver, tree))?.let { use(st, it) }
    }

    private fun use(st: State, n: FsNode) { st.source = n.source(); st.name = n.name; st.size = n.size; st.note = null }

    companion object {
        private const val NOTIF_ID = 1100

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
                val (dirs, files) = queue.removeFirst().children().partition { it.isDirectory }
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
