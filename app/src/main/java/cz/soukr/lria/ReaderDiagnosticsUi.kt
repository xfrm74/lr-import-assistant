package cz.soukr.lria

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Jedna řádka s upozorněním na stránce karty: kolik věcí může odpojování způsobovat; klepnutím se otevře diagnostika. */
@Composable
fun ReaderWarningLine(onClick: () -> Unit) {
    val context = LocalContext.current
    val warns by produceWarnings(context)
    if (warns > 0) TextButton(onClick = onClick) {
        Text("⚠ $warns ${if (warns == 1) "thing" else "things"} may disconnect the reader · details", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun produceWarnings(context: android.content.Context) = androidx.compose.runtime.produceState(0) {
    value = withContext(Dispatchers.IO) { ReaderDiagnostics.checks(context).count { it.warn } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderDiagnosticsSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var checks by remember { mutableStateOf<List<ReaderCheck>?>(null) }
    var events by remember { mutableStateOf<List<String>>(emptyList()) }
    var device by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(Unit) { device = withContext(Dispatchers.IO) { ReaderDiagnostics.deviceInfo(context) } }
    fun deviceText() = device.joinToString("\n") { "${it.first}: ${it.second}" }
    LaunchedEffect(tick) {
        while (true) {
            val (c, e) = withContext(Dispatchers.IO) { ReaderDiagnostics.checks(context) to ReaderEvents.recentLines(context, 150) }
            checks = c; events = e
            delay(3_000)
        }
    }
    var report by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<BugReportAnalyzer.Candidate>?>(null) }
    fun analyseCandidate(c: BugReportAnalyzer.Candidate) {
        candidates = null
        report = "Analysing ${c.label} …"
        Thread {
            report = try {
                val r = BugReportAnalyzer.analyse(c)
                ReaderEvents.log(context, "bug report analysed: ${c.label}: ${r.summary()}")
                val text = r.text()
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("bug report", text))
                "Copied to clipboard.\n\n$text"
            } catch (e: Exception) {
                "Could not read the bug report: ${CardProbe.causeChain(e)}"
            }
        }.start()
    }
    LaunchedEffect(Session.incomingReport) { Session.incomingReport?.let { report = it; Session.incomingReport = null } }
    val pickReport = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) Thread {
            val text = try {
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "bug report"
                val r = context.contentResolver.openInputStream(uri)!!.use { BugReportAnalyzer.analyse(name, it) }
                ReaderEvents.log(context, "bug report analysed: $name: ${r.summary()}")
                r.text()
            } catch (e: Exception) {
                "Could not read the file: ${CardProbe.causeChain(e)}"
            }
            report = text
        }.start()
    }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 760.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Reader diagnostics", style = MaterialTheme.typography.titleLarge)
            Text(
                "Checks of phone settings that can make a USB card reader drop out, and a timeline of USB, card, battery and " +
                    "temperature events (refreshes every 3 s).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(Modifier.weight(1f)) {
                items(checks.orEmpty(), key = { it.title }) { c ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(
                            (if (c.warn) "⚠ " else "✓ ") + c.title, style = MaterialTheme.typography.titleSmall,
                            color = if (c.warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                        Text(c.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    Text("Device (for comparing two devices)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    device.forEach { (k, v) ->
                        Text("$k: $v", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                    }
                    Text("Settings the app cannot read", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    ReaderDiagnostics.manualTips.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp)) }
                    Text("Timeline (newest first)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                    HorizontalDivider()
                }
                items(events.size) { i ->
                    Text(events[i], style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
            candidates?.let { list ->
                val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT) }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { candidates = null },
                    title = { Text("Bug reports in Downloads") },
                    text = {
                        LazyColumn {
                            items(list.size) { i ->
                                val c = list[i]
                                TextButton(onClick = { analyseCandidate(c) }, modifier = Modifier.fillMaxWidth()) {
                                    Text("${c.label}\n${fmt.format(java.util.Date(c.modified))}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { candidates = null }) { Text("Cancel") } },
                )
            }
            report?.let { text ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { report = null },
                    title = { Text("Bug report") },
                    text = { LazyColumn { item { Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } } },
                    confirmButton = {
                        val clipboard = androidx.compose.ui.platform.LocalClipboard.current
                        val scope = androidx.compose.runtime.rememberCoroutineScope()
                        TextButton(onClick = {
                            scope.launch { clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("bug report", text))) }
                        }) { Text("Copy") }
                    },
                    dismissButton = { TextButton(onClick = { report = null }) { Text("Close") } },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    report = "Looking for bug reports in Downloads…"
                    Thread {
                        val root = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                        val found = try { BugReportAnalyzer.list(root) } catch (_: Exception) { emptyList() }
                        if (found.isEmpty()) report = "No bug report (a folder or zip with bugreport*/dumpstate* .txt) found in Downloads or its subfolders."
                        else { report = null; candidates = found }
                    }.start()
                }, modifier = Modifier.weight(1f)) { Text("Bug reports in Downloads") }
                TextButton(onClick = { pickReport.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) { Text("Pick bug report") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    UsbPing.requestIfNeeded(context, force = true)
                    Thread { UsbPing.run(context, "manual test") }.start()
                }, modifier = Modifier.weight(1f)) { Text("Allow reader access") }
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, modifier = Modifier.weight(1f)) { Text("Notification access") }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    // Seznam „Optimalizace baterie“ appku často neukáže; stránka appky má Baterie i „Allow restricted settings“.
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, modifier = Modifier.weight(1f)) { Text("App settings") }
                val clipboard = androidx.compose.ui.platform.LocalClipboard.current
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Button(onClick = {
                    val text = checks.orEmpty().joinToString("\n") { (if (it.warn) "WARN " else "OK   ") + it.title + ": " + it.detail } +
                        "\n\nDevice\n" + deviceText() + "\n\n" + events.joinToString("\n")
                    scope.launch {
                        clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("reader diagnostics", text)))
                    }
                }, modifier = Modifier.weight(1f)) { Text("Copy") }
                TextButton(onClick = {
                    val text = checks.orEmpty().joinToString("\n") { (if (it.warn) "WARN " else "OK   ") + it.title + ": " + it.detail } +
                        "\n\nDevice\n" + deviceText() + "\n\n" + events.joinToString("\n")
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, "Share diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, modifier = Modifier.weight(1f)) { Text("Share") }
                TextButton(onClick = { ReaderEvents.clear(context); events = emptyList() }, modifier = Modifier.weight(1f)) { Text("Clear") }
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
            }
        }
    }
}
