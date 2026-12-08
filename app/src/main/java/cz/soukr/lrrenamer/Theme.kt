package cz.soukr.lrrenamer

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Dvojice barev kontejneru a textu pro stavy, které Material schéma nemá (úspěch, varování). */
@Immutable
class SuccessColors(val container: Color, val onContainer: Color)

/** Jantarová pro „zkontrolujte"; zelená = bezpečné, jantarová = zkontrolovat, červená = selhalo. */
val LocalAmber = staticCompositionLocalOf { SuccessColors(Color(0xFFFFDEA6), Color(0xFF261A00)) }

/** Oranžová pro zaplněnost 80–90 %. */
val LocalWarningColor = staticCompositionLocalOf { Color(0xFFF57C00) }

/** Oranžová pro TEXT (světlý režim potřebuje tmavší odstín kvůli kontrastu 4,5 : 1); výplň grafu zůstává jasnější. */
val LocalWarningText = staticCompositionLocalOf { Color(0xFFB35C00) }

val LocalSuccess = staticCompositionLocalOf { SuccessColors(Color(0xFFC8EBCB), Color(0xFF0B2112)) }

/** Dynamické barvy systému (minSdk 34, takže vždy dostupné), světlý i tmavý režim podle systému. */
@Composable
fun LrTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val success = if (dark) SuccessColors(Color(0xFF1F4D2E), Color(0xFFC8EBCB))
    else SuccessColors(Color(0xFFC8EBCB), Color(0xFF0B2112))
    CompositionLocalProvider(
        LocalSuccess provides success,
        LocalAmber provides if (dark) SuccessColors(Color(0xFF4A3800), Color(0xFFFFDEA6))
        else SuccessColors(Color(0xFFFFDEA6), Color(0xFF261A00)),
        LocalWarningColor provides if (dark) Color(0xFFFFB74D) else Color(0xFFF57C00),
        LocalWarningText provides if (dark) Color(0xFFFFB74D) else Color(0xFFB35C00),
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
