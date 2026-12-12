package cz.soukr.lria

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Co se má uložit z telefonu: soubory, jejich metadata, rozsah a zda je poslat na Raspberry Pi. */
internal class PhonePlan(
    val files: List<SourceFile>,
    val metas: Map<SourceFile, Metadata>,
    val from: LocalDateTime?,
    val to: LocalDateTime?,
    val markForPi: Boolean,
)

internal object PhonePrefs {
    private const val PREFS = "settings"
    private const val LAST_TO = "phone_last_to"

    /** Konec rozsahu posledního importu z telefonu (místní čas), `null` = ještě nebyl. */
    fun lastEnd(context: Context): LocalDateTime? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(LAST_TO, 0L).takeIf { it > 0 }
            ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }

    fun saveEnd(context: Context, end: LocalDateTime) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(LAST_TO, end.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()).apply()
    }
}

private val SHOWN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** Datum a pak čas ze systémových dialogů; vybraná minuta se bere celá (vteřiny doplní volající). */
private fun pickDateTime(context: Context, initial: LocalDateTime, onPicked: (LocalDateTime) -> Unit) {
    DatePickerDialog(
        context,
        { _, y, m, d ->
            TimePickerDialog(
                context, { _, h, min -> onPicked(LocalDateTime.of(y, m + 1, d, h, min)) },
                initial.hour, initial.minute, true,
            ).show()
        },
        initial.year, initial.monthValue - 1, initial.dayOfMonth,
    ).show()
}

/** Výběr fotek a videí z `DCIM` telefonu podle času pořízení; uložení do nové dávky v `lria-inbox`. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PhoneImportSheet(slugStore: SlugStore, onStart: (PhonePlan, slug: String?) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val model = android.os.Build.MODEL
    var metas by remember { mutableStateOf<Map<SourceFile, Metadata>?>(null) }
    var progress by remember { mutableStateOf(0 to 0) }
    val lastEnd = remember { PhonePrefs.lastEnd(context) }
    var from by remember { mutableStateOf<LocalDateTime?>(lastEnd ?: LocalDate.now().atStartOfDay()) }
    var to by remember { mutableStateOf<LocalDateTime?>(null) }
    var markForPi by remember { mutableStateOf(true) }
    var slugText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        metas = withContext(Dispatchers.IO) {
            val dcim = File(Environment.getExternalStorageDirectory(), "DCIM")
            val files = PhoneSource.scan(dcim)
            val cache = MetadataCache(File(context.filesDir, "meta-cache"))
            val r = CachedMetadata.readAll(PhoneSource.UUID, files, cache, onProgress = { d, t ->
                if (d % 20 == 0 || d == t) progress = d to t
            })
            PhoneSource.withModel(r.metas, model)
        }
    }

    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    LaunchedEffect(Unit) { sheetState.expand() }
    val running = ImportState.progress?.let { !it.finished } == true

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Import from phone", style = MaterialTheme.typography.titleLarge)
            Text(
                "Copies photos and videos from DCIM taken in the chosen time range into a new batch in " +
                    "Pictures/lria-inbox. The originals stay where they are.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val all = metas
            if (all == null) {
                val (d, t) = progress
                Text(if (t > 0) "Reading ${Fmt.num(d)} / ${Fmt.num(t)}…" else "Looking for files in DCIM…")
            } else {
                val matching = PhoneSource.inRange(all, from, to)
                val bytes = matching.sumOf { it.size }

                Text("Time range", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lastEnd != null) FilterChip(
                        selected = from == lastEnd && to == null,
                        onClick = { from = lastEnd; to = null },
                        label = { Text("Since last import") },
                    )
                    listOf("Today" to 1, "3 days" to 3, "7 days" to 7).forEach { (label, days) ->
                        val start = LocalDate.now().minusDays((days - 1).toLong()).atStartOfDay()
                        FilterChip(selected = from == start && to == null, onClick = { from = start; to = null }, label = { Text(label) })
                    }
                    FilterChip(selected = from == null && to == null, onClick = { from = null; to = null }, label = { Text("All") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { pickDateTime(context, from ?: LocalDateTime.now().minusDays(1)) { from = it } },
                        modifier = Modifier.weight(1f),
                    ) { Text("From " + (from?.format(SHOWN) ?: "the beginning")) }
                    OutlinedButton(
                        onClick = { pickDateTime(context, to ?: LocalDateTime.now()) { to = it.withSecond(59) } },
                        modifier = Modifier.weight(1f),
                    ) { Text("To " + (to?.format(SHOWN) ?: "now")) }
                }
                Text(
                    "${Fmt.num(matching.size)} of ${Fmt.num(all.size)} files · ${Bytes.format(bytes)}",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (all.isEmpty()) Text(
                    "No photos or videos found in DCIM.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )

                val known = slugStore.slugFor(model)
                if (known != null) {
                    Text(
                        "$model → $known", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                    Switch(checked = markForPi, onCheckedChange = { markForPi = it })
                }
                if (running) Text(
                    "Another import is running. Wait for it to finish.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Close") }
                val all = metas
                val matching = all?.let { PhoneSource.inRange(it, from, to) }.orEmpty()
                val slugOk = slugStore.slugFor(model) != null || Slug.normalize(slugText, Slug.MAX_LENGTH) != null
                Button(
                    enabled = all != null && matching.isNotEmpty() && slugOk && !running,
                    onClick = {
                        val plan = PhonePlan(matching, all!!, from, to, markForPi)
                        onStart(plan, slugText.takeIf { slugStore.slugFor(model) == null })
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Save") }
            }
        }
    }
}
