package cz.soukr.lria

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private val sections: List<Pair<String, List<String>>> = listOf(
    "Before copying" to listOf(
        "The files on the card are listed and their metadata (EXIF, video) is read to build the new names.",
        "Each file gets a fingerprint from its head and tail. Together with the new name and the size it tells whether " +
            "the file was already copied; those are skipped. Reading is retried 3 times on error.",
    ),
    "Each file" to listOf(
        "1. Copy: the file is read from the card in 1 MB pieces and written to a .part file in lria-inbox/<batch>. " +
            "A CRC32C is computed on the way, the system cache is dropped first so the read really goes to the card, " +
            "and the data is flushed to storage at the end.",
        "2. The size must match the card.",
        "3. Second read: the file is read from the card again (cache dropped again) and compared piece by piece with the copy. " +
            "Where anything differs, that piece is read further until 5 reads agree (at most 12), the whole file is then " +
            "checked 3 more times, and a MISMATCH note goes to the reader timeline. If the data never settles, the file fails.",
        "4. A file whose first 4 KB are all zeros is treated as a read error.",
        "5. The finished .part file on the phone is read back and its CRC must equal the CRC of the verified card data " +
            "(catches a bad write to the phone).",
        "6. The .part file is renamed to its final name, never overwriting. Only then it is logged as copied " +
            "(CRC, fingerprint, batch).",
    ),
    "When the card fails" to listOf(
        "The unfinished .part file is deleted and the file is tried again after 2 s and 5 s, then the app tries to " +
            "reconnect the reader by software: it takes the reader from Android and gives it back, like a replug. " +
            "Nothing is written to the card. Do not lock the phone or leave the app while the card is read: the screen " +
            "stays on and turns black after 1 minute. The reconnect needs access to the reader (green lock) and an unlocked phone. " +
            "If that does not help, the app asks you to replug the reader. If the card does not come back, that file is logged as an error and the rest continues. " +
            "Files already copied stay.",
    ),
    "At the end" to listOf(
        "A summary goes to the Reader diagnostics timeline: files, MB, copy and check speed, bad reads, failures. " +
            "Nothing is ever written to the card.",
    ),
    "After copying" to listOf(
        "The copied files are checked for damage on the phone: uncompressed Sony ARW by its picture data, JPG by decoding " +
            "it, other RAW files and videos by their structure only. The result is saved with the batch in Verify backup.",
    ),
    "What it does not catch" to listOf(
        "A reader that returns the same wrong data on all reads, data already damaged on the card, and damage the " +
            "check cannot see (smooth areas of a picture, other RAW formats).",
    ),
    "Logs" to listOf(
        "Menu → Logs lists imported files, errors and deleted batches, with filters. Clear all hides the list but the app still " +
            "remembers which files it copied, so nothing is imported twice. Clear errors hides errors the same way.",
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HowItWorksSheet(onClose: () -> Unit) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxHeight(0.92f).heightIn(max = 760.dp).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("How copying works", style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sections.forEach { (title, paras) ->
                    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    paras.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text("Close") }
        }
    }
}
