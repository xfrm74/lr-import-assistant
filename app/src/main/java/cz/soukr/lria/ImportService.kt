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
            // Zamčený telefon by kartu po přepojení čtečky nepřipojil.
            val screen = if (job.cardUuid != PhoneSource.UUID) ScreenHold(this) else null
            try {
                run(job)
            } catch (e: Throwable) {
                publish(ImportProgress(Phase.FINISHED, result = ImportResult(
                    Outcome.FAILED, null, 0, 0, 0, 0, 0,
                    message = "${e.javaClass.simpleName}: ${e.message}", force = job.force, cardUuid = job.cardUuid,
                    cardName = job.cardName,
                )))
            } finally {
                screen?.close()
                wake.release()
                running = false
                stopForeground(STOP_FOREGROUND_DETACH)
                finalNotification(ImportState.progress?.result)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun run(job: ImportJob) {
        val store = SlugStore(PrefsStore(this))
        val log = SqliteImportLog.get(this)
        val inbox = InboxLocation.dir()
        val speed = ImportSpeed()
        val importer = Importer(
            inbox, log, waitRounds = WAIT_ROUNDS, onMismatch = ::mismatch, onTiming = speed::add, dropCache = { PageCache.drop(it) },
        )
        mismatches = 0
        losses = 0
        cardGone = false
        waitedMs = 0
        copiedSoFar = 0

        var files = job.files
        var metas = job.metas
        if (job.cardUuid != PhoneSource.UUID) {
            // Každý soubor z karty se po zkopírování ověří druhým čtením, před nímž se zahodí mezipaměť systému.
            files = job.files.map { it.copy(source = UncachedSource(it.source)) }
            metas = job.files.indices.associate { files[it] to job.metas.getValue(job.files[it]) }
        }
        val allPlanned = ImportPlanner.plan(files, store::slugFor) { metas.getValue(it) }
        if (job.test != null) {
            val testCutoff = RangeFilter.cutoff(job.sinceDays)
            repeatTest(job, job.test, allPlanned.filter { RangeFilter.keep(job.onlyDays, testCutoff, it.capturedAt) })
            return
        }
        // Jen zvolený rozsah dnů; ostatní soubory se nechají na kartě a nehlásí se jako chyby.
        val cutoff = RangeFilter.cutoff(job.sinceDays)
        val planned = allPlanned.filter { RangeFilter.keep(job.onlyDays, cutoff, it.capturedAt) }
        val outOfRange = allPlanned.size - planned.size

        // Nedokončené kopie po dřívějším ukončení appky; na Raspberry Pi nepatří.
        val leftovers = PartFiles.clean(inbox)
        if (leftovers > 0) ReaderEvents.log(this, "removed $leftovers unfinished .part file(s) from an earlier import")
        RemoteBackup.refresh(inbox)

        publish(ImportProgress(Phase.CHECKING, 0, planned.size))
        var candidates = importer.analyzeAll(planned, ignoreLog = job.force) { done, total ->
            publish(ImportProgress(Phase.CHECKING, done, total))
        }
        // Nepřečtené soubory (i jen pár po krátkém výpadku) se zkusí znovu; když karta nečte, počká se na ni.
        candidates = retryUnreadable(
            candidates,
            stop = { ImportState.cancelRequested || ImportState.stopRequested },
            cardReady = { all ->
                val bad = all.filter { it.ioFailure }
                val others = all.filter { !it.ioFailure }.ifEmpty { bad }
                ReaderEvents.log(this, "duplicate check: ${bad.size} of ${all.size} files unreadable (${bad.first().error}), reading them again")
                CardCheck.readable(others.map { it.planned.source.source to it.planned.source.size }) ||
                    awaitCard(job.cardUuid, bad.first(), others, 0, planned.size, 0, 0, System.currentTimeMillis(), Phase.CHECKING, "duplicate check")
            },
        ) { again ->
            importer.analyzeAll(again, ignoreLog = job.force) { done, total -> publish(ImportProgress(Phase.CHECKING, done, total)) }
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
        var firstProblem = problems.firstOrNull()?.let { "${it.planned.source.name}: ${it.error}" }

        fun result(
            outcome: Outcome, batch: String?, copied: Int, failed: Int, free: Long = 0, message: String? = null,
            markedForPi: Boolean = false, piProblem: String? = null,
        ) =
            ImportResult(
                outcome, batch, copied, duplicates, problems.size, failed, toCopy.size,
                bytesNeeded = bytesTotal, bytesFree = free, firstProblem = firstProblem,
                message = message, force = job.force, outOfRange = outOfRange, cardUuid = job.cardUuid,
                cardName = job.cardName, markedForPi = markedForPi,
                badReads = mismatches, ignored = job.ignored, ignoredKinds = job.ignoredKinds, piProblem = piProblem, losses = losses,
            )

        // Hromadné selhání čtení souborů znamená výpadek čtečky nebo starou kartu, ne chybu v jednotlivých souborech.
        if (ioFailures >= minOf(3, candidates.size) && ioFailures * 2 >= candidates.size) {
            publish(ImportProgress(Phase.FINISHED, result = result(Outcome.CARD_PROBLEM, null, 0, 0)))
            return
        }

        if (toCopy.isNotEmpty()) {
            inbox.mkdirs()
            InboxVisibility.apply(this)
            val free = inbox.usableSpace
            if (bytesTotal + MARGIN > free) {
                publish(ImportProgress(Phase.FINISHED, result = result(Outcome.NO_SPACE, null, 0, 0, free)))
                return
            }
        }

        val batch = BatchFolder.name(job.startedAt)
        val copyStarted = System.currentTimeMillis()
        waitedMs = 0    // čekání při kontrole duplicit do doby kopírování nepatří
        var copied = 0
        var failed = 0
        var consecutive = 0
        var bytesDone = 0L
        var outcome = Outcome.DONE
        for ((i, c) in toCopy.withIndex()) {
            if (ImportState.cancelRequested) { outcome = Outcome.TIMEOUT; break }
            if (ImportState.stopRequested) { outcome = Outcome.STOPPED; break }
            val name = c.planned.destName ?: continue
            publish(ImportProgress(Phase.COPYING, i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStarted + waitedMs))
            val before = bytesDone
            val res = try {
                importer.copy(
                    job.cardUuid, batch, c, cancelled = { ImportState.cancelRequested },
                    recover = { awaitCard(job.cardUuid, c, toCopy.subList(i, toCopy.size), i + 1, toCopy.size, bytesDone, bytesTotal, copyStarted) },
                ) { n ->
                    bytesDone += n
                    publishThrottled(ImportProgress(Phase.COPYING, i + 1, toCopy.size, bytesDone, bytesTotal, name, copyStarted + waitedMs))
                }
            } catch (e: CancellationException) {
                outcome = Outcome.TIMEOUT
                break
            }
            when (res) {
                ImportOutcome.Copied -> { copied++; copiedSoFar = copied; consecutive = 0 }
                is ImportOutcome.Failed -> {
                    failed++; consecutive++
                    if (firstProblem == null) firstProblem = "${c.planned.source.name}: ${res.reason}"
                    bytesDone = before + c.planned.source.size
                    if (cardGone || consecutive >= 5) { outcome = Outcome.CARD_PROBLEM; break }
                }
                ImportOutcome.Duplicate -> {}
            }
        }
        val summary = if (speed.bytes > 0) speed.describe() else null
        if (summary != null && job.cardUuid != PhoneSource.UUID) {
            ReaderEvents.log(this, "import: $copied files, ${speed.bytes / (1024 * 1024)} MB, $summary, $mismatches bad reads, $failed failed")
        }
        // Nová dávka se rovnou přidá k dávkám zálohovaným na Raspberry Pi (přenos dělá Syncthing).
        val pi = if (job.markForPi && copied > 0) RemoteBackup.update(inbox, add = listOf(batch)) else null
        val piProblem = (pi as? RemoteBackup.SaveResult.Failed)?.reason
        if (piProblem != null) ReaderEvents.log(this, "import: batch $batch was not marked for the Raspberry Pi: $piProblem")
        val done = result(
            outcome, if (copied > 0 || failed > 0) batch else null, copied, failed,
            markedForPi = pi is RemoteBackup.SaveResult.Saved, piProblem = piProblem,
        ).copy(speed = summary)
        val inspected = if (copied > 0 && !ImportState.cancelRequested) inspect(job, log, java.io.File(inbox, batch), done) else done
        publish(ImportProgress(Phase.FINISHED, result = inspected))
    }

    /**
     * Po zkopírování projde obsah hotových souborů ([DamageReport]) a výsledek uloží k dávce, ať jde znovu otevřít
     * ve Verify backup. Kartu už nepotřebuje.
     */
    private fun inspect(job: ImportJob, log: SqliteImportLog, dir: java.io.File, done: ImportResult): ImportResult {
        ImportState.skipCheck = false
        var checked: DamageReport.CheckResult? = null
        var note: String? = null
        try {
            val files = DamageReport.candidates(dir)
            val originals = originalNames(log.verifyEntries(job.cardUuid, dir.name))
            checked = DamageReport.check(
                files, originals = originals, pictures = false,
                progress = { publishThrottled(ImportProgress(Phase.INSPECTING, it + 1, files.size, copied = done.copied)) },
                tick = { if (ImportState.skipCheck || ImportState.cancelRequested) throw CancellationException("skipped") },
            )
        } catch (e: CancellationException) {
            note = "File contents were not checked: the check was skipped."
        } catch (e: Throwable) {
            note = "File contents were not checked: ${e.javaClass.simpleName}."
        }
        val unreadable = checked?.suspects?.count { it.unreadable } ?: 0
        val damaged = checked?.suspects?.size ?: 0
        // Co z importu do dávky nedošlo; o zbytku karty (starší dny) tahle kontrola nic neví.
        val missing = done.errors + (done.toCopy - done.copied - done.failed).coerceAtLeast(0)
        val report = BatchVerifier.Report(done.copied, done.copied, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0)
        val fromCard = job.cardUuid != PhoneSource.UUID
        val summary = VerifySummary.of(
            report, fromCard, unreadable = unreadable, damaged = damaged - unreadable,
            uncheckedContent = checked?.skipped ?: 0, contentNote = note, notCopied = missing, unsupported = job.ignored,
        )
        val rest = if (missing > 0 || job.ignored > 0) CardRest(missing, job.ignored) else null
        VerifyHistory(this).put(
            VerifyBatch(dir.name, job.cardUuid, done.copied, 0),
            SavedCheck(System.currentTimeMillis(), "Import check", summary, note, rest, report, checked),
        )
        if (damaged > 0) ReaderEvents.log(this, "import: $damaged of ${done.copied} files look damaged in ${dir.name}")
        return done.copy(damaged = damaged, checkNote = note)
    }

    /** Kolik čtení z karty se při ověřování neshodovalo. */
    @Volatile private var mismatches = 0

    /** Kolikrát karta vypadla a vrátila se. */
    private var losses = 0

    private fun mismatch(text: String) {
        mismatches++
        ReaderEvents.log(this, "MISMATCH $text")
    }

    /**
     * Zkouška importu: čte kartu pořád dokola podle scénáře ([TestScenario]), dokud se nezastaví. Do inboxu ani logu se
     * nic nezapíše; [TestScenario.FULL_COPY] navíc každý soubor zkopíruje jako při ukládání a hned smaže. Od druhého kola
     * se obsah porovnává s prvním, takže se pozná, jestli po výpadku čtečky nepřišla jiná data.
     */
    private fun repeatTest(job: ImportJob, scenario: TestScenario, planned: List<PlannedFile>) {
        fun note(text: String) = ReaderEvents.log(this, "import test: $text")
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
        val total = ImportSpeed()
        var current = ImportSpeed()
        val lossTimes = mutableListOf<LossTime>()
        val breaks = if (scenario == TestScenario.WITH_BREAKS) BreakPlan() else null
        val reader = if (scenario == TestScenario.FULL_COPY) null else ReadTwice()
        val deadline = if (job.testLimitMinutes > 0) started + job.testLimitMinutes * 60_000L else Long.MAX_VALUE
        fun result() = TestSummary(round, copied, bytes, failed, different, mismatches, losses, scenario, lossTimes.toList())
        fun end(outcome: Outcome) = publish(ImportProgress(
            Phase.FINISHED, result = ImportResult(
                outcome, null, copied, 0, 0, failed, copied + failed,
                cardUuid = job.cardUuid, cardName = job.cardName, test = result(),
            ),
        ))
        fun over() = ImportState.stopRequested || ImportState.cancelRequested || cardGone || consecutive >= TEST_MAX_FAILURES ||
            System.currentTimeMillis() >= deadline
        fun summary() = "round $round, ${result().text()}, " + total.describe()
        val timing = { size: Long, first: Long, second: Long? ->
            total.add(size, first, second)
            current.add(size, first, second)
        }

        /** Jeden soubor podle scénáře; vrací CRC, nebo vyhodí výjimku s důvodem. */
        fun testFile(p: PlannedFile, recover: () -> Boolean): Long {
            var counted = 0L
            fun count(n: Long) { counted += n; bytes += n }
            if (reader != null) return try {
                ReadTwice.withRetries(rounds = WAIT_ROUNDS, recover = recover) {
                    bytes -= counted   // nedokončený pokus se nepočítá
                    counted = 0
                    reader.crc(p.source.source, p.source.size, { ImportState.cancelRequested }, { mismatch("${p.source.relativePath}: $it") }, ::count)
                        .also { timing(p.source.size, reader.firstMillis, reader.secondMillis) }
                }
            } catch (e: Exception) {
                bytes -= counted
                throw e
            }
            dir.deleteRecursively()
            val log = MemoryImportLog()
            val importer = Importer(
                dir, log, waitRounds = WAIT_ROUNDS, onMismatch = ::mismatch, onTiming = timing, dropCache = { PageCache.drop(it) },
            )
            var candidate = importer.analyze(p)
            var waits = 0
            while (candidate.ioFailure && waits++ < WAIT_ROUNDS && recover()) candidate = importer.analyze(p)
            val res = importer.copy(job.cardUuid, "batch", candidate, { ImportState.cancelRequested }, { recover() }, ::count)
            if (res is ImportOutcome.Failed) throw java.io.IOException(res.reason)
            return log.entries.last().crc ?: 0
        }

        note("started, ${scenario.title}, ${planned.size} files per round" +
            if (job.testLimitMinutes > 0) ", limit ${job.testLimitMinutes} min" else ", no time limit")
        try {
            while (!over()) {
                round++
                val before = copied
                current = ImportSpeed()
                for ((i, p) in planned.withIndex()) {
                    if (over()) break
                    fun lost(time: LossTime): Boolean {
                        if (cardGone) return false
                        lossTimes += time
                        val c = Candidate(p, null, false, null)
                        val rest = planned.drop(i).map { Candidate(it, null, false, null) }
                        return awaitCard(job.cardUuid, c, rest, i + 1, planned.size, bytes, 0, started, stage = "test of", scenario = scenario)
                    }
                    if (breaks != null && breaks.due(bytes)) {
                        val held = testBreak(job.cardUuid, minOf(System.currentTimeMillis() + breaks.pauseMs, deadline)) { until ->
                            ImportProgress(Phase.COPYING, i + 1, planned.size, bytesDone = bytes, copyStartedAt = started, scenario = scenario, breakUntil = until)
                        }
                        if (!held) { note("the card was lost during a break"); lost(LossTime.IN_BREAK) }
                        breaks.ended(System.currentTimeMillis(), bytes)
                        if (over()) break
                    }
                    publish(ImportProgress(
                        Phase.COPYING, i + 1, planned.size, bytesDone = bytes, current = "Round $round · ${p.source.name}",
                        copyStartedAt = started, scenario = scenario,
                    ))
                    val fileFrom = System.currentTimeMillis()
                    try {
                        // Výpadek test neukončí: zkusí se stejná oprava jako při importu a výpadek se započítá.
                        val crc = testFile(p) { lost(breaks?.lossTime(fileFrom) ?: LossTime.READING) }
                        copied++
                        consecutive = 0
                        val first = expected.getOrPut(p.source.relativePath) { crc }
                        if (first != crc) { different++; note("DIFFERENT data in ${p.source.relativePath}, round $round") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        consecutive++
                        note("FAILED ${p.source.relativePath}: ${CardProbe.causeChain(e)}")
                    }
                    if (System.currentTimeMillis() - reported >= 5 * 60_000L) {
                        reported = System.currentTimeMillis()
                        note("still running, ${summary()}")
                    }
                }
                if (copied > before) {
                    note("round $round done: ${copied - before} files, ${current.describe()}, " +
                        "$failed failed, $different differences in total")
                }
                // Celé kolo bez jediné kopie: opakovat by jen plnilo časovou osu.
                if (copied == before && !over()) break
            }
        } catch (_: CancellationException) {
            // zrušeno systémem, jde se rovnou na souhrn
        } finally {
            dir.deleteRecursively()
        }
        if (consecutive >= TEST_MAX_FAILURES) note("$consecutive files in a row failed, the card is not readable")
        note("stopped after ${(System.currentTimeMillis() - started) / 60_000} min, ${summary()}")
        end(if (cardGone || consecutive >= TEST_MAX_FAILURES) Outcome.CARD_PROBLEM else Outcome.STOPPED)
    }

    /**
     * Pauza testu: test z karty nečte, jen zkušební čtení ([CardProbe]) dál jednou za čas přečte 4 KB. Vrací `false`,
     * když karta v pauze vypadla; [ImportState.stopRequested] a zrušení pauzu ukončí.
     */
    private fun testBreak(uuid: String, until: Long, progress: (Long) -> ImportProgress): Boolean {
        val from = android.os.SystemClock.elapsedRealtime()
        publish(progress(until))
        while (System.currentTimeMillis() < until && !ImportState.stopRequested && !ImportState.cancelRequested) {
            if (VolumeFinder.removable(this).none { it.uuid == uuid }) return false
            if (CardProbe.last?.let { !it.ok && it.at >= from } == true) return false
            Thread.sleep(1_000)
        }
        return true
    }

    /** Karta se nevrátila ani po čekání: další soubory se nezkoušejí a import skončí hláškou o problému s kartou. */
    private var cardGone = false

    /** Celková doba čekání na kartu; do rychlosti a odhadu zbývajícího času se nepočítá. */
    private var waitedMs = 0L
    private var copiedSoFar = 0

    /**
     * Čeká (nejvýš [CARD_WAIT_MS], při zamčeném telefonu [LOCKED_WAIT_MS]), až bude karta zase čitelná, a mezitím zkouší
     * čtečku softwarově přepojit ([ReaderRecovery]). Uživatele volá, až když si appka sama neporadí.
     * Vrací `true`, když karta odpovídá; `false`, když se import ruší/zastavuje nebo čas vypršel.
     */
    private fun awaitCard(
        uuid: String, c: Candidate, unread: List<Candidate>, index: Int, total: Int, bytesDone: Long, bytesTotal: Long, startedAt: Long,
        phase: Phase = Phase.COPYING, stage: String = "copy", scenario: TestScenario? = null,
    ): Boolean {
        if (cardGone) return false
        FailureRecord.begin(this)
        ReaderEvents.log(this, "card lost during $stage ${c.planned.source.relativePath}, waiting for the reader")
        val since = System.currentTimeMillis()
        var deadline = since + CARD_WAIT_MS
        var advice = RecoveryAdvice.RECONNECTING
        val recovery = ReaderRecovery.Attempt(this, uuid)
        try {
            while (System.currentTimeMillis() < deadline) {
                if (ImportState.cancelRequested || ImportState.stopRequested) return false
                publish(ImportProgress(
                    phase, index, total, bytesDone, bytesTotal, c.planned.source.name, startedAt,
                    waitUntil = deadline, copied = copiedSoFar, advice = advice, scenario = scenario,
                ))
                val readable = CardCheck.readable(unread.map { it.planned.source.source to it.planned.source.size })
                if (readable) {
                    recovery.succeeded()
                    CardProbe.readsAgain()
                    losses++
                    return true
                }
                CardProbe.failedDuringImport(this, uuid)
                val was = advice
                advice = recovery.tick()
                // Čtečka často zůstane připojená a jen přestane číst; import čeká jen pár minut, proto se ozve i tady.
                if (advice != RecoveryAdvice.RECONNECTING && advice != was) DisconnectAlert.maybe(this, "The card", advice)
                if (advice == RecoveryAdvice.UNLOCK) deadline = since + LOCKED_WAIT_MS
                Thread.sleep(3_000)
            }
            ReaderEvents.log(this, "card did not return, giving up")
            cardGone = true
            return false
        } finally {
            recovery.close()
            waitedMs += System.currentTimeMillis() - since
            DisconnectAlert.clear(this)
        }
    }

    private var lastPublish = 0L
    private fun publishThrottled(p: ImportProgress) {
        val t = System.currentTimeMillis()
        if (t - lastPublish > 400) { lastPublish = t; publish(p) }
    }

    private fun publish(p: ImportProgress) {
        ImportState.progress = p
        if (!p.finished) {
            val text = if (p.breakUntil > 0) "Test import: a break, the card is resting. Do not unplug the reader." else if (p.waiting) when (p.advice) {
                RecoveryAdvice.RECONNECTING -> "Card lost, reconnecting the reader…"
                RecoveryAdvice.UNLOCK -> "Paused, card lost. Unlock the phone."
                RecoveryAdvice.ALLOW_ACCESS -> "Paused, card lost. Allow access to the reader or replug it."
                RecoveryAdvice.REPLUG -> "Paused, card lost. Unplug the reader and plug it in again."
            } else when (p.phase) {
                Phase.CHECKING -> "Checking duplicates ${p.done}/${p.total}"
                Phase.COPYING -> (if (p.test) "Test import: file ${p.done}/${p.total}, nothing is saved" else "Copying ${p.done}/${p.total}") + if (Session.importingPhone) "" else ". Do not unplug the cable."
                else -> "Preparing…"
            }
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text, p.done, p.total))
        }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Card import", NotificationManager.IMPORTANCE_LOW))
        // Dokončení má zvuk: při dlouhém kopírování telefon leží stranou.
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Import finished", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Klepnutí na oznámení otevře appku (běžící okno se jen vynese dopředu). */
    private fun openApp(): android.app.PendingIntent = android.app.PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notification(text: String, done: Int, total: Int): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("LR Import Assistant")
            .setContentText(text)
            .setContentIntent(openApp())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(total, done, total == 0)
            .build()

    private fun finalNotification(r: ImportResult?) {
        val title = when {
            r == null -> "Import finished"
            r.test != null -> "Test import finished"
            r.outcome == Outcome.DONE && r.errors == 0 -> if (r.isPhone) "Import finished" else "Import finished, you can unplug the reader"
            r.outcome == Outcome.DONE -> "Import finished with errors"
            else -> "Import did not finish"
        }
        val n = Notification.Builder(this, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(r?.summaryLine() ?: "Finished")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }

    private companion object {
        @Volatile var running = false
        const val CHANNEL = "import"
        const val CHANNEL_DONE = "import-done"
        const val NOTIF_ID = 1001
        const val MARGIN = 200L * 1024 * 1024
        const val CARD_WAIT_MS = 300_000L
        /** Zamčený telefon kartu nepřipojí; čeká se déle, než ho někdo odemkne. */
        const val LOCKED_WAIT_MS = 30 * 60_000L
        /** Kolik výpadků se u jednoho souboru zkusí překonat. */
        const val WAIT_ROUNDS = 4
        const val TEST_MAX_FAILURES = 3
    }
}
