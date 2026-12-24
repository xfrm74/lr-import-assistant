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
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
        Text("⚠ $warns ${if (warns == 1) "thing" else "things"} may disconnect the reader · details", color = LocalWarning.current.strong)
    }
}

@Composable
private fun produceWarnings(context: android.content.Context) = androidx.compose.runtime.produceState(0) {
    value = withContext(Dispatchers.IO) { ReaderDiagnostics.checks(context).count { it.warn && !it.background } }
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
    LaunchedEffect(Session.incomingReport) { Session.incomingReport?.let { report = it; Session.incomingReport = null } }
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
                // Poslední rozbor hlášení chyby (zůstává i po zavření okna).
                val saved = LastBugReport.load(context)
                if (saved != null) item(key = "last-bug-report") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Last bug report", style = MaterialTheme.typography.titleSmall)
                            Text(saved.title, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { report = saved.text }) { Text("Show") }
                        TextButton(onClick = { report = saved.full }) { Text("Full") }
                    }
                }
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
            report?.let { text ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { report = null },
                    title = { Text(if (text.contains("Settings dump (")) "Settings dump" else "Bug report") },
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
            val clipboard = androidx.compose.ui.platform.LocalClipboard.current
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            fun fullText() = checks.orEmpty().joinToString("\n") { (if (it.warn) "WARN " else "OK   ") + it.title + ": " + it.detail } +
                "\n\nDevice\n" + deviceText() + "\n\n" + events.joinToString("\n") +
                (FailureRecord.load(context)?.let { "\n\nLast failure record (kept after Clear)\n" + it } ?: "")
            var gear by remember { mutableStateOf(false) }
            var showTests by remember { mutableStateOf(false) }
            if (showTests) ReaderTestsDialog { showTests = false }
            var pickSlot by remember { mutableStateOf(AlertSound.DISCONNECT) }
            val pickSound = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { r ->
                if (r.resultCode == android.app.Activity.RESULT_OK) {
                    // Žádný adres = ticho; „Default“ vrací výchozí adres zvuku, ten se bere jako výchozí volba.
                    val uri = r.data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri::class.java)
                    val isDefault = uri != null && (uri == android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM) ||
                        uri == android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION) ||
                        uri == android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE))
                    AlertSound.set(context, pickSlot, if (isDefault) null else uri, silent = uri == null)
                    AlertSound.preview(context, pickSlot)
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box {
                    IconButton(onClick = { gear = true }) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                    DropdownMenu(expanded = gear, onDismissRequest = { gear = false }) {
                        // Zelená fajfka = nastaveno; varování = chybí; bez značky = nelze zjistit (čtečka není připojená).
                        val readerOk: Boolean? = if (UsbPing.massStorage(context.getSystemService(android.hardware.usb.UsbManager::class.java)).isEmpty()) null else UsbPing.hasAccess(context)
                        val notifOk = context.getSystemService(android.app.NotificationManager::class.java)
                            .isNotificationListenerAccessGranted(android.content.ComponentName(context, UsbNoticeListener::class.java))
                        val batteryOk = context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
                        DropdownMenuItem(text = { Text("Allow reader access") }, trailingIcon = { StateMark(readerOk) }, onClick = {
                            gear = false
                            UsbPing.requestIfNeeded(context, force = true)
                            Thread { UsbPing.run(context, "manual test") }.start()
                        })
                        val auto = ReaderRecovery.enabled(context)
                        DropdownMenuItem(text = { Text("Reconnect automatically: ${if (auto) "on" else "off"}") }, onClick = {
                            gear = false
                            ReaderRecovery.setEnabled(context, !auto)
                        })
                        DropdownMenuItem(text = { Text("Reconnect reader now (test)") }, onClick = {
                            gear = false
                            Thread {
                                val text = ReaderRecovery.manual(context.applicationContext)
                                context.mainExecutor.execute { android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show() }
                            }.start()
                        })
                        DropdownMenuItem(text = { Text("Notification access") }, trailingIcon = { StateMark(notifOk) }, onClick = {
                            gear = false
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        })
                        for (slot in listOf(AlertSound.DISCONNECT, AlertSound.READ_FAILURE)) {
                            DropdownMenuItem(text = { Text("Sound: ${slot.label} (${AlertSound.title(context, slot)})") }, onClick = {
                                gear = false
                                pickSlot = slot
                                val cur = AlertSound.get(context, slot)
                                pickSound.launch(Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
                                    .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_ALL)
                                    .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                    .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                                    .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, slot.label)
                                    .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, if (cur == android.net.Uri.EMPTY) null else cur))
                            })
                        }
                        for ((label, relevant) in listOf("Settings dump (USB, power)" to true, "Settings dump (all)" to false)) {
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                gear = false
                                // Čtení z databáze nastavení může chvíli trvat, proto mimo hlavní vlákno.
                                Thread { report = SettingsDump.dump(context, relevant) }.start()
                            })
                        }
                        DropdownMenuItem(text = { Text("Reader tests…") }, onClick = { gear = false; showTests = true })
                        if (ReaderEvents.canUndo(context) || ExposureTracker.canUndo(context)) DropdownMenuItem(text = { Text("Undo Clear") }, onClick = {
                            gear = false
                            Thread { ReaderEvents.undoClear(context); ExposureTracker.undoClear(context) }.start()
                        })
                        DropdownMenuItem(text = { Text("App settings (battery)") }, trailingIcon = { StateMark(batteryOk) }, onClick = {
                            gear = false
                            // Seznam „Optimalizace baterie“ appku často neukáže; stránka appky má Baterie i „Allow restricted settings“.
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        })
                    }
                }
                IconButton(onClick = {
                    val text = fullText()
                    scope.launch { clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("reader diagnostics", text))) }
                }) { Icon(CopyIcon, contentDescription = "Copy") }
                IconButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, fullText())
                    context.startActivity(Intent.createChooser(send, "Share diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Icon(Icons.Default.Share, contentDescription = "Share") }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                var confirmClear by remember { mutableStateOf(false) }
                TextButton(onClick = { confirmClear = true }) { Text("Clear") }
                if (confirmClear) ClearDialog(onClose = { confirmClear = false }) { timeline, exposure ->
                    confirmClear = false
                    if (timeline) events = emptyList()
                    Thread {
                        if (timeline) ReaderEvents.clear(context)
                        if (exposure) ExposureTracker.clear(context)
                    }.start()
                }
                TextButton(onClick = onClose) { Text("Close") }
            }
        }
    }
}

/** Výběr pokusu; postup se počítá z deníku měření. */
@Composable
private fun ReaderTestsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var active by remember { mutableStateOf(ReaderTest.active(context)) }
    fun pick(t: ReaderTest?) { active = t; ReaderTest.select(context, t) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Reader tests") },
        text = {
            LazyColumn {
                item {
                    Text(
                        "Pick one test, then unplug the reader and plug it in again. After a failure the app reconnects the reader by itself; replug it only when asked. " +
                            "A test is done after ${ExposureReport.duration(ReaderTest.GOAL_MS)} or ${ReaderTest.GOAL_FAILURES} failures.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(listOf<ReaderTest?>(null) + ReaderTest.entries) { t ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        androidx.compose.material3.RadioButton(selected = active == t, onClick = { pick(t) })
                        Column {
                            Text(if (t == null) "No test" else "${t.id} ${t.title}", style = MaterialTheme.typography.titleSmall)
                            if (t != null) {
                                Text(t.steps, style = MaterialTheme.typography.bodySmall)
                                Text(ExposureTracker.progress(context, t).text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** Jediné místo pro mazání: co se má vyčistit, se vybere; vrátit to jde přes ozubené kolo → „Undo Clear“. */
@Composable
private fun ClearDialog(onClose: () -> Unit, onClear: (timeline: Boolean, exposure: Boolean) -> Unit) {
    var timeline by remember { mutableStateOf(true) }
    var exposure by remember { mutableStateOf(false) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Clear") },
        text = {
            Column {
                for ((label, on, set) in listOf(
                    Triple("Timeline", timeline) { v: Boolean -> timeline = v },
                    Triple("Exposure statistics", exposure) { v: Boolean -> exposure = v },
                )) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = on, onCheckedChange = set)
                    Text(label)
                }
                Text(
                    "You can bring it back with the gear menu → Undo Clear. The last failure record and the last bug report are kept.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = timeline || exposure, onClick = { onClear(timeline, exposure) }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** Ikona „kopírovat“ (v základní sadě ikon není; cesta z Material Icons). */
private val CopyIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        "Copy", 24.dp, 24.dp, 24f, 24f,
    ).addPath(
        pathData = androidx.compose.ui.graphics.vector.addPathNodes(
            "M16,1L4,1c-1.1,0 -2,0.9 -2,2v14h2L4,3h12L16,1zM19,5L8,5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2L21,7c0,-1.1 -0.9,-2 -2,-2zM19,21L8,21L8,7h11v14z",
        ),
        fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
    ).build()
}

/** Značka stavu v menu: zelená fajfka = nastaveno, varování = chybí, nic = nelze zjistit. */
@Composable
private fun StateMark(ok: Boolean?) {
    when (ok) {
        true -> Icon(Icons.Default.Check, contentDescription = "Set", tint = LocalSuccess.current.strong)
        false -> Icon(Icons.Default.Warning, contentDescription = "Not set", tint = MaterialTheme.colorScheme.error)
        null -> {}
    }
}
