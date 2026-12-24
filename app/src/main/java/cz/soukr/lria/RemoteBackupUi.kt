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
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val SYNCTHING_PACKAGE = "com.github.catfriend1.syncthingandroid"

/** Výběr dávek, které se mají zálohovat na Raspberry Pi (zapíše se do `.stignore`, přenos dělá Syncthing). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteBackupSheet(inbox: File, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var batches by remember { mutableStateOf<List<RemoteBackup.Batch>?>(null) }
    val checked = remember { mutableSetOf<String>().toMutableStateList() }
    var saved by remember { mutableStateOf<RemoteBackup.SaveResult?>(null) }
    var dirty by remember { mutableStateOf(false) }
    /** Výběr, jak byl v souboru při otevření; `null` = nešel přečíst. Ukládají se jen rozdíly proti němu. */
    var initial by remember { mutableStateOf<Set<String>?>(emptySet()) }

    LaunchedEffect(inbox) {
        val (list, sel) = withContext(Dispatchers.IO) { RemoteBackup.listBatches(inbox) to RemoteBackup.load(inbox) }
        batches = list
        initial = sel
        checked.clear()
        checked.addAll(sel.orEmpty().filter { s -> list.any { it.name == s } })
    }

    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Back up to Raspberry Pi", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val launch = context.packageManager.getLaunchIntentForPackage(SYNCTHING_PACKAGE)
                    if (launch != null) context.startActivity(launch)
                    else android.widget.Toast.makeText(context, "Syncthing-Fork is not installed", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("Open Syncthing") }
            }
            Text(
                "Tick the batches to send. Syncthing does the transfer; nothing is sent unless it is ticked here or marked when saving. " +
                    "Local files are never deleted.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val list = batches
            when {
                list == null -> Text("Reading lria-inbox…", style = MaterialTheme.typography.bodyMedium)
                list.isEmpty() -> Text("No batches in lria-inbox yet.", style = MaterialTheme.typography.bodyMedium)
                else -> LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { it.name }) { b ->
                        val on = b.name in checked
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (on) checked.remove(b.name) else checked.add(b.name)
                                dirty = true; saved = null
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(RemoteBackup.prettyName(b.name), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${b.name} · ${Fmt.num(b.files)} files · ${Bytes.format(b.bytes)}",
                                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            if (initial == null) Banner("The current selection could not be read, so it cannot be changed. Close this window and try again.", Tone.Error)
            when (val r = saved) {
                is RemoteBackup.SaveResult.Saved -> Text(
                    "Saved: ${r.count} batch(es) will be sent by Syncthing." +
                        if (r.keptForeign) " Your earlier .stignore rules were kept in ${RemoteBackup.BACKUP_NAME}." else "",
                    style = MaterialTheme.typography.bodyMedium, color = LocalSuccess.current.strong,
                )
                is RemoteBackup.SaveResult.Failed -> Text(r.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                null -> {}
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
                Button(
                    enabled = batches != null && dirty && initial != null,
                    onClick = {
                        val sel = checked.toSet()
                        val before = initial ?: return@Button
                        scope.launch {
                            saved = withContext(Dispatchers.IO) { RemoteBackup.update(inbox, add = sel - before, remove = before - sel) }
                            if (saved is RemoteBackup.SaveResult.Saved) { dirty = false; initial = sel }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Save selection") }
            }
        }
    }
}
