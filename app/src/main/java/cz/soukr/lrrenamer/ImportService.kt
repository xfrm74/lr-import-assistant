package cz.soukr.lrrenamer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

/** Import na popředí: kontrola duplicit, kontrola místa a kopírování do `lr-inbox/<dávka>/`. */
class ImportService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    /** Android 15 omezuje dobu služby typu dataSync; po vypršení import čistě ukončíme. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ImportState.cancelRequested = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Druhé spuštění za běhu (dvojklepnutí) se ignoruje, jinak by běžely dva importy najednou.
        if (running) return START_NOT_STICKY
        val job = ImportState.job
        if (job == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ImportState.job = null
        ImportState.cancelRequested = false
        ImportState.stopRequested = false
        running = true
        createChannel()
        startForeground(NOTIF_ID, notification("Připravuji import…", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        thread(name = "import") {
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lrrenamer:import").apply { acquire(6 * 60 * 60 * 1000L) }
            try {
                run(job)
            } catch (e: Throwable) {
                publish(ImportProgress("Chyba", finished = true, summary = "Import selhal: ${e.javaClass.simpleName}: ${e.message}"))
            } finally {
                wake.release()
                running = false
                stopForeground(STOP_FOREGROUND_DETACH)
                finalNotification(ImportState.progress?.summary ?: "Hotovo")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun run(job: ImportJob) {
        val store = SlugStore(PrefsStore(this))
        val log = SqliteImportLog.get(this)
        val inbox = File(Environment.getExternalStorageDirectory(), InboxFolder.NAME)
        val importer = Importer(inbox, log)

        val planned = ImportPlanner.plan(job.files, store::slugFor) { job.metas.getValue(it) }

        publish(ImportProgress(if (job.force) "Příprava úplného importu" else "Kontrola duplicit", 0, planned.size))
        val candidates = importer.analyzeAll(planned, ignoreLog = job.force) { done, total ->
            publish(ImportProgress("Kontrola duplicit", done, total))
        }
        val duplicates = candidates.count { it.duplicate }
        val problems = candidates.filter { it.error != null }
        problems.forEach { importer.recordFailure(job.cardUuid, it) }
        val toCopy = candidates.filter { it.copyable }
        val bytesTotal = toCopy.sumOf { it.planned.source.size }

        if (toCopy.isNotEmpty()) {
            inbox.mkdirs()
            val free = inbox.usableSpace
            if (bytesTotal + MARGIN > free) {
                publish(ImportProgress("Málo místa", finished = true, summary =
                    "Nedostatek místa: potřeba ${mb(bytesTotal)} MB, volno ${mb(free)} MB. Nic se nekopírovalo."))
                return
            }
        }

        val batch = BatchFolder.name(job.startedAt)
        val copyStarted = System.currentTimeMillis()
        var copied = 0
        var failed = 0
        var consecutive = 0
        var bytesDone = 0L
        var aborted: String? = null
        for ((i, c) in toCopy.withIndex()) {
            if (ImportState.cancelRequested) { aborted = "Import přerušen (vypršel limit služby)."; break }
            if (ImportState.stopRequested) {
                aborted = "Import zastaven: rozpracovaný soubor byl dokončen, další se nekopírovaly."
                break
            }
            val name = c.planned.destName ?: continue
            publish(ImportProgress("Kopíruji", i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStartedAt = copyStarted))
            val before = bytesDone
            val outcome = try {
                importer.copy(job.cardUuid, batch, c, cancelled = { ImportState.cancelRequested }) { n ->
                    bytesDone += n
                    publishThrottled(ImportProgress("Kopíruji", i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStartedAt = copyStarted))
                }
            } catch (e: CancellationException) {
                aborted = "Import přerušen (vypršel limit služby)."
                break
            }
            when (outcome) {
                ImportOutcome.Copied -> { copied++; consecutive = 0 }
                is ImportOutcome.Failed -> {
                    failed++; consecutive++
                    bytesDone = before + c.planned.source.size
                    if (consecutive >= 5) { aborted = "5 chyb po sobě, import přerušen (odpojená karta?)."; break }
                }
                ImportOutcome.Duplicate -> {}
            }
        }

        val summary = buildString {
            append("Dávka $batch${if (job.force) " (úplný import, log ignorován)" else ""}: zkopírováno $copied")
            append(", duplicit přeskočeno $duplicates")
            if (problems.isNotEmpty()) append(", nelze zpracovat ${problems.size}")
            if (failed > 0) append(", chyb při kopírování $failed")
            if (aborted != null) append("\n$aborted")
            val first = problems.firstOrNull()
            if (first != null) append("\nPrvní problém: ${first.planned.source.name}: ${first.error}")
        }
        publish(ImportProgress("Hotovo", copied, toCopy.size, bytesDone, bytesTotal, finished = true, summary = summary))
    }

    private var lastPublish = 0L
    private fun publishThrottled(p: ImportProgress) {
        val t = System.currentTimeMillis()
        if (t - lastPublish > 400) { lastPublish = t; publish(p) }
    }

    private fun publish(p: ImportProgress) {
        ImportState.progress = p
        if (!p.finished) {
            val text = "${p.phase}: ${p.done}/${p.total}" + if (p.current.isNotEmpty()) " ${p.current}" else ""
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text, p.done, p.total))
        }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Import z karty", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String, done: Int, total: Int): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("LR Renamer")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(total, done, total == 0)
            .build()

    private fun finalNotification(text: String) {
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("LR Renamer: import dokončen")
            .setContentText(text.lineSequence().first())
            .setStyle(Notification.BigTextStyle().bigText(text))
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }

    private fun mb(b: Long) = b / (1024 * 1024)

    private companion object {
        @Volatile var running = false
        const val CHANNEL = "import"
        const val NOTIF_ID = 1001
        const val MARGIN = 200L * 1024 * 1024
    }
}
