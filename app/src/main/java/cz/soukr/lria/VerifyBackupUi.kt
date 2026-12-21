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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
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
 * Kontrola jedné hotové dávky zálohy proti kartě: vybere se dávka, soubory se znovu přečtou z karty
 * a porovná se jejich CRC32C s logem. Na kartu se nezapisuje.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyBackupSheet(cardUuid: String?, scan: CardScan?, inbox: File, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val log = remember { SqliteImportLog.get(context) }
    var batches by remember { mutableStateOf<List<VerifyBatch>?>(null) }
    var picked by remember { mutableStateOf<String?>(null) }
    var previewBatch by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var report by remember { mutableStateOf<BatchVerifier.Report?>(null) }
    val stop = remember { AtomicBoolean(false) }

    LaunchedEffect(cardUuid) {
        batches = if (cardUuid == null) emptyList() else withContext(Dispatchers.IO) { log.verifyBatches(cardUuid) }
    }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    fun close() { stop.set(true); onClose() }

    previewBatch?.let { BatchPreviewDialog(inbox, it) { previewBatch = null } }

    ModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Verify backup", style = MaterialTheme.typography.titleLarge)
            Text(
                "Pick an import batch. Its files are read again from the card and compared with the checksums " +
                    "saved at copy time. Nothing is written to the card.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val list = batches
            val r = report
            when {
                cardUuid == null || scan == null ->
                    Text("Insert the card the batch came from.", style = MaterialTheme.typography.bodyMedium)
                list == null -> Text("Reading the log…", style = MaterialTheme.typography.bodyMedium)
                list.isEmpty() -> Text("The log has no batches from this card.", style = MaterialTheme.typography.bodyMedium)
                r != null -> ReportView(r, Modifier.weight(1f))
                else -> LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { it.batch }) { b ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !running) { picked = b.batch }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = picked == b.batch, onClick = null)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(RemoteBackup.prettyName(b.batch), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${b.batch} · ${Fmt.num(b.files)} files · ${Bytes.format(b.bytes)}",
                                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // Náhled celé zálohované složky z telefonu (bez čtení karty).
                            TextButton(
                                onClick = { previewBatch = b.batch },
                                enabled = !running && File(inbox, b.batch).isDirectory,
                            ) { Text("Preview") }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            if (running) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text("Reading the card… ${(progress * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { close() }, modifier = Modifier.weight(1f)) { Text(if (running) "Stop" else "Close") }
                if (report != null) {
                    Button(onClick = { report = null }, modifier = Modifier.weight(1f)) { Text("Verify another") }
                } else {
                    Button(
                        enabled = !running && picked != null && cardUuid != null && scan != null,
                        onClick = {
                            val batch = picked ?: return@Button
                            val uuid = cardUuid ?: return@Button
                            val files = scan?.files ?: return@Button
                            stop.set(false); running = true; progress = 0f
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    val entries = log.verifyEntries(uuid, batch)
                                    val keys = log.copiedKeys(uuid)
                                    val dir = File(inbox, batch).takeIf { it.isDirectory }
                                    BatchVerifier.verify(entries, files, keys, dir, cancelled = { stop.get() }) { d, t ->
                                        progress = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else 1f
                                    }
                                }
                                running = false
                                report = res
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Verify") }
                }
            }
        }
    }
}

@Composable
private fun ReportView(r: BatchVerifier.Report, modifier: Modifier) {
    val sections = listOf(
        "Could not be read from the card (reader dropped out)" to r.readErrors,
        "Checksum mismatch (backup differs from the card)" to r.mismatch,
        "On the card but not in the backup (same time range)" to r.missingInBackup,
        "Backup file differs from the log (lria-inbox)" to r.inboxMismatch,
        "Missing in lria-inbox on the phone" to r.missingInInbox,
        "In the backup but no longer on the card (informational)" to r.missingOnCard,
    )
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            val head = when {
                r.cancelled -> "Stopped. Result is incomplete."
                r.clean -> "OK. ${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} files match."
                else -> "Differences found. ${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} files match."
            }
            Text(
                head, style = MaterialTheme.typography.titleMedium,
                color = if (r.clean) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            if (r.noChecksum > 0) Text(
                "${r.noChecksum} files have no checksum in the log; only their size was compared.",
                style = MaterialTheme.typography.bodySmall,
            )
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
