package cz.soukr.lria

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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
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
    /** Popis běžící kontroly; `null` = nic neběží. */
    var running by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var report by remember { mutableStateOf<BatchVerifier.Report?>(null) }
    /** Kontrola obsahu ARW v telefonu; `null` = neproběhla (dávka v telefonu není, nebo ji uživatel zastavil). */
    var damage by remember { mutableStateOf<DamageReport.CheckResult?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val stop = remember { AtomicBoolean(false) }

    LaunchedEffect(cardUuid) {
        val all = withContext(Dispatchers.IO) { log.verifyBatches() }
        // Dávky vložené karty nahoře.
        batches = all.sortedBy { it.cardUuid != cardUuid }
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

    fun start(b: VerifyBatch, what: String, check: (onProgress: (Long, Long) -> Unit) -> BatchVerifier.Report) {
        stop.set(false); running = what; progress = 0f; failure = null; damage = null
        scope.launch {
            try {
                // Výsledek se ukáže až po obou krocích, aby se „OK“ neobjevilo před kontrolou obsahu.
                report = withContext(Dispatchers.IO) {
                    val result = check { d, t -> progress = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else 1f }
                    val dir = File(inbox, b.batch)
                    if (result.verdict != BatchVerifier.Verdict.STOPPED && dir.isDirectory) {
                        running = "Checking file contents…"
                        progress = 0f
                        val files = DamageReport.candidates(dir)
                        damage = try {
                            DamageReport.check(
                                files, progress = { progress = it.toFloat() / files.size },
                                tick = { if (stop.get()) throw ContentCheckStopped() },
                                originals = originalNames(log.verifyEntries(b.cardUuid, b.batch)),
                            )
                        } catch (e: ContentCheckStopped) {
                            null
                        }
                        damage?.let {
                            ReaderEvents.log(context.applicationContext, "damage check: ${b.batch} ${it.text.lineSequence().take(8).joinToString(" | ")}")
                        }
                    }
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

    previewBatch?.let { BatchPreviewDialog(inbox, it) { previewBatch = null } }
    filesOf?.let { BatchFilesDialog(log, it) { filesOf = null } }

    // Běžící kontrolu ukončí jen tlačítko Stop, ne klepnutí vedle nebo stažení okna.
    ModalBottomSheet(
        onDismissRequest = { close() }, sheetState = sheetState, sheetGesturesEnabled = running == null,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = running == null, shouldDismissOnClickOutside = running == null,
        ),
    ) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val chosen = picked
            val cardReady = chosen != null && scan != null && chosen.cardUuid == cardUuid
            val folderThere = chosen != null && File(inbox, chosen.batch).isDirectory
            Text("Verify backup", style = MaterialTheme.typography.titleLarge)
            Text(
                "Pick an import batch. Compare with card reads its files again from the card and compares them with " +
                    "the checksums saved at copy time. Check phone files tests that the copies on the phone have not " +
                    "changed since. Both also look for damaged data inside uncompressed Sony ARW files. " +
                    "Nothing is written to the card.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val list = batches
            val r = report
            when {
                list == null -> Text("Reading the log…", style = MaterialTheme.typography.bodyMedium)
                list.isEmpty() -> Text("The log has no batches yet.", style = MaterialTheme.typography.bodyMedium)
                r != null -> ReportView(r, damage, stop.get(), Modifier.weight(1f))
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
            running?.let { what ->
                ThickProgress(progress, "$what ${(progress * 100).toInt()} percent")
                Text("$what ${(progress * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
            }
            failure?.let { Banner(it, Tone.Error) }
            if (running == null && r == null && chosen != null && !cardReady && chosen.cardUuid != PhoneSource.UUID) {
                Text(
                    "To compare with the card, insert ${sourceLabel(chosen.cardUuid)}.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { if (running != null) stop.set(true) else close() }) { Text(if (running != null) "Stop" else "Close") }
                if (r != null) {
                    damage?.let { d ->
                        TextButton(onClick = {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText("verify", "${picked?.batch}\n${d.text}"))
                        }) { Text("Copy") }
                    }
                    Button(onClick = { report = null }, modifier = Modifier.weight(1f)) { Text("Verify another") }
                } else {
                    OutlinedButton(
                        enabled = running == null && folderThere,
                        onClick = {
                            val b = picked ?: return@OutlinedButton
                            start(b, "Checking phone files…") { onProgress ->
                                BatchVerifier.verifyPhone(
                                    log.verifyEntries(b.cardUuid, b.batch), File(inbox, b.batch),
                                    cancelled = { stop.get() }, onProgress = onProgress,
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Check phone files") }
                    Button(
                        enabled = running == null && cardReady,
                        onClick = {
                            val b = picked ?: return@Button
                            // Jako při importu: před každým čtením se soubor vyhodí z mezipaměti, ať jde z karty.
                            val files = scan?.files?.map { it.copy(source = UncachedSource(it.source)) } ?: return@Button
                            start(b, "Reading the card…") { onProgress ->
                                BatchVerifier.verify(
                                    log.verifyEntries(b.cardUuid, b.batch), files, log.copiedKeys(b.cardUuid),
                                    File(inbox, b.batch).takeIf { it.isDirectory },
                                    cancelled = { stop.get() },
                                    recover = { waitForCard(context, files) { stop.get() } },
                                    onProgress = onProgress,
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Compare with card") }
                }
            }
        }
    }
}

private class ContentCheckStopped : RuntimeException()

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
private fun ReportView(r: BatchVerifier.Report, damage: DamageReport.CheckResult?, stopped: Boolean, modifier: Modifier) {
    val sections = listOf(
        "Could not be read from the card (reader dropped out)" to r.readErrors,
        "Card returned wrong data, a re-read matched the backup" to r.badReads,
        "Checksum mismatch (backup differs from the card)" to r.mismatch,
        "On the card but not in the backup (same time range)" to r.missingInBackup,
        "Backup file differs from the log (lria-inbox)" to r.inboxMismatch,
        "Missing in lria-inbox on the phone" to r.missingInInbox,
        "In the backup but no longer on the card (informational)" to r.missingOnCard,
    )
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            val counts = "${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} checked files match."
            val (tone, head) = when (r.verdict) {
                BatchVerifier.Verdict.OK -> Tone.Success to "OK. $counts"
                BatchVerifier.Verdict.STOPPED -> Tone.Info to "Stopped, the result is incomplete. $counts"
                BatchVerifier.Verdict.INCOMPLETE ->
                    Tone.Warning to if (r.checked == 0) "Nothing could be compared." else "Incomplete. $counts Some files were not there to compare."
                BatchVerifier.Verdict.PROBLEMS -> Tone.Error to "Problems found. $counts"
            }
            val bad = damage?.suspects?.size ?: 0
            when {
                // Shoda s logem neznamená, že je soubor v pořádku: mohl být vadný už při kopírování.
                bad > 0 && r.verdict != BatchVerifier.Verdict.PROBLEMS ->
                    Banner("Check needed. $counts ${Fmt.num(bad)} files look damaged.", Tone.Warning)
                damage == null && stopped && r.verdict == BatchVerifier.Verdict.OK ->
                    Banner("Stopped, file contents were not checked. $counts", Tone.Info)
                else -> Banner(head, tone)
            }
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
        damage?.suspects?.takeIf { it.isNotEmpty() }?.let { suspects ->
            item { Text("Look damaged: ${suspects.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(suspects) { SuspectItem(it) }
        }
        item { StatsView(r.stats) }
        for ((title, lines) in sections) {
            if (lines.isEmpty()) continue
            item { Text("$title: ${lines.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(lines.take(200)) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            if (lines.size > 200) item { Text("… and ${lines.size - 200} more", style = MaterialTheme.typography.bodySmall) }
        }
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
