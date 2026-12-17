package cz.soukr.lria

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

/** Import na popředí: kontrola duplicit, kontrola místa a kopírování do `lria-inbox/<dávka>/`. */
class ImportService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    /** Android 15 omezuje dobu služby typu dataSync; po vypršení import čistě ukončíme. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ImportState.cancelRequested = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Po startForegroundService je nutné do 5 s zavolat startForeground, i když se pak hned skončí.
        createChannel()
        startForeground(NOTIF_ID, notification("Preparing…", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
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
        thread(name = "import") {
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lria:import").apply { acquire(6 * 60 * 60 * 1000L) }
            try {
                run(job)
            } catch (e: Throwable) {
                publish(ImportProgress(Phase.FINISHED, result = ImportResult(
                    Outcome.FAILED, null, 0, 0, 0, 0, 0,
                    message = "${e.javaClass.simpleName}: ${e.message}", force = job.force, cardUuid = job.cardUuid,
                    cardName = job.cardName,
                )))
            } finally {
                releaseCard()
                wake.release()
                running = false
                stopForeground(STOP_FOREGROUND_DETACH)
                finalNotification(ImportState.progress?.result?.summaryLine() ?: "Finished")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun run(job: ImportJob) {
        val store = SlugStore(PrefsStore(this))
        val log = SqliteImportLog.get(this)
        val inbox = InboxLocation.dir()
        val importer = Importer(inbox, log, onMismatch = ::mismatch)
        mismatches = 0
        cardGone = false

        var files = job.files
        var metas = job.metas
        if (job.cardUuid != PhoneSource.UUID && !(job.repeatTest && job.viaAndroid)) {
            direct = DirectImport.open(this, job.cardUuid, job.files, ::waitingForReader, ::cancelReplugNotice)?.also { d ->
                files = d.files
                metas = job.files.indices.associate { d.files[it] to job.metas.getValue(job.files[it]) }
            }
        }
        val allPlanned = ImportPlanner.plan(files, store::slugFor) { metas.getValue(it) }
        if (job.repeatTest) {
            repeatTest(job, allPlanned.filter { RangeFilter.within(RangeFilter.cutoff(job.sinceDays), it.capturedAt) })
            return
        }
        // Jen zvolený rozsah dnů; ostatní soubory se nechají na kartě a nehlásí se jako chyby.
        val cutoff = RangeFilter.cutoff(job.sinceDays)
        val planned = allPlanned.filter { RangeFilter.within(cutoff, it.capturedAt) }
        val outOfRange = allPlanned.size - planned.size

        publish(ImportProgress(Phase.CHECKING, 0, planned.size))
        var candidates = importer.analyzeAll(planned, ignoreLog = job.force) { done, total ->
            publish(ImportProgress(Phase.CHECKING, done, total))
        }
        // Hromadné selhání čtení = výpadek čtečky: počká se na návrat karty (výzva k přepojení) a nečitelné soubory se zkusí znovu.
        var waits = 0
        while (waits++ < 3) {
            val bad = candidates.filter { it.ioFailure }
            if (bad.size < minOf(3, candidates.size) || bad.size * 2 < candidates.size) break
            ReaderEvents.log(this, "duplicate check: ${bad.size} of ${candidates.size} files unreadable (${bad.first().error}), waiting for the reader")
            if (!awaitCard(bad.first(), bad, 0, planned.size, 0, 0, System.currentTimeMillis(), Phase.CHECKING, "duplicate check")) break
            val redo = importer.analyzeAll(bad.map { it.planned }, ignoreLog = job.force) { done, total ->
                publish(ImportProgress(Phase.CHECKING, done, total))
            }
            val replacement = bad.indices.associate { bad[it].planned to redo[it] }
            candidates = candidates.map { if (it.ioFailure) replacement[it.planned] ?: it else it }
        }
        val duplicates = candidates.count { it.duplicate }
        val problems = candidates.filter { it.error != null }
        problems.forEach { importer.recordFailure(job.cardUuid, it) }
        val ioFailures = candidates.count { it.ioFailure }
        if (ioFailures > 0) {
            val first = candidates.first { it.ioFailure }
            ReaderEvents.log(this, "duplicate check: $ioFailures of ${candidates.size} files unreadable, first ${first.planned.source.relativePath}: ${first.error}")
        }
        val toCopy = candidates.filter { it.copyable }
        val bytesTotal = toCopy.sumOf { it.planned.source.size }
        val firstProblem = problems.firstOrNull()?.let { "${it.planned.source.name}: ${it.error}" }

        fun result(
            outcome: Outcome, batch: String?, copied: Int, failed: Int, free: Long = 0, message: String? = null,
            markedForPi: Boolean = false,
        ) =
            ImportResult(
                outcome, batch, copied, duplicates, problems.size, failed, toCopy.size,
                bytesNeeded = bytesTotal, bytesFree = free, firstProblem = firstProblem,
                message = message, force = job.force, outOfRange = outOfRange, cardUuid = job.cardUuid,
                cardName = job.cardName, markedForPi = markedForPi,
            )

        // Hromadné selhání čtení souborů znamená výpadek čtečky nebo starou kartu, ne chybu v jednotlivých souborech.
        if (ioFailures >= minOf(3, candidates.size) && ioFailures * 2 >= candidates.size) {
            publish(ImportProgress(Phase.FINISHED, result = result(Outcome.CARD_PROBLEM, null, 0, 0)))
            return
        }

        if (toCopy.isNotEmpty()) {
            inbox.mkdirs()
            val free = inbox.usableSpace
            if (bytesTotal + MARGIN > free) {
                publish(ImportProgress(Phase.FINISHED, result = result(Outcome.NO_SPACE, null, 0, 0, free)))
                return
            }
        }

        val batch = BatchFolder.name(job.startedAt)
        val copyStarted = System.currentTimeMillis()
        var copied = 0
        var failed = 0
        var consecutive = 0
        var bytesDone = 0L
        var outcome = Outcome.DONE
        for ((i, c) in toCopy.withIndex()) {
            if (ImportState.cancelRequested) { outcome = Outcome.TIMEOUT; break }
            if (ImportState.stopRequested) { outcome = Outcome.STOPPED; break }
            val name = c.planned.destName ?: continue
            publish(ImportProgress(Phase.COPYING, i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStarted))
            val before = bytesDone
            val res = try {
                importer.copy(
                    job.cardUuid, batch, c, cancelled = { ImportState.cancelRequested },
                    recover = { awaitCard(c, toCopy.subList(i, toCopy.size), i + 1, toCopy.size, bytesDone, bytesTotal, copyStarted) },
                ) { n ->
                    bytesDone += n
                    publishThrottled(ImportProgress(Phase.COPYING, i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStarted))
                }
            } catch (e: CancellationException) {
                outcome = Outcome.TIMEOUT
                break
            }
            when (res) {
                ImportOutcome.Copied -> { copied++; consecutive = 0 }
                is ImportOutcome.Failed -> {
                    failed++; consecutive++
                    bytesDone = before + c.planned.source.size
                    if (cardGone || direct?.dead == true || consecutive >= 5) { outcome = Outcome.CARD_PROBLEM; break }
                }
                ImportOutcome.Duplicate -> {}
            }
        }
        // Nová dávka se rovnou přidá k dávkám zálohovaným na Raspberry Pi (přenos dělá Syncthing).
        val marked = job.markForPi && copied > 0 &&
            RemoteBackup.save(inbox, RemoteBackup.load(inbox) + batch) is RemoteBackup.SaveResult.Saved
        publish(ImportProgress(Phase.FINISHED, result = result(
            outcome, if (copied > 0 || failed > 0) batch else null, copied, failed, markedForPi = marked,
        )))
    }

    /** Kolik čtení z karty se při ověřování neshodovalo. */
    @Volatile private var mismatches = 0

    private fun mismatch(text: String) {
        mismatches++
        ReaderEvents.log(this, "MISMATCH $text")
    }

    /** Přímé čtení karty přes USB; `null` = import čte přes Android. */
    @Volatile private var direct: DirectImport? = null

    /** Poslední stav průběhu, aby čekání na čtečku nepřepsalo počty. */
    private fun waitingForReader(millis: Long) {
        val p = ImportState.progress ?: return
        val text = if (millis < 15_000) "Reader lost contact, reconnecting…" else "Card lost. Unplug the reader and plug it in again"
        publish(p.copy(current = text))
        if (millis >= 15_000) replugNotice()
    }

    private var replugShown = false

    /** Upozornění se zvukem: čtečku je potřeba přepojit a na displej se třeba nikdo nedívá. */
    private fun replugNotice() {
        if (replugShown) return
        replugShown = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(REPLUG_CHANNEL, "Reader needs replugging", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(REPLUG_ID, Notification.Builder(this, REPLUG_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Card lost during import")
            .setContentText("Unplug the reader and plug it in again. The import will continue.")
            .build())
    }

    private fun cancelReplugNotice() {
        replugShown = false
        getSystemService(NotificationManager::class.java).cancel(REPLUG_ID)
    }

    /** Vrátí čtečku Androidu a počká, až kartu znovu připojí, jinak by obrazovka s výsledkem hned zmizela. */
    private fun releaseCard() {
        val d = direct ?: return
        direct = null
        cancelReplugNotice()
        if (mismatches > 0) ReaderEvents.log(this, "direct import: $mismatches bad reads found by reading twice")
        if (!d.close()) return
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until && VolumeFinder.removable(this).none { it.uuid == d.uuid }) {
            Thread.sleep(500)
        }
    }

    /**
     * Zkouška importu: stejné čtení i kopírování jako při ukládání, ale pořád dokola, dokud se nezastaví.
     * Každá kopie se po kontrole hned smaže. Od druhého kola se obsah porovnává s prvním, takže se pozná,
     * jestli po výpadku čtečky nepřišla jiná data.
     */
    private fun repeatTest(job: ImportJob, all: List<PlannedFile>) {
        // Jen prvních pár souborů: kola jsou krátká, takže se brzy začne porovnávat a je vidět rychlost každého kola.
        val planned = all.take(TEST_FILES)
        fun note(text: String) = ReaderEvents.log(this, "import test: $text")
        fun end(outcome: Outcome, copied: Int, failed: Int, message: String? = null) = publish(ImportProgress(
            Phase.FINISHED, result = ImportResult(
                outcome, null, copied, 0, 0, failed, copied + failed, message = message,
                cardUuid = job.cardUuid, cardName = job.cardName,
            ),
        ))
        val card = direct
        if (card == null && !job.viaAndroid) return end(Outcome.FAILED, 0, 0, "Direct reading is not available, see Reader diagnostics")
        val dir = java.io.File(cacheDir, "import-test")
        val expected = HashMap<String, Long>()
        val started = System.currentTimeMillis()
        var reported = started
        var bytes = 0L
        var copied = 0
        var failed = 0
        var different = 0
        var round = 0
        var consecutive = 0
        var copyMillis = 0L
        var copiedBytes = 0L
        fun speed(size: Long, millis: Long) = "%.1f MB/s".format(java.util.Locale.ROOT, size / 1048.576 / 1000 / millis.coerceAtLeast(1))
        fun dead() = card?.dead == true
        fun summary() = "round $round, $copied files, ${bytes / (1024 * 1024)} MB, $failed failed, $different differences, " +
            (if (card != null) "$mismatches bad reads, ${card.recoveries} recoveries, " else "") +
            "copying at ${speed(copiedBytes, copyMillis)}"
        note("started ${if (card != null) "over direct USB" else "through Android"}, ${planned.size} of ${all.size} files per round")
        try {
            while (!ImportState.stopRequested && !ImportState.cancelRequested && !dead() && consecutive < TEST_MAX_FAILURES) {
                round++
                val before = copied
                val roundBytes = copiedBytes
                val roundMillis = copyMillis
                for ((i, p) in planned.withIndex()) {
                    if (ImportState.stopRequested || ImportState.cancelRequested || dead() || consecutive >= TEST_MAX_FAILURES) break
                    dir.deleteRecursively()
                    val log = MemoryImportLog()
                    val importer = Importer(dir, log, onMismatch = ::mismatch)
                    val progress = ImportProgress(
                        Phase.COPYING, i + 1, planned.size, current = "Test round $round: ${p.source.name}", copyStartedAt = started,
                    )
                    publish(progress)
                    val candidate = importer.analyze(if (card == null) p.uncached() else p)
                    val copyStarted = System.currentTimeMillis()
                    val res = importer.copy(job.cardUuid, "batch", candidate, cancelled = { ImportState.cancelRequested }) { n ->
                        if (n > 0) bytes += n
                    }
                    val took = System.currentTimeMillis() - copyStarted
                    if (res == ImportOutcome.Copied) {
                        copied++
                        consecutive = 0
                        copiedBytes += p.source.size
                        copyMillis += took
                        val crc = log.entries.last().crc ?: 0
                        val first = expected.getOrPut(p.source.relativePath) { crc }
                        if (first != crc) { different++; note("DIFFERENT data in ${p.source.relativePath}, round $round") }
                    } else if (res is ImportOutcome.Failed) {
                        failed++
                        consecutive++
                        note("FAILED ${p.source.relativePath}: ${res.reason}")
                    }
                    // Brzda na průměrných cca 10 MB/s: zkouška běží dlouho a zbytečně by opotřebovávala paměť telefonu.
                    // Čeká se až mezi soubory, ať se rychlost kopírování dá změřit.
                    var rest = p.source.size / TEST_BYTES_PER_MS - took
                    while (rest > 0 && !ImportState.stopRequested && !ImportState.cancelRequested) {
                        Thread.sleep(minOf(rest, 500L))
                        rest -= 500L
                    }
                    if (System.currentTimeMillis() - reported >= 5 * 60_000L) {
                        reported = System.currentTimeMillis()
                        note("still running, ${summary()}")
                    }
                }
                if (copied > before) {
                    note("round $round done: ${copied - before} files, copying at ${speed(copiedBytes - roundBytes, copyMillis - roundMillis)}, " +
                        "$failed failed, $different differences in total")
                }
                // Celé kolo bez jediné kopie: opakovat by jen plnilo časovou osu.
                if (copied == before && !ImportState.stopRequested) break
            }
        } catch (_: CancellationException) {
            // zrušeno systémem, jde se rovnou na souhrn
        } finally {
            dir.deleteRecursively()
        }
        if (consecutive >= TEST_MAX_FAILURES) note("$consecutive files in a row failed, the card is not readable")
        note("stopped after ${(System.currentTimeMillis() - started) / 60_000} min, ${summary()}")
        end(if (dead() || consecutive >= TEST_MAX_FAILURES) Outcome.CARD_PROBLEM else Outcome.STOPPED, copied, failed)
    }

    /** Stejný soubor, ale před čtením se zahodí jeho stránky v mezipaměti, aby data přišla znovu z karty. */
    private fun PlannedFile.uncached(): PlannedFile {
        val original = source.source
        val dropping = object : FileSource by original {
            override fun openStream(): java.io.InputStream = original.openStream().also { stream ->
                if (stream is java.io.FileInputStream) {
                    runCatching { PageCache.drop(stream.fd) }
                }
            }
        }
        return copy(source = source.copy(source = dropping))
    }

    /** Karta se nevrátila ani po čekání: další soubory se nezkoušejí a import skončí hláškou o problému s kartou. */
    private var cardGone = false

    /**
     * Čeká (nejvýš [CARD_WAIT_MS]), až bude karta zase čitelná. USB čtečka na chvíli vypadne a vrátí se sama
     * nebo po přepojení. Vrací `true`, když karta odpovídá; `false`, když se import ruší/zastavuje nebo čas vypršel.
     */
    private fun awaitCard(
        c: Candidate, unread: List<Candidate>, index: Int, total: Int, bytesDone: Long, bytesTotal: Long, startedAt: Long,
        phase: Phase = Phase.COPYING, stage: String = "copy",
    ): Boolean {
        // Přímé čtení už na čtečku čekalo samo; když to vzdalo, další čekání nemá smysl.
        if (direct?.dead == true) cardGone = true
        if (cardGone) return false
        ReaderEvents.log(this, "card lost during $stage ${c.planned.source.relativePath}, waiting for the reader")
        val deadline = System.currentTimeMillis() + CARD_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (ImportState.cancelRequested || ImportState.stopRequested) return false
            publish(ImportProgress(phase, index, total, bytesDone, bytesTotal, "Card lost. Unplug the reader and plug it in again", startedAt))
            val readable = CardCheck.readable(unread.map { it.planned.source.source to it.planned.source.size })
            if (readable) { ReaderEvents.log(this, "card readable again"); return true }
            Thread.sleep(3_000)
        }
        ReaderEvents.log(this, "card did not return, giving up")
        cardGone = true
        return false
    }

    private var lastPublish = 0L
    private fun publishThrottled(p: ImportProgress) {
        val t = System.currentTimeMillis()
        if (t - lastPublish > 400) { lastPublish = t; publish(p) }
    }

    private fun publish(p: ImportProgress) {
        if (p.finished) releaseCard()
        ImportState.progress = p
        if (!p.finished) {
            val text = when (p.phase) {
                Phase.CHECKING -> "Checking duplicates ${p.done}/${p.total}"
                Phase.COPYING -> "Copying ${p.done}/${p.total} ${p.current}"
                else -> "Preparing…"
            }
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text, p.done, p.total))
        }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Card import", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String, done: Int, total: Int): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("LR Import Assistant")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(total, done, total == 0)
            .build()

    private fun finalNotification(text: String) {
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("LR Import Assistant: import finished")
            .setContentText(text)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }

    private companion object {
        @Volatile var running = false
        const val CHANNEL = "import"
        const val NOTIF_ID = 1001
        const val REPLUG_CHANNEL = "reader-replug"
        const val REPLUG_ID = 1003
        const val MARGIN = 200L * 1024 * 1024
        const val CARD_WAIT_MS = 300_000L
        const val TEST_BYTES_PER_MS = 10_000L
        const val TEST_MAX_FAILURES = 3
        const val TEST_FILES = 30
    }
}
