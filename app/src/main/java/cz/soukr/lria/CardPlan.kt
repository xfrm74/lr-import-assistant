package cz.soukr.lria

/**
 * Co je na kartě podle logu už uložené a co ne. Rozhoduje název a velikost; otisk obsahu se porovná až při Save,
 * protože by se kvůli němu musela číst karta.
 */
class CardPlan(private val files: Collection<SourceFile>, private val saved: Set<SourceFile>, private val savable: Set<SourceFile>) {

    /** Stav pro hlavní panel; [selected] jsou soubory ve zvoleném rozsahu dnů. */
    fun status(selected: Collection<SourceFile>): CardSaveStatus {
        val sel = selected.toSet()
        val fresh = sel.filter { it !in saved }
        val toSave = fresh.filter { it in savable }
        return CardSaveStatus(
            onCard = files.size,
            saved = files.count { it in saved },
            newFiles = toSave.size,
            newBytes = toSave.sumOf { it.size },
            cannotSave = fresh.size - toSave.size,
            outside = files.count { it !in sel && it !in saved },
        )
    }

    companion object {
        fun of(
            files: List<SourceFile>, slugFor: (String?) -> String?, read: (SourceFile) -> Metadata,
            isKnown: (destName: String, size: Long) -> Boolean,
        ): CardPlan {
            val saved = ImportPlanner.plan(files, slugFor, read)
                .filter { p -> p.destName?.let { isKnown(it, p.source.size) } == true }.map { it.source }.toSet()
            // Nový model ještě nemá slug (uživatel ho teprve napíše), ale uložit půjde.
            val savable = ImportPlanner.plan(files, { m -> m?.let { slugFor(it) ?: "x" } }, read)
                .filter { it.destName != null }.map { it.source }.toSet()
            return CardPlan(files, saved, savable)
        }
    }
}

data class CardSaveStatus(
    val onCard: Int,
    val saved: Int,
    /** Nové soubory ve zvoleném rozsahu, které půjde uložit. */
    val newFiles: Int,
    val newBytes: Long,
    /** Soubory ve zvoleném rozsahu bez modelu nebo nečitelné; uložit nepůjdou. */
    val cannotSave: Int,
    /** Neuložené soubory mimo zvolené dny. */
    val outside: Int,
) {
    /** Jen tehdy smí být panel zelený: uložená je celá karta, ne jen zvolené dny. */
    val everythingSaved get() = saved == onCard

    fun title(): String = when {
        everythingSaved -> "Everything on this card is saved"
        newFiles > 0 -> "${Fmt.num(newFiles)} new · ${Bytes.format(newBytes)}"
        cannotSave > 0 -> "Nothing more can be saved"
        else -> "Selected days are saved"
    }

    fun details(): List<String> = buildList {
        add("${Fmt.num(onCard)} on card · ${Fmt.num(saved)} already saved")
        if (cannotSave > 0) add("${Fmt.num(cannotSave)} cannot be saved (no camera model or not readable)")
        if (outside > 0) add("${Fmt.num(outside)} more not saved, outside the selected days")
        if (everythingSaved) add("Matched by name and size. Tap Check again to compare the content too.")
    }

    fun saveLabel(): String = if (newFiles > 0) "Save ${Fmt.num(newFiles)} new · ${Bytes.format(newBytes)}" else "Check again"
}
