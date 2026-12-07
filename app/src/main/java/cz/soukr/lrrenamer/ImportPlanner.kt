package cz.soukr.lrrenamer

data class PlannedFile(val source: SourceFile, val destRelative: String, val timeSource: TimeSource)

object ImportPlanner {
    private val RAW = setOf("raf", "nef", "arw", "cr2", "dng")

    /**
     * Pro každý soubor spočítá cílovou cestu uvnitř `lr-inbox`.
     * Soubory se stejným základem názvu ve stejné složce (RAW+JPG) dostanou stejný čas,
     * aby se pár nerozešel; čas se bere z RAWu, pokud ho má.
     */
    fun plan(
        files: List<SourceFile>,
        slug: String,
        read: (SourceFile) -> Metadata = { MetadataReader.read(it) },
    ): List<PlannedFile> {
        val groups = files.groupBy { it.file.parent to it.file.nameWithoutExtension.lowercase() }
        return groups.values.flatMap { group ->
            val ordered = group.sortedBy { if (it.file.extension.lowercase() in RAW) 0 else 1 }
            val metas = ordered.associateWith(read)
            val lead = metas.entries.firstOrNull { it.value.source != TimeSource.MTIME }
                ?: metas.entries.first()
            group.map { f ->
                val at = lead.value.capturedAt
                val frame = FrameNumber.parse(f.file.name) ?: "0000"
                val dest = NameBuilder.directory(at) + "/" +
                    NameBuilder.fileName(at, frame, slug, f.file.extension)
                PlannedFile(f, dest, lead.value.source)
            }
        }.sortedBy { it.source.relativePath }
    }
}
