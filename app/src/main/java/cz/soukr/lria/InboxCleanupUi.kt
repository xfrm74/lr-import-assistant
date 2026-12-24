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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Smazání vybraných dávek z `lria-inbox`. Nevratné, proto výběr, potvrzení s počtem souborů a velikostí
 * a výslovné upozornění. Karta ani log se nemění (smazané soubory se znovu kopírovat nebudou).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxCleanupSheet(inbox: File, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var batches by remember { mutableStateOf<List<RemoteBackup.Batch>?>(null) }
    var queuedForPi by remember { mutableStateOf<Set<String>>(emptySet()) }
    val checked = remember { mutableSetOf<String>().toMutableStateList() }
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    suspend fun load() {
        val (list, pi) = withContext(Dispatchers.IO) { RemoteBackup.listBatches(inbox) to RemoteBackup.load(inbox) }
        batches = list
        queuedForPi = pi
        checked.removeAll { c -> list.none { it.name == c } }
    }
    LaunchedEffect(inbox) { load() }

    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }

    val list = batches
    val picked = list.orEmpty().filter { it.name in checked }
    val pickedFiles = picked.sumOf { it.files }
    val pickedBytes = picked.sumOf { it.bytes }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 720.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Delete from inbox", style = MaterialTheme.typography.titleLarge)
            Text(
                "Tick the batches to delete from this phone. This cannot be undone. " +
                    "The card and the log are not touched, so deleted files will not be copied again.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                list == null -> Text("Reading lria-inbox…", style = MaterialTheme.typography.bodyMedium)
                list.isEmpty() -> Text("No batches in lria-inbox.", style = MaterialTheme.typography.bodyMedium)
                else -> LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { it.name }) { b ->
                        val on = b.name in checked
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (on) checked.remove(b.name) else checked.add(b.name)
                                message = null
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
                                if (b.name in queuedForPi) Text(
                                    "Marked for Raspberry Pi backup",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
                Button(
                    enabled = picked.isNotEmpty(),
                    onClick = { confirm = true },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    modifier = Modifier.weight(1f),
                ) { Text(if (picked.isEmpty()) "Delete" else "Delete ${picked.size}") }
            }
        }
    }

    if (confirm) {
        val unsent = picked.count { it.name !in queuedForPi }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${picked.size} ${if (picked.size == 1) "batch" else "batches"}?") },
            text = {
                Text(
                    "${Fmt.num(pickedFiles)} files · ${Bytes.format(pickedBytes)} will be permanently deleted from the phone. " +
                        "Make sure they are backed up (Lightroom, Raspberry Pi). Marked for the Pi does not mean already sent: check Syncthing.\n\n" +
                        (if (unsent > 0) "$unsent of them are not marked for the Raspberry Pi backup.\n\n" else "") +
                        "This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val names = picked.map { it.name }
                    val info = picked.associateBy { it.name }
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            val res = RemoteBackup.deleteBatches(inbox, names)
                            logDeletion(SqliteImportLog.get(context), info, res)
                            // Smazané dávky se vyřadí i z výběru pro zálohu na Pi (jinak by v .stignore zůstaly navždy).
                            val sel = RemoteBackup.load(inbox)
                            if (sel.any { it in res.deleted }) RemoteBackup.save(inbox, sel - res.deleted.toSet())
                            res
                        }
                        failed = r.failed.isNotEmpty()
                        message = buildString {
                            append("Deleted ${r.deleted.size} ${if (r.deleted.size == 1) "batch" else "batches"}.")
                            if (r.failed.isNotEmpty()) append(" Failed: ${r.failed.entries.joinToString { "${it.key} (${it.value})" }}")
                        }
                        checked.clear()
                        load()
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

/** Zapíše do logu aktivity, co se smazalo (a co ne); log importu a dedup se tím nemění. */
private fun logDeletion(log: SqliteImportLog, info: Map<String, RemoteBackup.Batch>, res: RemoteBackup.DeleteResult) {
    val now = System.currentTimeMillis()
    fun entry(name: String, status: ImportStatus, message: String, bytes: Long) =
        ImportEntry("inbox", "lria-inbox/$name", null, name, bytes, 0, null, null, status, message, now)
    for (name in res.deleted) {
        val b = info[name]
        log.record(entry(name, ImportStatus.DELETED, "${Fmt.num(b?.files ?: 0)} files · ${Bytes.format(b?.bytes ?: 0)}", b?.bytes ?: 0))
    }
    for ((name, reason) in res.failed) log.record(entry(name, ImportStatus.ERROR, "Delete failed: $reason", 0))
}
