package cz.soukr.lrrenamer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Barevný tón karet: neutrální, úspěch („můžete odpojit"), upozornění, chyba. */
enum class Tone { Neutral, Success, Warning, Error }

@Composable
private fun toneColors(tone: Tone): Pair<Color, Color> {
    val c = MaterialTheme.colorScheme
    return when (tone) {
        Tone.Neutral -> c.secondaryContainer to c.onSecondaryContainer
        Tone.Success -> LocalSuccess.current.let { it.container to it.onContainer }
        Tone.Warning -> c.tertiaryContainer to c.onTertiaryContainer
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

/** Řádek s upozorněním (ikona + text) v barevném pozadí. */
@Composable
fun Banner(text: String, tone: Tone = Tone.Warning) {
    val (container, onContainer) = toneColors(tone)
    Surface(color = container, contentColor = onContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (tone == Tone.Neutral) Icons.Default.Info else Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Tlustý zaoblený progress; [progress] `null` = neurčitý. */
@Composable
fun ThickProgress(progress: Float?, description: String, modifier: Modifier = Modifier) {
    val m = modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).semantics { contentDescription = description }
    if (progress == null) LinearProgressIndicator(modifier = m)
    else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = m)
}

/** Dlaždice s číslem a popiskem (výsledek importu). */
@Composable
fun StatTile(value: Int, label: String, tone: Tone, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val (container, onContainer) = toneColors(tone)
    val m = modifier.let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        shape = MaterialTheme.shapes.large,
        modifier = m,
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(Fmt.num(value), style = MaterialTheme.typography.headlineMedium)
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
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

object Fmt {
    /** `1284` → `1 284` (nezlomitelná mezera), čte se lépe než čárka. */
    fun num(n: Int): String = n.toString().reversed().chunked(3).joinToString(" ").reversed()

    fun duration(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)
}
