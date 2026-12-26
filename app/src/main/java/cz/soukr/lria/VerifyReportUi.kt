package cz.soukr.lria

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Co z karty zbývá mimo dávky; `null` v reportu = karta se neporovnávala. */
data class CardRest(val notCopied: Int, val unsupported: Int)

/** Nálezy porovnání po skupinách, pro obrazovku i pro „Copy report“. */
private fun sections(r: BatchVerifier.Report) = listOf(
    "Could not be read from the card (reader dropped out)" to r.readErrors,
    "Card returned wrong data, a re-read matched the backup" to r.badReads,
    "Checksum mismatch (backup differs from the card)" to r.mismatch,
    "On the card but not in the backup (same time range)" to r.missingInBackup,
    "Backup file differs from the log (lria-inbox)" to r.inboxMismatch,
    "Missing in lria-inbox on the phone" to r.missingInInbox,
    "In the backup but no longer on the card (informational)" to r.missingOnCard,
)

fun fullReport(
    batch: String, method: String, summary: VerifySummary, rest: CardRest?, r: BatchVerifier.Report, damage: DamageReport.CheckResult?,
): String = buildString {
    appendLine("$batch · $method")
    appendLine(summary.headline)
    appendLine(summary.next)
    appendLine("This batch: ${r.ok} of ${r.checked} files match.")
    appendLine(
        if (rest == null) "Rest of the card: not checked."
        else "Rest of the card: ${rest.notCopied} never copied, ${rest.unsupported} of unsupported types.",
    )
    for ((title, lines) in sections(r)) if (lines.isNotEmpty()) {
        appendLine(); appendLine("$title: ${lines.size}"); lines.forEach { appendLine("  $it") }
    }
    damage?.let { appendLine(); append(it.text) }
}

/** Pořadí: verdikt a co dělat → tahle dávka → zbytek karty → nálezy → sbalené podrobnosti. */
@Composable
fun ReportView(
    r: BatchVerifier.Report, summary: VerifySummary, rest: CardRest?, damage: DamageReport.CheckResult?, contentNote: String?,
    fromCard: Boolean, header: String, onOpen: (Int, Zoom) -> Unit, modifier: Modifier,
) {
    var details by remember(r) { mutableStateOf(false) }
    var expanded by remember(r) { mutableStateOf(emptySet<String>()) }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(header, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { Verdict(summary) }
        item {
            Column {
                SectionTitle("What to do now")
                Text(summary.next, style = MaterialTheme.typography.bodyLarge)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("This batch")
                val all = r.ok == r.checked && r.checked > 0
                Proof(
                    if (all) Tone.Success else Tone.Warning,
                    if (fromCard) "Matches the card" else "Phone copies match the log",
                    "${Fmt.num(r.ok)} of ${Fmt.num(r.checked)}",
                )
                val d = damage
                when {
                    d == null -> Proof(Tone.Warning, "Damage check", "not done", contentNote)
                    d.clean + d.structure + d.suspects.size + d.skipped == 0 -> Proof(Tone.Neutral, "Damage check", "no files")
                    else -> Proof(
                        if (d.suspects.isNotEmpty() || d.skipped > 0) Tone.Warning else if (d.clean > 0) Tone.Success else Tone.Neutral,
                        "Damage check",
                        if (d.suspects.isNotEmpty()) "${Fmt.num(d.suspects.size)} found"
                        else if (d.skipped > 0) "${Fmt.num(d.skipped)} not checked" else "none found",
                        listOfNotNull(
                            if (d.clean > 0) "Image data checked: ${Fmt.num(d.clean)}." else null,
                            if (d.structure > 0) "File structure only: ${Fmt.num(d.structure)}." else null,
                            "Damage in smooth areas cannot be seen.",
                        ).joinToString(" "),
                    )
                }
                if (r.noChecksum > 0) Proof(Tone.Warning, "Compared by size only", Fmt.num(r.noChecksum))
                if (r.notChecked > 0) Proof(Tone.Warning, "Not checked, card stopped", Fmt.num(r.notChecked), "Replug the reader and repeat.")
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("Rest of the card")
                when {
                    rest == null -> Proof(Tone.Neutral, "Card not checked", "")
                    rest.notCopied == 0 && rest.unsupported == 0 -> Proof(Tone.Neutral, "Every file has been copied", "", "According to the log.")
                    else -> {
                        if (rest.notCopied > 0) Proof(Tone.Warning, "Never copied", Fmt.num(rest.notCopied))
                        if (rest.unsupported > 0) Proof(Tone.Warning, "Unsupported types", Fmt.num(rest.unsupported))
                    }
                }
            }
        }
        for ((title, lines) in sections(r)) {
            if (lines.isEmpty()) continue
            item { SectionTitle("$title: ${Fmt.num(lines.size)}") }
            val open = title in expanded
            items(if (open) lines.take(200) else lines.take(3)) {
                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            if (!open && lines.size > 3) item { TextButton(onClick = { expanded = expanded + title }) { Text("Show all ${Fmt.num(lines.size)}") } }
            if (open && lines.size > 200) item { Text("… and ${lines.size - 200} more, see Copy report", style = MaterialTheme.typography.bodySmall) }
        }
        damage?.suspects?.takeIf { it.isNotEmpty() }?.let { suspects ->
            // Nejdřív soubory, které nejdou otevřít vůbec.
            val ordered = suspects.indices.sortedByDescending { suspects[it].unreadable }
            item { SectionTitle("Broken or damaged-looking: ${Fmt.num(suspects.size)}") }
            items(ordered) { i -> SuspectItem(suspects[i]) { zoom -> onOpen(i, zoom) } }
        }
        item {
            Column {
                HorizontalDivider()
                Text(
                    if (details) "Details ▾" else "Details ▸", style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().clickable { details = !details }.padding(vertical = 14.dp),
                )
                if (details) Details(r.stats)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun Verdict(s: VerifySummary) {
    val (container, onContainer) = toneColors(s.tone)
    Surface(color = container, contentColor = onContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(toneIcon(s.tone), contentDescription = null, modifier = Modifier.size(32.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(s.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(s.line, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun toneIcon(tone: Tone) = when (tone) {
    Tone.Success -> Icons.Default.Check
    Tone.Warning, Tone.Error -> Icons.Default.Warning
    else -> Icons.Default.Info
}

/** Jeden důkaz: ikona, co se ověřilo, výsledek vpravo a volitelně drobná poznámka pod tím. */
@Composable
private fun Proof(tone: Tone, label: String, value: String, note: String? = null) {
    val color = when (tone) {
        Tone.Success -> LocalSuccess.current.strong
        Tone.Warning -> LocalWarning.current.strong
        Tone.Error -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(toneIcon(tone), contentDescription = null, tint = color, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            }
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun Details(st: BatchVerifier.Stats) {
    fun group(m: Map<String, Pair<Int, Long>>) = m.entries.joinToString("\n") { "${it.key} · ${Fmt.num(it.value.first)} · ${Bytes.format(it.value.second)}" }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (st.cardBytes > 0) {
            Fact("Read from card", "${Bytes.format(st.cardBytes)} in ${Fmt.duration(st.cardMillis / 1000)}")
            Fact("Speed", "${"%.1f".format(Locale.ROOT, st.avgMBps)} MB/s")
        }
        Fact("Total time", Fmt.duration(st.totalMillis / 1000))
        st.slowestFile?.let { Fact("Slowest file", "${it.substringAfterLast('/')}\n${"%.1f".format(Locale.ROOT, st.slowestMBps)} MB/s") }
        if (st.retries > 0) Fact("Read retries", Fmt.num(st.retries))
        if (st.byModel.isNotEmpty()) Fact("Camera", group(st.byModel))
        if (st.byExtension.isNotEmpty()) Fact("Type", group(st.byExtension))
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1.4f))
    }
}
