package cz.soukr.lria

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kontrola hotové dávky zálohy. S vloženou kartou se soubory znovu přečtou z karty a porovná se jejich CRC32C
 * s logem; bez karty jde projít dávky, prohlédnout je a zkontrolovat soubory v telefonu. Na kartu se nezapisuje.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyBackupSheet(cardUuid: String?, scan: CardScan?, inbox: File, sourceLabel: (String) -> String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val log = remember { SqliteImportLog.get(context) }
    var batches by remember { mutableStateOf<List<VerifyBatch>?>(null) }
    var picked by remember { mutableStateOf<VerifyBatch?>(null) }
    var previewBatch by remember { mutableStateOf<String?>(null) }
    var filesOf by remember { mutableStateOf<VerifyBatch?>(null) }
    /** Stav běžící kontroly; `null` = nic neběží. */
    var running by remember { mutableStateOf<Running?>(null) }
    var report by remember { mutableStateOf<BatchVerifier.Report?>(null) }
    /** Kontrola obsahu ARW v telefonu; `null` = neproběhla (dávka v telefonu není, nebo ji uživatel zastavil). */
    var damage by remember { mutableStateOf<DamageReport.CheckResult?>(null) }
    /** Proč obsah souborů zkontrolovaný není; `null` = zkontrolovaný je. */
    var contentNote by remember { mutableStateOf<String?>(null) }
    /** Jaké porovnání výsledek ukazuje. */
    var method by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf<VerifySummary?>(null) }
    var confirmStop by remember { mutableStateOf(false) }
    /** Otevřený prohlížeč: kolikátý poškozený soubor a v jakém přiblížení. */
    var viewing by remember { mutableStateOf<Pair<Int, Zoom>?>(null) }
    val history = remember { VerifyHistory(context) }
    var failure by remember { mutableStateOf<String?>(null) }
    val stop = remember { AtomicBoolean(false) }

    LaunchedEffect(cardUuid) {
        val all = withContext(Dispatchers.IO) { log.verifyBatches() }
        // Dávky vložené karty nahoře.
        batches = all.sortedBy { it.cardUuid != cardUuid }
        if (picked == null) picked = batches?.firstOrNull { it.cardUuid == cardUuid }
    }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    // Kontrola celé dávky trvá i desítky minut; displej se při ní nezhasíná.
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(running != null) {
        view.keepScreenOn = running != null
        onDispose { view.keepScreenOn = false }
    }

    fun close() { stop.set(true); onClose() }

    fun start(
        b: VerifyBatch, title: String,
        check: (onProgress: (Long, Long) -> Unit, onStep: (BatchVerifier.Step) -> Unit) -> BatchVerifier.Report,
    ) {
        stop.set(false); running = Running(b, title); failure = null; damage = null; contentNote = null; summary = null; method = title
        scope.launch {
            try {
                // Výsledek se ukáže až po obou krocích, aby se „OK“ neobjevilo před kontrolou obsahu.
                report = withContext(Dispatchers.IO) {
                    val result = check(
                        { d, t -> running = running?.copy(done = d, total = t) },
                        { step -> running = running?.copy(step = step) },
                    )
                    val dir = File(inbox, b.batch)
                    contentNote = when {
                        !dir.isDirectory -> GONE
                        result.verdict == BatchVerifier.Verdict.STOPPED -> "File contents were not checked (stopped)."
                        else -> null
                    }
                    if (contentNote == null) {
                        val files = DamageReport.candidates(dir)
                        val problems = result.readErrors.size + result.mismatch.size + result.missingInInbox.size + result.inboxMismatch.size
                        running = running?.copy(
                            content = true, step = null, done = 0, total = files.size.toLong(), startedAt = System.currentTimeMillis(),
                            firstProblems = problems,
                        )
                        damage = try {
                            DamageReport.check(
                                files,
                                progress = {
                                    running = running?.copy(
                                        done = it.toLong(),
                                        step = BatchVerifier.Step(it + 1, files.size, files[it].name, "Looking for damaged data", 0),
                                    )
                                },
                                tick = { if (stop.get()) throw ContentCheckStopped() },
                                originals = originalNames(log.verifyEntries(b.cardUuid, b.batch)),
                            )
                        } catch (e: ContentCheckStopped) {
                            contentNote = "File contents were not checked (stopped)."
                            null
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Hotové porovnání se kvůli tomu nezahodí.
                            contentNote = "File contents could not be checked: ${CardProbe.causeChain(e)}"
                            null
                        }
                        damage?.let {
                            ReaderEvents.log(context.applicationContext, "damage check: ${b.batch} ${it.text.lineSequence().take(8).joinToString(" | ")}")
                        }
                    }
                    // Verdikt: kromě porovnání se počítá kopie v telefonu, obsah souborů a zbytek karty.
                    val fromCard = title == "Compare with card"
                    val suspects = damage?.suspects.orEmpty()
                    val notCopied = if (!fromCard) 0 else {
                        val copied = log.copiedKeys(b.cardUuid)
                        scan?.files.orEmpty().count { BatchVerifier.key(it.relativePath, it.size) !in copied }
                    }
                    val verdict = VerifySummary.of(
                        result, fromCard, gone = !dir.isDirectory,
                        unreadable = suspects.count { it.unreadable }, damaged = suspects.count { !it.unreadable },
                        uncheckedContent = damage?.skipped ?: 0, contentNote = contentNote?.takeIf { it != GONE },
                        notCopied = notCopied, unsupported = if (fromCard) scan?.ignored?.size ?: 0 else 0,
                    )
                    history.put(b, title, verdict)
                    summary = verdict
                    result
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = "The check could not finish: ${CardProbe.causeChain(e)}"
            } finally {
                running = null
            }
        }
    }

    previewBatch?.let { name ->
        BatchPreviewDialog(
            inbox, name,
            originals = { originalNames(log.verifyBatches().filter { it.batch == name }.flatMap { log.verifyEntries(it.cardUuid, it.batch) }) },
        ) { previewBatch = null }
    }
    filesOf?.let { BatchFilesDialog(log, it) { filesOf = null } }

    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text("Stop checking?") },
        text = { Text("The result will be incomplete.") },
        confirmButton = { TextButton(onClick = { stop.set(true); confirmStop = false }) { Text("Stop") } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep checking") } },
    )
    viewing?.let { (at, zoom) ->
        val items = damage?.suspects.orEmpty().map { ViewerItem(it.file, it.title, it.findings) }
        if (items.isNotEmpty()) ImageViewer(items, at, zoom) { viewing = null }
    }

    // Běžící kontrolu ukončí jen tlačítko Stop a hotový výsledek jen tlačítka, ne klepnutí vedle nebo stažení okna.
    val locked = running != null || report != null
    ModalBottomSheet(
        onDismissRequest = { close() }, sheetState = sheetState, sheetGesturesEnabled = !locked,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !locked, shouldDismissOnClickOutside = !locked),
    ) {
        // Zpět z výsledku vede na seznam dávek.
        BackHandler(enabled = locked) { if (running == null) report = null }
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val chosen = picked
            val cardReady = chosen != null && scan != null && chosen.cardUuid == cardUuid
            val folderThere = chosen != null && File(inbox, chosen.batch).isDirectory
            val now = running
            Text(if (now != null) "Verifying backup" else "Verify backup", style = MaterialTheme.typography.titleLarge)
            if (now == null && report == null) Text(
                "Pick a batch. Nothing is written to the card.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val list = batches
            val r = report
            when {
                list == null -> Text("Reading the log…", style = MaterialTheme.typography.bodyMedium)
                list.isEmpty() -> Text("The log has no batches yet.", style = MaterialTheme.typography.bodyMedium)
                now != null -> RunningView(now, stop.get(), File(inbox, now.batch.batch).isDirectory, Modifier.weight(1f))
                r != null && summary != null -> ReportView(
                    r, summary!!, damage, contentNote, "${picked?.batch?.let(RemoteBackup::prettyName)} · $method",
                    onOpen = { at, zoom -> viewing = at to zoom }, Modifier.weight(1f),
                )
                else -> LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { "${it.cardUuid}/${it.batch}" }) { b ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = running == null) { picked = b }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val there = File(inbox, b.batch).isDirectory
                            RadioButton(selected = chosen == b, onClick = null)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(RemoteBackup.prettyName(b.batch), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${b.batch} · ${Fmt.num(b.files)} files · ${Bytes.format(b.bytes)}",
                                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    sourceLabel(b.cardUuid) + if (there) "" else " · no longer in lria-inbox",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // Po kontrole se seznam kreslí znovu, takže je tu vždy poslední výsledek.
                                val last = history.get(b)
                                Text(
                                    if (last == null) "Not verified yet"
                                    else "${lastCheckTime(last.time)} · ${last.method}: ${last.headline}",
                                    style = MaterialTheme.typography.bodySmall, maxLines = 3,
                                    color = when (last?.tone) {
                                        Tone.Success -> LocalSuccess.current.strong
                                        Tone.Warning -> LocalWarning.current.strong
                                        Tone.Error -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            // Náhled celé zálohované složky z telefonu (bez čtení karty).
                            Column(horizontalAlignment = Alignment.End) {
                                TextButton(onClick = { previewBatch = b.batch }, enabled = running == null && there) { Text("Preview") }
                                // Seznam je z logu, takže funguje i po smazání dávky z telefonu.
                                TextButton(onClick = { filesOf = b }, enabled = running == null) { Text("Files") }
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            failure?.let { Banner(it, Tone.Error) }
            if (running == null && r == null && chosen != null && !cardReady && chosen.cardUuid != PhoneSource.UUID) {
                Text(
                    if (chosen.cardUuid == cardUuid) "The card's file list is still being read, Compare with card will be ready in a moment."
                    else "To compare with the card, insert ${sourceLabel(chosen.cardUuid)}.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (now == null && r == null) {
                if (chosen == null) Text("Select a batch to verify.", style = MaterialTheme.typography.bodySmall)
                else if (!folderThere) Text("This batch is no longer on the phone.", style = MaterialTheme.typography.bodySmall)
            }
            if (now != null) {
                Button(onClick = { confirmStop = true }, enabled = !stop.get(), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text("Stop") }
            } else if (r != null) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(
                            android.content.ClipData.newPlainText("verify", fullReport(picked?.batch.orEmpty(), method, summary, r, damage)),
                        )
                    },
                ) { Text("Copy report") }
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { close() }) { Text("Close") }
                    Button(onClick = { report = null }, modifier = Modifier.weight(1f)) { Text("Back to batches") }
                }
            } else {
                // Porovnání s kartou je hlavní cesta: jen to řekne, jestli jde kartu znovu použít.
                Button(
                    enabled = cardReady,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val b = picked ?: return@Button
                        // Jako při importu: před každým čtením se soubor vyhodí z mezipaměti, ať jde z karty.
                        val files = scan?.files?.map { it.copy(source = UncachedSource(it.source)) } ?: return@Button
                        start(b, "Compare with card") { onProgress, onStep ->
                            BatchVerifier.verify(
                                log.verifyEntries(b.cardUuid, b.batch), files, log.copiedKeys(b.cardUuid),
                                File(inbox, b.batch).takeIf { it.isDirectory },
                                cancelled = { stop.get() },
                                recover = { waitForCard(context, files) { stop.get() } },
                                onProgress = onProgress, onStep = onStep,
                            )
                        }
                    },
                ) { Text("Compare with card") }
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { close() }) { Text("Close") }
                    OutlinedButton(
                        enabled = folderThere,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val b = picked ?: return@OutlinedButton
                            start(b, "Check phone files") { onProgress, onStep ->
                                BatchVerifier.verifyPhone(
                                    log.verifyEntries(b.cardUuid, b.batch), File(inbox, b.batch),
                                    cancelled = { stop.get() }, onProgress = onProgress, onStep = onStep,
                                )
                            }
                        },
                    ) { Text("Check phone files") }
                }
            }
        }
    }
}

private fun lastCheckTime(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.ENGLISH)
        .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))

/** Nálezy porovnání po skupinách, pro obrazovku i pro „Copy report“. */
private fun sections(r: BatchVerifier.Report) = listOf(
    "Could not be read from the card (reader dropped out)" to r.readErrors,
    "Card returned wrong data, a re-read matched the backup" to r.badReads,
    "Checksum mismatch (backup differs from the card)" to r.mismatch,
    "On the card but not in the backup (same time range)" to r.missingInBackup,
    "Backup file differs from the log (lria-inbox)" to r.inboxMismatch,
    "Missing in lria-inbox on the phone" to r.missingInInbox,
    "In the backup but no longer on the card (informational)" to r.missingOnCard,
)

private fun fullReport(
    batch: String, method: String, summary: VerifySummary?, r: BatchVerifier.Report, damage: DamageReport.CheckResult?,
): String = buildString {
    appendLine("$batch · $method")
    summary?.let { appendLine(it.headline); appendLine(it.next) }
    for ((title, lines) in sections(r)) if (lines.isNotEmpty()) {
        appendLine(); appendLine("$title: ${lines.size}"); lines.forEach { appendLine("  $it") }
    }
    damage?.let { appendLine(); append(it.text) }
}

private class ContentCheckStopped : RuntimeException()

/** Běžící kontrola: nejdřív porovnání (počítá se v bajtech), pak obsah ARW ([content], počítá se v souborech). */
private data class Running(
    val batch: VerifyBatch,
    val title: String,
    val content: Boolean = false,
    val step: BatchVerifier.Step? = null,
    val done: Long = 0,
    val total: Long = 0,
    val startedAt: Long = System.currentTimeMillis(),
    /** Počet problémů z porovnání, ať je vidět i během druhého kroku. */
    val firstProblems: Int = 0,
) {
    val fromCard get() = title == "Compare with card"
}

private const val GONE = "File contents were not checked: the batch is no longer on this phone."

@Composable
private fun RunningView(run: Running, stopping: Boolean, folderThere: Boolean, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "${RemoteBackup.prettyName(run.batch.batch)} · ${Fmt.num(run.batch.files)} files · ${Bytes.format(run.batch.bytes)}",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            if (run.fromCard) "Each file is read from the card, then the phone copy is checked. Keep the reader plugged in and stay in this app."
            else "Each phone copy is read and compared with the checksum saved at import.",
            style = MaterialTheme.typography.bodySmall,
        )
        val first = if (run.firstProblems > 0) "Done · problems: ${Fmt.num(run.firstProblems)}" else "Done"
        CheckStep("1. ${run.title}", if (run.content) first else null, run.takeIf { !it.content })
        CheckStep(
            "2. Look for damaged data (ARW)",
            if (run.content) null else if (folderThere) "Waiting" else "Will be skipped: the batch is no longer on this phone",
            run.takeIf { it.content },
        )
        if (stopping) Text("Stopping…", style = MaterialTheme.typography.bodyMedium)
    }
}

/** Jeden krok: hotový a čekající jen jako řádek, běžící s ukazatelem a podrobnostmi. */
@Composable
private fun CheckStep(title: String, state: String?, run: Running?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (run == null) {
            Text(state.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        val part = if (run.total > 0) (run.done.toFloat() / run.total).coerceIn(0f, 1f) else 0f
        ThickProgress(part, "$title, ${(part * 100).toInt()} percent")
        val seconds = (System.currentTimeMillis() - run.startedAt) / 1000
        val waiting = run.step?.action?.startsWith("Waiting") == true
        val left = if (!waiting && seconds >= 3 && part > 0.01f) " · about ${Fmt.duration((seconds * (1 - part) / part).toLong())} left" else ""
        val amount = if (run.content) "" else " · ${Bytes.format(run.done)} of ${Bytes.format(run.total)}"
        Text("${(part * 100).toInt()} %$amount$left", style = MaterialTheme.typography.bodyMedium)
        run.step?.let { s ->
            Text("File ${Fmt.num(s.number)} of ${Fmt.num(s.count)}", style = MaterialTheme.typography.bodyMedium)
            Text(s.name, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Běžné střídání karta/telefon se neukazuje (jen by blikalo), výjimky ano.
            if (waiting) Banner("Card stopped responding. Keep the phone unlocked. Waiting for the card…", Tone.Warning)
            else if (s.action.startsWith("Data differs")) Banner(s.action, Tone.Warning)
            if (s.problems > 0) Banner("Problems so far: ${Fmt.num(s.problems)}", Tone.Error)
        }
    }
}

/** Soubory dávky: původní název (s pořadovým číslem z foťáku) a nový název v `lria-inbox`. */
@Composable
private fun BatchFilesDialog(log: SqliteImportLog, batch: VerifyBatch, onClose: () -> Unit) {
    var entries by remember { mutableStateOf<List<VerifyEntry>?>(null) }
    LaunchedEffect(batch) {
        entries = withContext(Dispatchers.IO) { log.verifyEntries(batch.cardUuid, batch.batch).sortedBy { it.destName } }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(RemoteBackup.prettyName(batch.batch)) },
        text = {
            val list = entries
            if (list == null) Text("Reading the log…") else SelectionContainer {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(list) { e ->
                        Column {
                            Text(e.sourcePath.substringAfterLast('/'), style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
                            Text(
                                e.destName ?: "?", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** Čtečku při kontrole opravuje zkušební čtení na pozadí ([CardProbe]); tady se jen čeká, až karta zase čte. */
private fun waitForCard(context: android.content.Context, files: List<SourceFile>, stopped: () -> Boolean): Boolean {
    if (!ReaderRecovery.enabled(context)) return false
    val until = System.currentTimeMillis() + 3 * 60_000L
    while (System.currentTimeMillis() < until && !stopped()) {
        if (CardCheck.readable(files.map { it.source to it.size })) return true
        Thread.sleep(3_000)
    }
    return false
}

@Composable
private fun ReportView(
    r: BatchVerifier.Report, summary: VerifySummary, damage: DamageReport.CheckResult?, contentNote: String?, header: String,
    onOpen: (Int, Zoom) -> Unit, modifier: Modifier,
) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Text(header, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Banner(summary.headline, summary.tone)
            Text(summary.next, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            contentNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            damage?.let { d ->
                if (d.clean + d.suspects.size + d.skipped > 0) Text(
                    "Contents of uncompressed ARW: ${Fmt.num(d.clean)} with no damage found" +
                        (if (d.skipped > 0) ", ${Fmt.num(d.skipped)} could not be checked" else "") +
                        ". Other formats are not checked, and damage in smooth areas cannot be seen.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (r.notChecked > 0) Text(
                "The card stopped responding, ${Fmt.num(r.notChecked)} files were not checked. Unplug the reader, plug it in again and repeat.",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
            )
            if (r.noChecksum > 0) Text(
                "${r.noChecksum} files have no checksum in the log; only their size was compared.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        for ((title, lines) in sections(r)) {
            if (lines.isEmpty()) continue
            item { Text("$title: ${lines.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(lines.take(200)) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            if (lines.size > 200) item { Text("… and ${lines.size - 200} more", style = MaterialTheme.typography.bodySmall) }
        }
        damage?.suspects?.takeIf { it.isNotEmpty() }?.let { suspects ->
            // Nejdřív soubory, které nejdou otevřít vůbec.
            val ordered = suspects.indices.sortedByDescending { suspects[it].unreadable }
            item { Text("Broken or damaged-looking: ${suspects.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(ordered) { i -> SuspectItem(suspects[i]) { zoom -> onOpen(i, zoom) } }
        }
        item { StatsView(r.stats) }
    }
}

@Composable
private fun StatsView(st: BatchVerifier.Stats) {
    if (st.cardBytes == 0L && st.totalMillis == 0L) return
    fun group(m: Map<String, Pair<Int, Long>>) = m.entries.joinToString(" · ") { "${it.key} ${Fmt.num(it.value.first)}× ${Bytes.format(it.value.second)}" }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Statistics", style = MaterialTheme.typography.titleSmall)
        Text(
            "Read ${Bytes.format(st.cardBytes)} from the card in ${Fmt.duration(st.cardMillis / 1000)} (avg " +
                "${"%.1f".format(java.util.Locale.ROOT, st.avgMBps)} MB/s); whole run ${Fmt.duration(st.totalMillis / 1000)}.",
            style = MaterialTheme.typography.bodySmall,
        )
        st.slowestFile?.let {
            Text("Slowest file: $it, ${"%.1f".format(java.util.Locale.ROOT, st.slowestMBps)} MB/s.", style = MaterialTheme.typography.bodySmall)
        }
        if (st.retries > 0) Text("Read retries after errors: ${st.retries}.", style = MaterialTheme.typography.bodySmall)
        if (st.byModel.isNotEmpty()) Text("By camera: ${group(st.byModel)}", style = MaterialTheme.typography.bodySmall)
        if (st.byExtension.isNotEmpty()) Text("By type: ${group(st.byExtension)}", style = MaterialTheme.typography.bodySmall)
    }
}
