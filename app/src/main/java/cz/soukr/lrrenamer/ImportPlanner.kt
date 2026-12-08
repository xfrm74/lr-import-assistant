package cz.soukr.lrrenamer

/**
 * [destName] je nový název souboru (bez složky; ta je podle dávky) nebo `null`, pokud se soubor
 * nedá pojmenovat; důvod je v [problem] (chybí slug pro model, nebo selhalo čtení metadat).
 */
data class PlannedFile(
    val source: SourceFile,
    val destName: String?,
    val timeSource: TimeSource,
    val model: String?,
    val problem: String? = null,
    /** Čas pořízení (u RAW+JPG dvojice společný), podle něj se filtruje rozsah dnů. */
    val capturedAt: java.time.LocalDateTime? = null,
)

object ImportPlanner {
    private val RAW = setOf("raf", "nef", "arw", "cr2", "dng")

    /**
     * Pro každý soubor spočítá nový název.
     * Soubory se stejným základem názvu ve stejné složce (RAW+JPG) dostanou stejný čas i model,
     * aby se pár nerozešel; bere se z RAWu, pokud ho má.
     *
     * [slugFor] dostane model z EXIF (nebo `null`, např. u videa) a vrátí slug, nebo `null`, když ho nezná.
     */
    fun plan(
        files: List<SourceFile>,
        slugFor: (model: String?) -> String?,
        read: (SourceFile) -> Metadata = { MetadataReader.read(it) },
    ): List<PlannedFile> {
        val groups = files.groupBy { it.parentPath to it.nameWithoutExtension.lowercase() }
        return groups.values.flatMap { group ->
            val ordered = group.sortedBy { if (it.extension.lowercase() in RAW) 0 else 1 }
            val metas = ordered.map { it to read(it) }
            val lead = (metas.firstOrNull { it.second.readError == null && it.second.source != TimeSource.MTIME }
                ?: metas.firstOrNull { it.second.readError == null }
                ?: metas.first()).second
            // Model z RAWu, jinak z kteréhokoli souboru dvojice, který ho zná.
            val model = lead.model ?: metas.firstNotNullOfOrNull { it.second.model }
            val slug = slugFor(model)

            group.map { f ->
                val problem = when {
                    lead.readError != null -> "reading metadata failed: ${lead.readError}"
                    model == null -> "camera model missing in metadata"
                    slug == null -> "no slug for model $model"
                    else -> null
                }
                val dest = if (problem != null) null else {
                    val frame = FrameNumber.parse(f.name) ?: "0000"
                    NameBuilder.fileName(lead.capturedAt, frame, slug!!, f.extension)
                }
                PlannedFile(f, dest, lead.source, model, problem, lead.capturedAt)
            }
        }.sortedBy { it.source.relativePath }
    }
}
