package cz.soukr.lria

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter

/** Co se má uložit z telefonu: soubory, jejich metadata a zda je poslat na Raspberry Pi. */
internal class PhonePlan(
    val files: List<SourceFile>,
    val metas: Map<SourceFile, Metadata>,
    val markForPi: Boolean,
)

private val SHOWN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** Souhrn výběru z Galerie před uložením do nové dávky v `lria-inbox`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneImportSheet(
    selection: PhoneSelection,
    slugStore: SlugStore,
    onStart: (PhonePlan, slug: String?) -> Unit,
    onClose: () -> Unit,
) {
    val model = android.os.Build.MODEL
    var withCompanions by remember { mutableStateOf(true) }
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    var markForPi by remember { mutableStateOf(prefs.getBoolean("phone_to_pi", true)) }
    var slugText by remember { mutableStateOf("") }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }
    val running = ImportState.progress?.let { !it.finished } == true

    val files = selection.picked + if (withCompanions) selection.companions else emptyList()
    val bytes = files.sumOf { it.size }
    val times = files.mapNotNull { selection.metas[it]?.capturedAt }
    val known = slugStore.slugFor(model)
    val slugOk = known != null || Slug.normalize(slugText, Slug.MAX_LENGTH) != null

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Import from phone", style = MaterialTheme.typography.titleLarge)
            Text(
                "${Fmt.num(files.size)} files · ${Bytes.format(bytes)}",
                style = MaterialTheme.typography.titleMedium,
            )
            if (times.isNotEmpty()) Text(
                "${times.min().format(SHOWN)} – ${times.max().format(SHOWN)}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Copied into a new batch in Pictures/lria-inbox. The originals stay where they are.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selection.skipped > 0) Text(
                "${Fmt.num(selection.skipped)} selected items were skipped (not a photo or video the app can read).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )

            if (selection.companions.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Include matching RAW/JPEG files", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${Fmt.num(selection.companions.size)} files with the same name next to your selection (e.g. the DNG of an Expert RAW photo).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = withCompanions, onCheckedChange = { withCompanions = it })
            }

            if (known != null) {
                Text("$model → $known", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                OutlinedTextField(
                    value = slugText, onValueChange = { slugText = it }, singleLine = true,
                    label = { Text("Name tag (slug) for $model") },
                    supportingText = { Text("Used in file names, e.g. 20261210_101500_0001_s26u.jpg") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Back up to Raspberry Pi", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Marks the new batch for Syncthing.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = markForPi, onCheckedChange = { markForPi = it; prefs.edit().putBoolean("phone_to_pi", it).apply() })
            }
            if (running) Text(
                "Another import is running. Wait for it to finish.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(
                    enabled = files.isNotEmpty() && slugOk && !running,
                    onClick = {
                        onStart(PhonePlan(files, selection.metas, markForPi), slugText.takeIf { known == null })
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Save") }
            }
        }
    }
}
