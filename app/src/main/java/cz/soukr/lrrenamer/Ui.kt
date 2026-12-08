package cz.soukr.lrrenamer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Barevný tón karet: neutrální, úspěch („můžete odpojit"), upozornění, chyba. */
enum class Tone { Neutral, Success, Warning, Info, Error }

@Composable
private fun toneColors(tone: Tone): Pair<Color, Color> {
    val c = MaterialTheme.colorScheme
    return when (tone) {
        Tone.Neutral -> c.secondaryContainer to c.onSecondaryContainer
        Tone.Success -> LocalSuccess.current.let { it.container to it.onContainer }
        Tone.Warning -> LocalAmber.current.let { it.container to it.onContainer }
        Tone.Info -> c.tertiaryContainer to c.onTertiaryContainer
        Tone.Error -> c.errorContainer to c.onErrorContainer
    }
}

/** Velká karta s ikonou, nadpisem a větou o aktuálním stavu; čtečky obrazovky oznámí její změnu. */
@Composable
fun Hero(
    icon: ImageVector,
    title: String,
    body: String? = null,
    tone: Tone = Tone.Neutral,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val (container, onContainer) = toneColors(tone)
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(onContainer.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = null, modifier = Modifier.size(30.dp)) }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

/** Řádek s upozorněním (ikona + text, volitelně akce vpravo) v barevném pozadí. */
@Composable
fun Banner(text: String, tone: Tone = Tone.Warning, action: (@Composable () -> Unit)? = null) {
    val (container, onContainer) = toneColors(tone)
    Surface(color = container, contentColor = onContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (tone == Tone.Neutral || tone == Tone.Info) Icons.Default.Info else Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = action == null))
            action?.invoke()
        }
    }
}

/** Kompaktní hlavní karta (ikona vlevo, nadpis a obsah vedle) pro obrazovky, kde je potřeba místo pro další obsah. */
@Composable
fun CompactHero(
    icon: ImageVector,
    title: String,
    tone: Tone = Tone.Neutral,
    above: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val (container, onContainer) = toneColors(tone)
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(onContainer.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                above()
                Text(title, style = MaterialTheme.typography.titleLarge)
                content()
            }
        }
    }
}

/**
 * Symbol zámku, vždy jeden ze dvou: zamčený (karta chráněná proti zápisu), nebo odemčený. Kreslí se ručně,
 * protože odemčený zámek v základní sadě ikon není.
 */
@Composable
fun LockGlyph(locked: Boolean, modifier: Modifier = Modifier.size(22.dp), tint: Color = LocalContentColor.current) {
    val description = if (locked) "Card is write-protected (locked)" else "Card is not write-protected (unlocked)"
    Canvas(modifier.semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.12f, cap = StrokeCap.Round)
        // tělo zámku
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.46f), Size(w * 0.68f, h * 0.46f), CornerRadius(w * 0.09f))
        // krček: u zamčeného zapadá do těla na obou stranách, u odemčeného je pravá strana vytažená nahoru
        val shackle = Path().apply {
            moveTo(w * 0.32f, h * 0.46f)
            lineTo(w * 0.32f, h * 0.32f)
            arcTo(Rect(w * 0.32f, h * 0.08f, w * 0.68f, h * 0.56f), 180f, 180f, false)
            lineTo(w * 0.68f, if (locked) h * 0.46f else h * 0.24f)
        }
        drawPath(shackle, tint, style = stroke)
    }
}

/**
 * Název karty (přezdívka nebo jmenovka · UUID) s tužkou pro přejmenování u všech karet a symbolem zámku
 * (zamčená / odemčená) stranou na pravém okraji.
 */
@Composable
fun CardLabelRow(label: String, readOnly: Boolean, onEdit: (() -> Unit)?, lockInfo: String = "") {
    val context = androidx.compose.ui.platform.LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
        if (onEdit != null) {
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Edit, contentDescription = "Rename card", modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        // Klepnutí na zámek ukáže, co o ochraně proti zápisu hlásil systém (ověření, že se karta pozná správně).
        LockGlyph(
            locked = readOnly,
            modifier = Modifier.size(22.dp).clickable(enabled = lockInfo.isNotEmpty()) {
                android.widget.Toast.makeText(
                    context, (if (readOnly) "Locked (write-protected)\n" else "Unlocked\n") + lockInfo,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            },
        )
    }
}

/** Tlustý zaoblený progress; [progress] `null` = neurčitý. */
@Composable
fun ThickProgress(progress: Float?, description: String, modifier: Modifier = Modifier) {
    val m = modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).semantics { contentDescription = description }
    if (progress == null) LinearProgressIndicator(modifier = m)
    else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = m)
}

/** Dlaždice s číslem a popiskem (výsledek importu); stejná výška všech tří. */
@Composable
fun StatTile(value: Int, label: String, tone: Tone, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    val (container, onContainer) = when (tone) {
        Tone.Neutral -> c.surfaceContainerHigh to c.onSurface
        else -> toneColors(tone)
    }
    val m = modifier.height(88.dp).let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        shape = MaterialTheme.shapes.large,
        modifier = m,
    ) {
        Column(
            Modifier.fillMaxWidth().height(88.dp).padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(Fmt.num(value), style = MaterialTheme.typography.headlineMedium)
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
}

/** Spodní lišta s hlavní akcí v dosahu palce; respektuje navigační lištu systému. */
@Composable
fun ActionBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun levelColor(level: StorageLevel): Color = when (level) {
    StorageLevel.NORMAL -> MaterialTheme.colorScheme.primary
    StorageLevel.WARNING -> LocalWarningColor.current
    StorageLevel.CRITICAL -> MaterialTheme.colorScheme.error
}

/**
 * Sloupcový graf zaplněnosti telefonu: plný úsek je obsazené místo, světlejší úsek je to, co přibude
 * po uložení ([adding]). Barva je modrá do 80 %, oranžová od 80 % a červená od 90 %.
 */
@Composable
fun StorageBar(space: StorageSpace, adding: Long = 0, addingNote: String = "after saving", compact: Boolean = false) {
    val usedF = space.usedFraction()
    val projF = space.usedFraction(adding)
    val usedLevel = StorageLevel.of(usedF)
    val projLevel = StorageLevel.of(projF)
    val usedColor = levelColor(usedLevel)
    val projColor = levelColor(projLevel)
    val pct = (usedF * 100).toInt()

    val barHeight = if (compact) 6.dp else 14.dp
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Phone storage", style = MaterialTheme.typography.titleSmall)
            Text(
                "${Bytes.format(space.free)} free" + when (usedLevel) {
                    StorageLevel.NORMAL -> ""
                    StorageLevel.WARNING -> " · low space"
                    StorageLevel.CRITICAL -> " · very low space"
                } + if (compact && adding > 0) " · +${Bytes.format(adding)}" else "",
                style = MaterialTheme.typography.titleSmall,
                color = if (usedLevel == StorageLevel.NORMAL) MaterialTheme.colorScheme.onSurface else usedColor,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(barHeight).clip(RoundedCornerShape(barHeight / 2))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics { contentDescription = "Phone storage $pct percent full, ${Bytes.format(space.free)} free" },
        ) {
            if (adding > 0) {
                Box(Modifier.fillMaxWidth(projF.toFloat()).height(barHeight).background(projColor.copy(alpha = 0.45f)))
            }
            Box(Modifier.fillMaxWidth(usedF.toFloat()).height(barHeight).background(usedColor))
        }
        if (!compact) Text(
            "${Bytes.format(space.used)} of ${Bytes.format(space.total)} used ($pct%)",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!compact && adding > 0) {
            val after = (projF * 100).toInt()
            Text(
                "$addingNote: up to ${Bytes.format(space.used + adding)} ($after%)" + when (projLevel) {
                    StorageLevel.NORMAL -> ""
                    StorageLevel.WARNING -> " · getting full"
                    StorageLevel.CRITICAL -> " · almost full"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (projLevel == StorageLevel.NORMAL) MaterialTheme.colorScheme.onSurfaceVariant else projColor,
            )
        }
    }
}

/** Karta s grafem zaplněnosti. */
@Composable
fun StorageCard(space: StorageSpace, adding: Long = 0, addingNote: String = "after saving", compact: Boolean = false) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(if (compact) 12.dp else 16.dp)) { StorageBar(space, adding, addingNote, compact) }
    }
}

object Fmt {
    /** `NIKON D750 · 5B2E-A632`, nebo jen UUID, když jmenovka chybí. */
    fun cardLabel(name: String?, uuid: String?): String =
        listOfNotNull(name?.trim()?.takeIf { it.isNotEmpty() }, uuid).joinToString(" · ")

    /** `1284` → `1 284` (nezlomitelná mezera), čte se lépe než čárka. */
    fun num(n: Int): String = n.toString().reversed().chunked(3).joinToString(" ").reversed()

    fun duration(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)
}
