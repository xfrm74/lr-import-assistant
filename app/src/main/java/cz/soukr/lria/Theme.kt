package cz.soukr.lria

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Barvy stavu, které Material schéma nemá: [container] a [onContainer] pro panel, [strong] pro text a ikonu na běžném pozadí. */
@Immutable
class StatusColors(val container: Color, val onContainer: Color, val strong: Color)

// Zelená = uloženo/bezpečné, jantarová = zkontrolovat, červená = selhalo. K ničemu jinému se nepoužívají.
private val SuccessLight = StatusColors(Color(0xFFBDF0C2), Color(0xFF00210A), Color(0xFF1B6B2E))
private val SuccessDark = StatusColors(Color(0xFF0F4F22), Color(0xFFC8F6CC), Color(0xFF86D993))
private val WarningLight = StatusColors(Color(0xFFFFDDB0), Color(0xFF2B1700), Color(0xFF8A4B00))
private val WarningDark = StatusColors(Color(0xFF5E3A00), Color(0xFFFFE3C0), Color(0xFFFFB95C))

val LocalSuccess = staticCompositionLocalOf { SuccessLight }
val LocalWarning = staticCompositionLocalOf { WarningLight }

private val LightScheme = lightColorScheme(
    primary = Color(0xFF00567A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC5E7FF),
    onPrimaryContainer = Color(0xFF001E2D),
    secondary = Color(0xFF4A5C68),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5E3EE),
    onSecondaryContainer = Color(0xFF0C1B25),
    tertiary = Color(0xFF5B4B8A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE7DEFF),
    onTertiaryContainer = Color(0xFF1B0B45),
    error = Color(0xFFA8101A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410003),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF14191D),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF14191D),
    surfaceVariant = Color(0xFFDDE3E9),
    onSurfaceVariant = Color(0xFF3C464E),
    surfaceTint = Color(0xFF00567A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4F7),
    surfaceContainer = Color(0xFFEAEEF2),
    surfaceContainerHigh = Color(0xFFE3E8ED),
    surfaceContainerHighest = Color(0xFFDCE2E8),
    surfaceDim = Color(0xFFD6DBE0),
    surfaceBright = Color(0xFFF8FAFC),
    outline = Color(0xFF69747D),
    outlineVariant = Color(0xFFBAC4CC),
    inverseSurface = Color(0xFF2A3136),
    inverseOnSurface = Color(0xFFEFF2F5),
    inversePrimary = Color(0xFF86CFFA),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF86CFFA),
    onPrimary = Color(0xFF003549),
    primaryContainer = Color(0xFF004C6B),
    onPrimaryContainer = Color(0xFFC5E7FF),
    secondary = Color(0xFFB6C8D5),
    onSecondary = Color(0xFF21323D),
    secondaryContainer = Color(0xFF2F404B),
    onSecondaryContainer = Color(0xFFDCEAF5),
    tertiary = Color(0xFFCDBDFF),
    onTertiary = Color(0xFF33215F),
    tertiaryContainer = Color(0xFF493977),
    onTertiaryContainer = Color(0xFFE7DEFF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690007),
    errorContainer = Color(0xFF7E0A12),
    onErrorContainer = Color(0xFFFFE2DE),
    background = Color(0xFF0E1316),
    onBackground = Color(0xFFE6EAED),
    surface = Color(0xFF0E1316),
    onSurface = Color(0xFFE6EAED),
    surfaceVariant = Color(0xFF3C464E),
    onSurfaceVariant = Color(0xFFC3CCD3),
    surfaceTint = Color(0xFF86CFFA),
    surfaceContainerLowest = Color(0xFF090D10),
    surfaceContainerLow = Color(0xFF161B1F),
    surfaceContainer = Color(0xFF1B2125),
    surfaceContainerHigh = Color(0xFF252B30),
    surfaceContainerHighest = Color(0xFF30373C),
    surfaceDim = Color(0xFF0E1316),
    surfaceBright = Color(0xFF343A3F),
    outline = Color(0xFF8D979F),
    outlineVariant = Color(0xFF3F4950),
    inverseSurface = Color(0xFFE6EAED),
    inverseOnSurface = Color(0xFF2A3136),
    inversePrimary = Color(0xFF00567A),
)

private val AppShapes = Shapes(medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(20.dp))

private val AppTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    )
}

/**
 * Pevná paleta (petrolejová podle ikony), světlý i tmavý režim podle systému. Barvy z tapety se nepoužívají:
 * zelená nebo jantarová tapeta by vypadala jako stav importu a kontrast by nebyl zaručený.
 */
@Composable
fun LrTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(
        LocalSuccess provides if (dark) SuccessDark else SuccessLight,
        LocalWarning provides if (dark) WarningDark else WarningLight,
    ) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, shapes = AppShapes, typography = AppTypography, content = content)
    }
}
