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
    LaunchedEffect(tick) {
        while (true) {
            val (c, e) = withContext(Dispatchers.IO) { ReaderDiagnostics.checks(context) to ReaderEvents.recentLines(context, 150) }
            checks = c; events = e
            delay(3_000)
        }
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
                    Text("Direct read test (experimental)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "Reads the card over USB without Android, to see whether reading survives a dropped connection. " +
                            "Eject the card in Android first. Nothing is written to the card. Replug the reader afterwards.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    var problem by remember { mutableStateOf<String?>(null) }
                    var active by remember { mutableStateOf(DirectTestService.running) }
                    LaunchedEffect(Unit) { while (true) { active = DirectTestService.running; delay(1_000) } }
                    Button(onClick = {
                        if (active) DirectTestService.stop(context) else problem = DirectTestService.start(context)
                    }) { Text(if (active) "Stop test" else "Start test") }
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    Text("Reader port reset (experimental)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "Restarts the USB port of the reader, like replugging it. The import uses it when the reader stops answering. " +
                            "Do not use it while another app is working with the card.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    var result by remember { mutableStateOf<String?>(null) }
                    Button(onClick = {
                        val app = context.applicationContext
                        val manager = app.getSystemService(android.hardware.usb.UsbManager::class.java)
                        val reader = UsbReader.find(manager)
                        if (reader == null) result = "No card reader connected"
                        else if (ImportState.progress?.finished == false || DirectTestService.running) result = "Stop the running import or test first"
                        else UsbReader.requestAccess(app, reader) { granted ->
                            if (!granted) result = "Access to the reader was not allowed"
                            else {
                                result = "Resetting…"
                                kotlin.concurrent.thread {
                                    val outcome = UsbPortReset.reset(manager, reader)
                                    ReaderEvents.log(app, "port reset test: $outcome")
                                    result = outcome
                                }
                            }
                        }
                    }) { Text("Reset port") }
                    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    Text("Settings the app cannot read", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    ReaderDiagnostics.manualTips.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp)) }
                    Text("Timeline (newest first)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                    HorizontalDivider()
                }
                items(events.size) { i ->
                    Text(events[i], style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, modifier = Modifier.weight(1f)) { Text("Battery settings") }
                val clipboard = androidx.compose.ui.platform.LocalClipboard.current
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Button(onClick = {
                    val text = checks.orEmpty().joinToString("\n") { (if (it.warn) "WARN " else "OK   ") + it.title + ": " + it.detail } +
                        "\n\n" + events.joinToString("\n")
                    scope.launch {
                        clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("reader diagnostics", text)))
                    }
                }, modifier = Modifier.weight(1f)) { Text("Copy") }
                TextButton(onClick = {
                    val text = checks.orEmpty().joinToString("\n") { (if (it.warn) "WARN " else "OK   ") + it.title + ": " + it.detail } +
                        "\n\n" + events.joinToString("\n")
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, "Share diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, modifier = Modifier.weight(1f)) { Text("Share") }
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
            }
        }
    }
}
