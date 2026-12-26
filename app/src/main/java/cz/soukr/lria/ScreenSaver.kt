package cz.soukr.lria

import android.os.SystemClock
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.delay

/**
 * Úsporný displej při čtení karty. Telefon se nesmí zamknout (zamčený Android po softwarovém přepojení čtečky kartu
 * nepřipojí), takže displej zůstává zapnutý, ale po chvíli bez dotyku je černý s nejnižším jasem; na OLED černé body
 * skoro nic neberou. Jakmile appka potřebuje uživatele, nebo je hotovo, černá obrazovka zmizí.
 */
object ScreenSaver {
    const val IDLE_MS = 60_000L

    /** Kdy se uživatel naposledy dotkl appky (`elapsedRealtime`). */
    var touchedAt by mutableLongStateOf(0L)
        private set

    fun touched(now: Long = SystemClock.elapsedRealtime()) { touchedAt = now }

    /** Ztmavit hned, bez čekání. */
    fun dimNow() { touchedAt = SystemClock.elapsedRealtime() - IDLE_MS }

    /** Má být displej ztmavený? Bez Androidu, aby šlo testovat. */
    fun dimmed(now: Long, lastTouch: Long, progress: ImportProgress?): Boolean =
        progress != null && !progress.finished && !needsUser(progress) && now - lastTouch >= IDLE_MS

    /** Druhý řádek na černé obrazovce při kopírování: který soubor a kolik zbývá. */
    fun details(p: ImportProgress, now: Long = System.currentTimeMillis()): String {
        val file = "File ${Fmt.num(p.done)} of ${Fmt.num(p.total)}"
        val elapsed = now - p.copyStartedAt
        if (p.copyStartedAt == 0L || elapsed < 3_000 || p.bytesDone <= 0) return file
        val left = (p.bytesTotal - p.bytesDone).coerceAtLeast(0) * elapsed / p.bytesDone / 1000
        return "$file · ${Fmt.duration(left)} left"
    }

    /** Čeká appka na to, až uživatel něco udělá? */
    fun needsUser(p: ImportProgress): Boolean = p.waiting && p.advice != RecoveryAdvice.RECONNECTING

    fun status(p: ImportProgress): String = when {
        p.waiting -> "Reconnecting the reader…"
        p.breakUntil > 0 -> "Break, the card is resting"
        p.test -> "Test import · ${Bytes.format(p.bytesDone)} read"
        p.phase == Phase.CHECKING -> "Checking duplicates ${Fmt.num(p.done)} / ${Fmt.num(p.total)}"
        p.phase == Phase.INSPECTING -> "Checking files ${Fmt.num(p.done)} / ${Fmt.num(p.total)}"
        p.phase == Phase.COPYING && p.bytesTotal > 0 -> "Copying ${p.bytesDone * 100 / p.bytesTotal}%"
        else -> "Preparing…"
    }
}

/** Černá obrazovka přes celý displej; klepnutím se vrátí appka. [enabled] = běží čtení karty a nic nepřekáží. */
@Composable
fun ScreenSaverOverlay(progress: ImportProgress?, enabled: Boolean) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(enabled) {
        // Nové čtení začíná se světlým displejem, i když se appky dlouho nikdo nedotkl.
        if (enabled) ScreenSaver.touched()
        while (enabled) { now = SystemClock.elapsedRealtime(); delay(1_000) }
    }
    // Po zásahu uživatele (odemknout, přepojit) zůstane displej světlý celou minutu.
    val needs = progress != null && ScreenSaver.needsUser(progress)
    LaunchedEffect(needs) { if (!needs && enabled) ScreenSaver.touched() }
    if (!enabled || progress == null || !ScreenSaver.dimmed(maxOf(now, ScreenSaver.touchedAt), ScreenSaver.touchedAt, progress)) return

    Dialog(
        onDismissRequest = { ScreenSaver.touched() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                attributes = attributes.apply { screenBrightness = 0.1f }
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                setDimAmount(1f)
                insetsController?.hide(WindowInsets.Type.systemBars())
            }
            onDispose {}
        }
        // Text se po minutě posouvá, ať se na displeji nevypálí.
        val step = ((now / 60_000) % 5).toInt()
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "Show the app") { ScreenSaver.touched() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.offset(y = ((step - 2) * 48).dp).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val grey = Color(0xFFBDBDBD)
                // Černé body na OLED nesvítí, takže velký stav skoro nic nestojí a je vidět i na dálku.
                if (progress.phase == Phase.COPYING && !progress.test && !progress.waiting && progress.bytesTotal > 0) {
                    val part = progress.bytesDone.toFloat() / progress.bytesTotal
                    Text("Copying", color = grey, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${(part * 100).toInt()}%", color = grey,
                        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                    )
                    LinearProgressIndicator(
                        progress = { part }, color = grey, trackColor = Color(0xFF303030), drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                    )
                    Text(ScreenSaver.details(progress), color = grey, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                } else {
                    Text(ScreenSaver.status(progress), color = grey, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                }
                Text("Do not lock the phone. Tap to show the app.", color = grey, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
        }
    }
}
