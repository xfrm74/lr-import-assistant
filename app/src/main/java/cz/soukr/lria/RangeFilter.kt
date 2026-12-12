package cz.soukr.lria

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Výběr souborů podle data pořízení („posledních X dnů"), po kalendářních dnech:
 * `1` = dnes od půlnoci, `3` = dnes a dva dny zpátky. `null` = všechno.
 */
object RangeFilter {
    val OPTIONS: List<Int?> = listOf(null, 1, 3, 7, 30)

    fun label(days: Int?): String = when (days) {
        null -> "All"
        1 -> "Today"
        else -> "$days d"
    }

    /** Do věty: „all dates", „today", „last 3 days". */
    fun describe(days: Int?): String = when (days) {
        null -> "all dates"
        1 -> "today"
        else -> "last $days days"
    }

    fun cutoff(days: Int?, today: LocalDate = LocalDate.now()): LocalDateTime? =
        days?.let { today.minusDays((it - 1).toLong()).atStartOfDay() }

    /** Rozsah od–do, obě meze včetně; `null` mez neomezuje. Soubor bez známého času se počítá. */
    fun between(from: LocalDateTime?, to: LocalDateTime?, time: LocalDateTime?): Boolean =
        time == null || ((from == null || !time.isBefore(from)) && (to == null || !time.isAfter(to)))

    /** Soubor bez známého času se do rozsahu počítá (nic se kvůli tomu neskrývá). */
    fun within(cutoff: LocalDateTime?, time: LocalDateTime?): Boolean =
        cutoff == null || time == null || !time.isBefore(cutoff)
}
