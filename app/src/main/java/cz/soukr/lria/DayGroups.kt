package cz.soukr.lria

import java.time.LocalDate
import java.time.LocalDateTime

/** Jedna fotka z pohledu uživatele: RAW+JPG dvojice je jedna položka, video taky. */
class PhotoGroup(
    /** Soubory dvojice, RAW první; první z nich se ukazuje jako náhled. */
    val files: List<SourceFile>,
    val capturedAt: LocalDateTime,
) {
    val lead: SourceFile get() = files.first()
    val bytes: Long get() = files.sumOf { it.size }
    val isVideo: Boolean get() = Media.isVideo(lead.extension)
    /** Přípony dvojice malými písmeny, např. `raf+jpg`; k označení RAW+JPG na náhledu. */
    val kinds: String get() = files.joinToString("+") { it.extension.lowercase() }
}

/** Všechny položky jednoho kalendářního dne. */
class Day(val date: LocalDate, val groups: List<PhotoGroup>) {
    val fileCount: Int get() = groups.sumOf { it.files.size }
    val bytes: Long get() = groups.sumOf { it.bytes }
}

/**
 * Rozdělení souborů karty po dnech pořízení pro výběr s náhledy. Den dvojice RAW+JPG se určuje
 * stejně jako při importu ([ImportPlanner.leadOf]), takže výběr ve výběrovém okně a filtr
 * ve službě vždy souhlasí.
 */
object DayGroups {
    /** Nejnovější den první, uvnitř dne podle času. */
    fun build(metas: Map<SourceFile, Metadata>): List<Day> =
        metas.keys.groupBy(ImportPlanner::groupKey).values
            .map { group ->
                val ordered = ImportPlanner.rawFirst(group)
                PhotoGroup(ordered, ImportPlanner.leadOf(ordered.map { metas.getValue(it) }).capturedAt)
            }
            .groupBy { it.capturedAt.toLocalDate() }
            .map { (date, groups) -> Day(date, groups.sortedWith(compareBy({ it.capturedAt }, { it.lead.relativePath }))) }
            .sortedByDescending { it.date }

    /** Přepnutí celého měsíce: je-li zvolený celý, vypne se; jinak (nic nebo jen část) se zapne celý. */
    fun toggleMonth(checked: Set<LocalDate>, month: List<LocalDate>): Set<LocalDate> =
        if (checked.containsAll(month)) checked - month.toSet() else checked + month
}
