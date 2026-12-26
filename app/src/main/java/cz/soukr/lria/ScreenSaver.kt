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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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

    /** Čeká appka na to, až uživatel něco udělá? */
    fun needsUser(p: ImportProgress): Boolean = p.waiting && p.advice != RecoveryAdvice.RECONNECTING

    /** Kolik času po dokončení drží černá obrazovka displej rozsvícený; pak se telefon zamkne jako obvykle. */
    const val DONE_HOLD_MS = 10 * 60_000L

    /** Zelená fajfka jen s důkazem: něco se opravdu uložilo a nic není k řešení. */
    fun allSaved(r: ImportResult): Boolean =
        r.test == null && r.outcome == Outcome.DONE && r.copied > 0 && r.errors == 0 && r.damaged == 0 &&
            r.checkNote == null && r.ignored == 0 && r.piProblem == null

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

/**
 * Černá obrazovka přes celý displej; klepnutím se vrátí appka. [enabled] = karta se čte a nic nepřekáží, nebo se čtení
 * právě skončilo. Když skončí za tmy, zůstane na černé výsledek (zelená fajfka), dokud na ni uživatel neklepne.
 */
@Composable
fun ScreenSaverOverlay(progress: ImportProgress?, enabled: Boolean) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var wasDark by remember { mutableStateOf(false) }
    val running = enabled && progress != null && !progress.finished
    LaunchedEffect(running) {
        // Nové čtení začíná se světlým displejem, i když se appky dlouho nikdo nedotkl.
        if (running) { ScreenSaver.touched(); wasDark = false }
        while (running) { now = SystemClock.elapsedRealtime(); delay(1_000) }
    }
    // Po zásahu uživatele (odemknout, přepojit) zůstane displej světlý celou minutu.
    val needs = progress != null && ScreenSaver.needsUser(progress)
    LaunchedEffect(needs) { if (!needs && running) ScreenSaver.touched() }
    val dark = running && ScreenSaver.dimmed(maxOf(now, ScreenSaver.touchedAt), ScreenSaver.touchedAt, progress)
    SideEffect { if (running) wasDark = dark }
    val result = progress?.result?.takeIf { enabled && progress.finished && wasDark && it.test == null }
    if (!dark && result == null) return
    val close = { ScreenSaver.touched(); wasDark = false }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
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
        LaunchedEffect(window, result != null) {
            if (result != null) {
                delay(ScreenSaver.DONE_HOLD_MS)
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        // Text se po minutě posouvá, ať se na displeji nevypálí.
        val step = ((now / 60_000) % 5).toInt()
        // Černé body na OLED nesvítí, takže velký stav skoro nic nestojí a je vidět i na dálku.
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "Show the app") { close() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.offset(y = ((step - 2) * 48).dp).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val grey = Color(0xFFBDBDBD)
                val big = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
                when {
                    result == null -> Text(ScreenSaver.status(progress!!), color = grey, style = big, textAlign = TextAlign.Center)
                    ScreenSaver.allSaved(result) -> Icon(
                        Icons.Default.Check, contentDescription = "Saved", tint = LocalSuccess.current.strong,
                        modifier = Modifier.size(220.dp),
                    )
                    else -> {
                        // Cokoli k řešení: žádná fajfka, ale vykřičník a jednou větou co se stalo.
                        Icon(
                            Icons.Default.Warning, contentDescription = "Needs attention", tint = LocalWarning.current.strong,
                            modifier = Modifier.size(160.dp),
                        )
                        Text(
                            if (result.damaged > 0) "Some files look damaged" else result.summaryLine(),
                            color = grey, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                        )
                    }
                }
                if (result != null && ScreenSaver.allSaved(result) && result.outOfRange > 0) {
                    Text("Selected days saved", color = grey, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}
