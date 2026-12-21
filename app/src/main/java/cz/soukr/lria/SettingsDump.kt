package cz.soukr.lria

import android.content.Context
import android.net.Uri
import android.provider.Settings

/**
 * Výpis systémových nastavení (`Settings.Global`, `Secure`, `System`) pro porovnání dvou zařízení,
 * například telefonu a tabletu. Jen čtení, bez zvláštního oprávnění. Vynechávají se hodnoty, které
 * mohou být osobní nebo tajné (názvy zařízení, účty, adresy, klíče…), a dlouhé hodnoty se zkracují.
 * Kolik klíčů systém aplikaci ukáže, závisí na verzi Androidu; neviditelné se prostě neobjeví.
 */
object SettingsDump {
    /** Klíč, jehož hodnotu nikdy nevypisujeme (osobní nebo tajná data). */
    private val SENSITIVE = Regex(
        "password|passwd|token|secret|credential|cookie|android_id|ssid|imei|imsi|serial|e_?mail|account|" +
            "(^|_)key($|_)|(device|bluetooth|user|owner|host|phone|wifi)_?(name|number|address|id)|mac_address|" +
            "bluetooth_address|location|wifi_|cert|uuid|session_id",
        RegexOption.IGNORE_CASE,
    )

    /** Klíče týkající se USB, napájení a baterie (zkrácený výpis). */
    private val RELEVANT = Regex(
        "usb|otg|charg|power|battery|batt|adb|storage|mass|thermal|typec|vbus|host|sem_|dex|doze|standby|sleep|" +
            "development|stay_on|wireless|protect|block|restrict|accessory|ums",
        RegexOption.IGNORE_CASE,
    )

    class Entry(val table: String, val name: String, val value: String)

    /** Formát výpisu: záhlaví a řádky `[tabulka] klíč=hodnota`, seřazené, ať jdou dva výpisy porovnat. */
    fun format(header: String, entries: List<Entry>, onlyRelevant: Boolean): String {
        val shown = entries
            .filter { !SENSITIVE.containsMatchIn(it.name) }
            .filter { !onlyRelevant || RELEVANT.containsMatchIn(it.name) }
            .sortedWith(compareBy({ it.table }, { it.name }))
        val body = shown.joinToString("\n") { "[${it.table}] ${it.name}=${it.value.replace('\n', ' ').take(MAX_VALUE)}" }
        val kind = if (onlyRelevant) "USB / power / battery keys" else "all keys"
        return "$header\nSettings dump ($kind): ${shown.size} of ${entries.size} readable keys\n\n$body"
    }

    private const val MAX_VALUE = 120

    fun read(ctx: Context): List<Entry> {
        val tables = listOf(
            "global" to Settings.Global.CONTENT_URI,
            "secure" to Settings.Secure.CONTENT_URI,
            "system" to Settings.System.CONTENT_URI,
        )
        return tables.flatMap { (table, uri) -> query(ctx, table, uri) }
    }

    private fun query(ctx: Context, table: String, uri: Uri): List<Entry> = try {
        ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
            buildList { while (c.moveToNext()) add(Entry(table, c.getString(0) ?: "", c.getString(1) ?: "")) }
        } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    fun dump(ctx: Context, onlyRelevant: Boolean): String {
        val header = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, " +
            "build ${android.os.Build.DISPLAY}, kernel ${System.getProperty("os.version")}"
        return format(header, read(ctx), onlyRelevant)
    }
}
