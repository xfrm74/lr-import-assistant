package cz.soukr.lria

/**
 * Co je na kartě podle logu už uložené a co ne. Rozhoduje název a velikost; otisk obsahu se porovná až při Save,
 * protože by se kvůli němu musela číst karta.
 */
class CardPlan(
    private val files: Collection<SourceFile>,
    private val saved: Set<SourceFile>,
    private val savable: Set<SourceFile>,
    /** Podmnožina [saved]: podle logu zkopírované, ale kopie už v `lria-inbox` není. */
    private val gone: Set<SourceFile> = emptySet(),
    /** Soubory na kartě, které appka neumí uložit (viz [CardScan.ignored]). */
    private val ignored: Int = 0,
) {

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
            gone = gone.size,
            ignored = ignored,
        )
    }

    companion object {
        fun of(
            files: List<SourceFile>, slugFor: (String?) -> String?, read: (SourceFile) -> Metadata,
            ignored: Int = 0,
            /** Je kopie souboru z některé z těchto dávek ještě v telefonu? */
            onPhone: (batches: List<String>, destName: String, size: Long) -> Boolean = { _, _, _ -> true },
            /** Dávky, ve kterých je soubor podle logu zkopírovaný; `null` = nikdy. */
            copiedIn: (destName: String, size: Long) -> List<String>?,
        ): CardPlan {
            val saved = mutableSetOf<SourceFile>()
            val gone = mutableSetOf<SourceFile>()
            for (p in ImportPlanner.plan(files, slugFor, read)) {
                val name = p.destName ?: continue
                val batches = copiedIn(name, p.source.size) ?: continue
                saved += p.source
                if (!onPhone(batches, name, p.source.size)) gone += p.source
            }
            // Nový model ještě nemá slug (uživatel ho teprve napíše), ale uložit půjde.
            val savable = ImportPlanner.plan(files, { m -> m?.let { slugFor(it) ?: "x" } }, read)
                .filter { it.destName != null }.map { it.source }.toSet()
            return CardPlan(files, saved, savable, gone, ignored)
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
    /** Zkopírované dříve, ale v telefonu už nejsou (např. smazané po importu do Lightroomu). */
    val gone: Int = 0,
    /** Soubory nepodporovaného typu, které zůstanou jen na kartě. */
    val ignored: Int = 0,
) {
    private val allCopied get() = onCard > 0 && saved == onCard

    /** Jen tehdy smí být panel zelený: celá karta (ne jen zvolené dny) je uložená a kopie v telefonu pořád jsou. */
    val everythingSaved get() = allCopied && gone == 0 && ignored == 0

    fun title(): String = when {
        onCard == 0 -> "No photos to save"
        everythingSaved -> "Everything on this card is saved"
        allCopied && ignored > 0 -> "Some files cannot be saved"
        allCopied -> "All copied before"
        newFiles > 0 -> "${Fmt.num(newFiles)} new · ${Bytes.format(newBytes)}"
        cannotSave > 0 -> "Nothing more can be saved"
        else -> "Selected days are saved"
    }

    fun details(): List<String> = buildList {
        add("${Fmt.num(onCard)} on card · ${Fmt.num(saved)} already saved")
        if (cannotSave > 0) add("${Fmt.num(cannotSave)} cannot be saved (no camera model or not readable)")
        if (outside > 0) add("${Fmt.num(outside)} more not saved, outside the selected days")
        if (gone > 0) add(
            "${Fmt.num(gone)} of the saved files are no longer in lria-inbox on this phone. Make sure you have them elsewhere before you erase the card.",
        )
        if (allCopied) add("Matched by name and size. Check again also compares a fingerprint of each file.")
    }

    fun saveLabel(): String = if (newFiles > 0) "Save ${Fmt.num(newFiles)} new · ${Bytes.format(newBytes)}" else "Check again"
}
