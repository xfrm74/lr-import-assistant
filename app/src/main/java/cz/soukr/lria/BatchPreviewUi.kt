package cz.soukr.lria

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Náhled celé zálohované složky (dávky) po dnech, bez omezení počtu náhledů na den: soubory leží
 * v telefonu, takže se čtou rychle. Jen prohlížení, nic se nemění.
 */
@Composable
internal fun BatchPreviewDialog(inbox: File, batch: String, originals: () -> Map<String, String>, onClose: () -> Unit) {
    var days by remember(batch) { mutableStateOf<List<Day>?>(null) }
    var names by remember(batch) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(batch) { names = withContext(Dispatchers.IO) { originals() } }
    LaunchedEffect(batch) { days = withContext(Dispatchers.IO) { BatchContents.days(File(inbox, batch)) } }
    DisposableEffect(batch) { onDispose { ThumbLoader.clear() } }
    var open by remember(batch) { mutableStateOf<Int?>(null) }
    fun title(file: String) = names[file]?.let { "$it · $file" } ?: file
    val photos = remember(days, names) {
        days.orEmpty().flatMap { it.groups }.filter { !it.isVideo }.map { it.lead.name }
    }
    open?.let { at ->
        ImageViewer(photos.map { ViewerItem(File(File(inbox, batch), it), title(it)) }, at) { open = null }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    Column(Modifier.weight(1f)) {
                        Text(RemoteBackup.prettyName(batch), style = MaterialTheme.typography.titleLarge)
                        val list = days
                        Text(
                            if (list == null) "Reading the folder…"
                            else "${Fmt.num(list.sumOf { it.fileCount })} files · ${Bytes.format(list.sumOf { it.bytes })} · $batch",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ThumbOptions()
                }
                Text(
                    "Camera previews, they do not show file damage. Tap a photo to see it drawn from the file.",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val list = days
                when {
                    list == null -> Unit
                    list.isEmpty() -> Text("No photos or videos in this folder.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    else -> ThumbGrid(Modifier.weight(1f).fillMaxWidth()) { daySections(list, limit = null, onOpen = { g -> photos.indexOf(g.lead.name).takeIf { it >= 0 }?.let { open = it } }, label = { group ->
                        // Původní název z karty (pořadové číslo foťáku), jinak název v telefonu.
                        (names[group.lead.name] ?: group.lead.name).substringBeforeLast('.')
                    }) }
                }
            }
        }
    }
}
