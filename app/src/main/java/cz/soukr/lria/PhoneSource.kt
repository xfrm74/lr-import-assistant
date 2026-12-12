package cz.soukr.lria

import java.io.File

/**
 * Fotky a videa z vlastního telefonu (složka `DCIM`) jako druhý zdroj vedle karty z fotoaparátu.
 * Soubory se z telefonu jen kopírují (originály zůstávají), do dávky v `lria-inbox` pod stejnými názvy
 * a se stejným logem jako u karty.
 */
object PhoneSource {
    /** „UUID karty" v logu a v cache metadat; skutečné UUID karty takhle nevypadá. */
    const val UUID = "phone"
    const val LABEL = "Phone"

    val EXTENSIONS = setOf("jpg", "jpeg", "heic", "heif", "dng", "mp4", "mov")

    /** Složky v `DCIM`, které nejsou fotografie (snímky a záznamy obrazovky). */
    private val SKIP_DIRS = setOf("screenshots", "screen recordings", "screen_recordings")

    /**
     * Média přímo v [dcim] a v jeho podsložkách (typicky `Camera`), bez skrytých souborů
     * (Samsung tak odkládá smazané: `.trashed-…`) a bez složek se snímky obrazovky.
     * Cesty jsou relativní ke kořeni telefonu (`DCIM/Camera/…`), stejně jako u karty.
     */
    fun scan(dcim: File): List<SourceFile> {
        if (!dcim.isDirectory) return emptyList()
        val out = mutableListOf<SourceFile>()
        fun addFrom(dir: File, rel: String) {
            for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (f.name.startsWith(".") || !f.isFile) continue
                if (f.name.substringAfterLast('.', "").lowercase() !in EXTENSIONS) continue
                out += SourceFile("$rel/${f.name}", f.length(), f.lastModified(), LocalFileSource(f))
            }
        }
        addFrom(dcim, "DCIM")
        dcim.listFiles { d -> d.isDirectory && !d.name.startsWith(".") && d.name.lowercase() !in SKIP_DIRS }
            .orEmpty().sortedBy { it.name }
            .forEach { addFrom(it, "DCIM/${it.name}") }
        return out
    }

    /**
     * Telefon nemá v souborech vždy model (video, HEIC), proto se všem přiřadí model telefonu;
     * název souboru pak nese stejný slug u fotek i videí.
     */
    fun withModel(metas: Map<SourceFile, Metadata>, model: String): Map<SourceFile, Metadata> =
        metas.mapValues { (_, m) -> m.copy(model = model) }

    /** Soubory, jejichž čas pořízení leží v rozsahu [from]–[to] (obě meze včetně, `null` = bez omezení). */
    fun inRange(
        metas: Map<SourceFile, Metadata>,
        from: java.time.LocalDateTime?,
        to: java.time.LocalDateTime?,
    ): List<SourceFile> = metas.filter { RangeFilter.between(from, to, it.value.capturedAt) }.keys.sortedBy { it.relativePath }
}
