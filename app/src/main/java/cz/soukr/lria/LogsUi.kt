package cz.soukr.lria

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SHOWN = 200
private const val COPIED_MAX = 2000

private class LogPage(val rows: List<LogRow>, val counts: Map<String, Int>, val sources: List<String>)

/** Společný seznam importů, chyb a smazaných dávek s filtry. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsSheet(initial: LogStatus, sourceLabel: (String) -> String, onClose: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val log = remember { SqliteImportLog.get(context) }
    var filter by remember { mutableStateOf(LogFilter(status = initial)) }
    var page by remember { mutableStateOf<LogPage?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(filter, reload) {
        page = withContext(Dispatchers.IO) { LogPage(log.query(filter, SHOWN), log.counts(filter), log.sources()) }
    }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    val errorsOnly = filter.status == LogStatus.ERRORS
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(if (errorsOnly) "Clear errors?" else "Clear all logs?") },
            text = {
                Text(
                    if (errorsOnly) "All errors will be removed from the list. Copied files are not affected."
                    else "The whole list will be emptied, errors included. The app still remembers which files it has copied, so nothing is imported twice.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { if (errorsOnly) log.clearErrors() else log.clearActivity() }
                        reload++
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val p = page
            val counts = p?.counts.orEmpty()
            fun count(s: LogStatus) = if (s.db == null) counts.values.sum() else counts[s.db] ?: 0
            val total = count(filter.status)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Logs", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(
                    enabled = total > 0,
                    onClick = {
                        scope.launch {
                            val text = withContext(Dispatchers.IO) { log.query(filter, COPIED_MAX).joinToString("\n") { logLine(it) } }
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("log", text)))
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text("Copy") }
                if (filter.unnarrowed && (filter.status == LogStatus.ALL || errorsOnly)) {
                    TextButton(onClick = { confirmClear = true }, enabled = total > 0) {
                        Text(if (errorsOnly) "Clear errors" else "Clear all")
                    }
                }
            }
            ChipRow {
                LogStatus.entries.forEach { s ->
                    FilterChip(
                        selected = filter.status == s, onClick = { filter = filter.copy(status = s) },
                        label = { Text("${s.label} ${Fmt.num(count(s))}") },
                    )
                }
            }
            ChipRow {
                LogPeriod.entries.forEach { d ->
                    FilterChip(selected = filter.period == d, onClick = { filter = filter.copy(period = d) }, label = { Text(d.label) })
                }
            }
            val sources = p?.sources.orEmpty()
            if (sources.size > 1) {
                ChipRow {
                    FilterChip(selected = filter.cardUuid == null, onClick = { filter = filter.copy(cardUuid = null) }, label = { Text("All sources") })
                    sources.forEach { uuid ->
                        FilterChip(
                            selected = filter.cardUuid == uuid, onClick = { filter = filter.copy(cardUuid = uuid) },
                            label = { Text(sourceLabel(uuid)) },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = filter.query, onValueChange = { filter = filter.copy(query = it) }, singleLine = true,
                label = { Text("Search file, batch or message") }, modifier = Modifier.fillMaxWidth(),
                trailingIcon = if (filter.query.isEmpty()) null else {
                    { TextButton(onClick = { filter = filter.copy(query = "") }) { Text("✕") } }
                },
            )
            val rows = p?.rows.orEmpty()
            val top = rows.filter { it.status == "ERROR" }.mapNotNull { it.message }.groupingBy { it }.eachCount().maxByOrNull { it.value }
            if (top != null && top.value >= 5) Banner("${Fmt.num(top.value)} files: ${top.key}", Tone.Error)
            if (p != null && rows.isEmpty()) {
                Text("Nothing matches.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            }
            if (total > rows.size && rows.isNotEmpty()) {
                Text(
                    "Showing the newest ${Fmt.num(rows.size)} of ${Fmt.num(total)}.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(Modifier.weight(1f)) {
                items(rows) { row -> LogRowView(row, if (sources.size > 1 && filter.cardUuid == null) sourceLabel(row.cardUuid) else null) }
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun LogRowView(row: LogRow, source: String?) {
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row {
            Text(
                row.sourcePath, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text(logTime(row.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            when (row.status) {
                "ERROR" -> row.message ?: "Error"
                "DELETED" -> "Deleted · ${row.message.orEmpty()}"
                else -> "${row.status.lowercase().replaceFirstChar { it.uppercase() }} → ${row.batch ?: "?"}/${row.destName ?: "?"}"
            } + (source?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (row.status == "ERROR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

/** Čas záznamu: jen hodiny, pokud je to dnes, jinak i datum. */
private fun logTime(epoch: Long): String {
    val day = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
    val sameDay = day.format(Date(epoch)) == day.format(Date())
    return SimpleDateFormat(if (sameDay) "HH:mm:ss" else "MM-dd HH:mm", Locale.ROOT).format(Date(epoch))
}
