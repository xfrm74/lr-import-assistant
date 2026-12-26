package cz.soukr.lria

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Ruční kontrola poškození nad jednou dávkou z `lria-inbox` a zkouška, jak dobře na zdejších souborech funguje. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DamageCheckSheet(inbox: File, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var batches by remember { mutableStateOf<List<RemoteBackup.Batch>?>(null) }
    var picked by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<String?>(null) }
    val running = job != null

    LaunchedEffect(inbox) { batches = withContext(Dispatchers.IO) { RemoteBackup.listBatches(inbox) } }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    fun run() {
        val dir = File(inbox, picked ?: return)
        report = null
        done = 0
        total = 0
        job = scope.launch {
            val text = withContext(Dispatchers.Default) {
                val files = DamageReport.sample(DamageReport.arwCandidates(dir))
                total = files.size
                if (files.isEmpty()) "No Sony ARW files in this batch. Other formats cannot be checked yet."
                else DamageReport.test(files, { done = it }, { ensureActive() })
            }
            report = "${dir.name}\n$text"
            ReaderEvents.log(context.applicationContext, "damage check test: ${report!!.lineSequence().take(8).joinToString(" | ")}")
            job = null
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).padding(horizontal = 16.dp).windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Damage check accuracy test", style = MaterialTheme.typography.titleLarge)
            Text(
                "Verify backup looks for damaged data in the files of a batch. For uncompressed Sony ARW this test damages copies in " +
                    "memory to show how reliable that check is on your photos. Files are only read.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                val text = report
                when {
                    running -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Testing the check on copies damaged in memory", style = MaterialTheme.typography.titleMedium)
                        ThickProgress(if (total > 0) done.toFloat() / total else null, "Test progress")
                        Text(
                            (if (total == 0) "Finding ARW files…" else "File ${done + 1} of $total.") + " Closing this sheet stops the test.",
                             style = MaterialTheme.typography.bodyMedium)
                    }
                    text != null -> SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                    batches == null -> Text("Reading lria-inbox…")
                    batches!!.isEmpty() -> Text("No batches in lria-inbox.")
                    else -> batches!!.forEach { b ->
                        Row(
                            Modifier.fillMaxWidth().clickable { picked = b.name }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = picked == b.name, onClick = null)
                            Text(
                                "${RemoteBackup.prettyName(b.name)} · ${Fmt.num(b.files)} files",
                                Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
                val text = report
                when {
                    running -> Button(onClick = { job?.cancel(); job = null }, modifier = Modifier.weight(1f)) { Text("Stop") }
                    text != null -> {
                        TextButton(onClick = {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText("damage check", text))
                        }, modifier = Modifier.weight(1f)) { Text("Copy") }
                        Button(onClick = { report = null }, modifier = Modifier.weight(1f)) { Text("Back") }
                    }
                    else -> Button(enabled = picked != null, onClick = { run() }, modifier = Modifier.weight(1f)) { Text("Test") }
                }
            }
        }
    }
}

/** Podezřelý soubor s obrázky: celý snímek s rámečkem a pod ním zvětšené okolí prvního nálezu. */
@Composable
fun SuspectItem(s: DamageReport.Suspect, onOpen: (Zoom) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Text(s.title, style = MaterialTheme.typography.titleSmall)
        if (s.unreadable) Banner("Cannot be opened. Keep the card until you have a good copy.", Tone.Error)
        s.overview?.let { Picture(it, s.orientation, "Whole photo, the suspicious place in a red box · tap to enlarge") { onOpen(Zoom.FIT) } }
        s.detail?.let { Picture(it, s.orientation, "Close-up of the suspicious place · tap for 100 %") { onOpen(Zoom.FULL) } }
        // JPG bez obrázku v seznamu jde otevřít v prohlížeči.
        if (s.overview == null && !s.unreadable && s.file.extension.lowercase() in setOf("jpg", "jpeg")) {
            TextButton(onClick = { onOpen(Zoom.FIT) }) { Text("Open photo") }
        }
        if (s.unreadable) Text("Technical details", style = MaterialTheme.typography.labelSmall)
        SelectionContainer {
            Text(s.lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun Picture(p: DamagePicture, orientation: Int, label: String, onClick: () -> Unit) {
    val image = remember(p) { Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888).turn(orientation).asImageBitmap() }
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Image(image, contentDescription = label, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), contentScale = ContentScale.FillWidth)
}
