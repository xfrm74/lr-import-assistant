package cz.soukr.lria

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Filtr obrazovky Logs podle stavu záznamu. */
enum class LogStatus(val label: String, val db: String?) {
    ALL("All", null), ERRORS("Errors", "ERROR"), IMPORTED("Imported", "COPIED"), DELETED("Deleted", "DELETED")
}

/** Časové období; [daysBack] = kolik kalendářních dnů před dneškem se ještě bere. */
enum class LogPeriod(val label: String, val daysBack: Long?) {
    ANY("Any time", null), TODAY("Today", 0), WEEK("7 days", 6), MONTH("30 days", 29)
}

/** Výběr záznamů z logu importů. Bez Androidu, aby šel testovat. */
data class LogFilter(
    val status: LogStatus = LogStatus.ALL,
    val period: LogPeriod = LogPeriod.ANY,
    /** UUID karty (nebo [PhoneSource.UUID]); `null` = všechny zdroje. */
    val cardUuid: String? = null,
    /** Hledaný text v cestě, názvu, dávce nebo hlášce. */
    val query: String = "",
) {
    /** Jen stav, žádné jiné zúžení: jedině tehdy se nabízí mazání seznamu. */
    val unnarrowed get() = period == LogPeriod.ANY && cardUuid == null && query.isBlank()

    /** Podmínka `WHERE` a její parametry; skryté („Clear") záznamy se nikdy neberou. */
    fun where(now: Long, zone: ZoneId = ZoneId.systemDefault(), withStatus: Boolean = true): Pair<String, Array<String>> {
        val parts = mutableListOf("hidden=0")
        val args = mutableListOf<String>()
        if (withStatus) status.db?.let { parts += "status=?"; args += it }
        period.daysBack?.let { back ->
            val from = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(back).atStartOfDay(zone)
            parts += "imported_at>=?"; args += from.toInstant().toEpochMilli().toString()
        }
        cardUuid?.let { parts += "card_uuid=?"; args += it }
        val q = query.trim()
        if (q.isNotEmpty()) {
            val like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            val columns = listOf("source_path", "dest_name", "batch", "message")
            parts += columns.joinToString(" OR ", "(", ")") { "$it LIKE ? ESCAPE '\\'" }
            repeat(columns.size) { args += like }
        }
        return parts.joinToString(" AND ") to args.toTypedArray()
    }
}

/** Řádek logu jako text ke zkopírování. */
fun logLine(row: LogRow, zone: TimeZone = TimeZone.getDefault()): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = zone }.format(Date(row.time))
    // Názvy souborů z karty mohou obsahovat zalomení řádku; v textu by padělaly řádky logu.
    fun one(s: String?) = s?.replace(Regex("[\\r\\n]+"), " ")
    val dest = if (row.destName == null) "-" else "${one(row.batch) ?: "?"}/${one(row.destName)}"
    val msg = one(row.message)?.let { " ($it)" } ?: ""
    return "$time ${row.status} [${row.cardUuid}] ${one(row.sourcePath)} → $dest$msg"
}
