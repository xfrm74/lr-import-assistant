package cz.soukr.lria

import android.content.Context
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Technický stav připojené čtečky pro dlaždici na obrazovce s kartou. Texty skládá čistá logika, aby šla testovat. */
data class ReaderInfo(
    val name: String,
    /** `usb3`/`usb2`, `null` = neznámá (chybí potvrzený USB přístup nebo ji nejde poznat). */
    val link: String?,
    val declaredMa: Int,
    val hasAccess: Boolean,
    /** Viz [UsbPower.source]. */
    val power: String,
    val percent: Int,
    val currentMa: Long?,
    val voltageMv: Int,
    val tempC: Float,
    /** Doba od připojení, `null` = čtečka už byla připojená, když appka začala sledovat. */
    val attachedMs: Long?,
    /** Zkušební čtení: `null` = ještě nečetlo. */
    val readOk: Boolean?,
    val readAgoMs: Long,
    val test: String? = null,
    /** Tahle čtečka (VID:PID) už dřív na USB 3 běžela, takže USB 2 je zhoršení, ne její vlastnost. */
    val ranUsb3: Boolean = false,
    /** Čtečka zmizela ze sběrnice; jak dávno byla naposledy vidět. */
    val goneMs: Long? = null,
    /** Kolikrát čtečka zmizela a hned se vrátila (od startu appky) a jak dávno naposledy. */
    val drops: Int = 0,
    val dropAgoMs: Long = 0,
) {
    class Row(val label: String, val value: String, val alert: Boolean = false)

    /**
     * Rychlost je z připojení a samotný reset linky appka nevidí. Když karta přestane odpovídat, nesmí proto dál
     * tvrdit, že USB 3 běží.
     */
    private fun linkRow(): Row {
        val speed = when (link) { "usb3" -> "USB 3"; "usb2" -> "USB 2"; else -> null }
        return when {
            goneMs != null -> Row("USB link", "Lost: reader disconnected, last seen ${ExposureReport.duration(goneMs)} ago", alert = true)
            readOk == false -> Row("USB link", "Probably lost" + (speed?.let { " (was $it)" } ?: "") + ": the card stopped answering", alert = true)
            link == "usb2" && ranUsb3 -> Row("USB link", "USB 2 only, this reader ran on USB 3 before", alert = true)
            link == "usb3" -> Row("USB link", "USB 3 (SuperSpeed)")
            else -> Row("USB link", speed ?: "unknown")
        }
    }

    /** Aspoň jeden řádek hlásí problém: dlaždice dostane žlutý trojúhelník. */
    val alert get() = rows().any { it.alert }

    /** Jeden řádek na hlavní obrazovku; při problému ([alert]) se místo něj ukáže celá dlaždice. */
    fun shortLine(): String = listOfNotNull(
        if (readOk == true) "Reader OK" else "Reader connected",
        when (link) { "usb3" -> "USB 3"; "usb2" -> "USB 2"; else -> null },
        if (power == "batt") "on battery" else "charging ($power)",
        test?.let { "test running" },
    ).joinToString(" · ")

    fun rows(): List<Row> = if (goneMs != null) listOf(linkRow()) else buildList {
        add(linkRow())
        add(Row("Phone power", (if (power == "batt") "On battery" else "External ($power)") + (if (percent >= 0) " · $percent %" else "")))
        val flow = listOfNotNull(
            currentMa?.let { String.format(Locale.ROOT, "%+d mA", it) },
            voltageMv.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "%.2f V", it / 1000.0) },
            String.format(Locale.ROOT, "%.1f °C", tempC),
        )
        add(Row("Battery now", flow.joinToString(" · ")))
        if (declaredMa > 0) add(Row("Reader draw", UsbLink.power(declaredMa, link)))
        add(Row("Connected", attachedMs?.let { ExposureReport.duration(it) } ?: "since before the app started"))
        add(when (readOk) {
            null -> Row("Check read", "not yet")
            true -> Row("Check read", "OK, ${ExposureReport.duration(readAgoMs)} ago")
            false -> Row("Check read", "FAILED ${ExposureReport.duration(readAgoMs)} ago. Unplug the reader and plug it in again.", alert = true)
        })
        if (drops > 0) add(Row("USB dropouts", "$drops×, last ${ExposureReport.duration(dropAgoMs)} ago (the reader came back by itself)", alert = dropAgoMs < DROP_ALERT_MS))
        if (test != null) add(Row("Test", test))
    }

    companion object {
        /** Jak dlouho po odpojení se ještě ukazuje, že čtečka zmizela. */
        private const val SHOW_GONE_MS = 10 * 60_000L
        private const val DROP_ALERT_MS = 10 * 60_000L
        @Volatile private var seen: Pair<ReaderInfo, Long>? = null

        /** Připojená čtečka (nebo foťák jako USB disk), chvíli po odpojení její poslední stav s [goneMs], jinak `null`. */
        fun read(ctx: Context): ReaderInfo? {
            val usb = ctx.getSystemService(UsbManager::class.java)
            val now = SystemClock.elapsedRealtime()
            val d = UsbPing.massStorage(usb).firstOrNull()
                ?: return seen?.takeIf { now - it.second < SHOW_GONE_MS }?.let { it.first.copy(goneMs = now - it.second) }
            val s = ReaderDiagnostics.snapshot(ctx)
            val probe = CardProbe.last
            return ReaderInfo(
                name = listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").ifBlank { "USB reader" },
                link = UsbPing.link(ctx, d),
                declaredMa = ReaderDiagnostics.declaredMa(d),
                hasAccess = usb.hasPermission(d),
                power = UsbPower.source(s.plugged),
                percent = s.percent,
                currentMa = s.currentMicroA?.let { Math.round(it / 1000.0) },
                voltageMv = s.voltageMv,
                tempC = s.tempC,
                attachedMs = ReaderEvents.attachedAt.takeIf { it != 0L }?.let { now - it },
                readOk = probe?.ok,
                readAgoMs = probe?.let { now - it.at } ?: 0,
                test = ReaderTest.active(ctx)?.let { "${it.id} · ${ExposureTracker.progress(ctx, it).text()}" },
                ranUsb3 = UsbPing.ranUsb3(ctx, d),
                drops = ReaderEvents.drops,
                dropAgoMs = now - ReaderEvents.lastDropAt,
            ).also { seen = it to now }
        }
    }
}

/** Žlutá výstražného trojúhelníku; stejná ve světlém i tmavém režimu. */
private val WarningYellow = Color(0xFFF9A825)

/** USB přístup k čtečce: zelený otevřený zámek = povolený, červený zavřený = nepovolený (klepnutím se o něj požádá).
 * Po odpojené čtečce se neukazuje nic. Import na něm nezávisí, slouží diagnostice. */
@Composable
private fun AccessLock(info: ReaderInfo, context: Context) {
    if (info.goneMs != null) return
    val allowed = info.hasAccess
    val color = when {
        !allowed -> MaterialTheme.colorScheme.error
        isSystemInDarkTheme() -> Color(0xFF81C784)
        else -> Color(0xFF2E7D32)
    }
    val tap = if (allowed) Modifier else Modifier.clickable(onClickLabel = "Allow reader access", role = Role.Button) {
        UsbPing.requestIfNeeded(context, force = true)
    }
    Column(
        tap.sizeIn(minWidth = 96.dp, minHeight = 48.dp).padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(painterResource(if (allowed) R.drawable.ic_lock_open else R.drawable.ic_lock_closed), contentDescription = null, Modifier.size(24.dp), tint = color)
        Text(if (allowed) "Access allowed" else "Access blocked", style = MaterialTheme.typography.labelSmall, color = color)
    }
}

/** Dlaždice s technickým stavem čtečky; obnovuje se po 2 s, klepnutí otevře Reader diagnostics. Bez čtečky se neukáže (kromě chvíle po odpojení).
 * [compact]: dokud je čtečka v pořádku, stačí jeden řádek. */
@Composable
fun ReaderTile(compact: Boolean = false, onClick: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<ReaderInfo?>(null) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { ReaderInfo.read(context) }.getOrNull() }
            delay(2_000)
        }
    }
    val i = info ?: return
    if (compact && !i.alert) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClick, modifier = Modifier.weight(1f)) {
                Text(i.shortLine(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Details", style = MaterialTheme.typography.labelLarge)
            }
            AccessLock(i, context)
        }
        return
    }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (i.alert) Icon(Icons.Default.Warning, contentDescription = "Reader problem", modifier = Modifier.size(24.dp), tint = WarningYellow)
                Text(i.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                AccessLock(i, context)
            }
            i.rows().forEach { r ->
                val color = if (r.alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(r.label, Modifier.width(104.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(r.value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
        }
    }
}
