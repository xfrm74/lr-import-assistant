package cz.soukr.lrrenamer

/**
 * Náhled pro ladění: soubory seskupí podle modelu z EXIF a ke každému modelu ukáže
 * první soubory s názvem, který by dostaly. Slug je zatím jen zjednodušený model.
 */
object CardPreview {
    const val NO_MODEL = "(bez modelu, např. video)"

    fun build(
        scan: CardScan,
        samplesPerModel: Int = 3,
        read: (SourceFile) -> Metadata = { MetadataReader.read(it) },
    ): String {
        val byModel = scan.files
            .map { it to read(it) }
            .groupBy { it.second.model ?: NO_MODEL }
            .toSortedMap()
        return byModel.entries.joinToString("\n\n") { (model, items) ->
            val slug = Slug.normalize(model) ?: "x"
            val lines = items.take(samplesPerModel).joinToString("\n") { (f, m) ->
                val frame = FrameNumber.parse(f.file.name) ?: "0000"
                val name = NameBuilder.directory(m.capturedAt) + "/" +
                    NameBuilder.fileName(m.capturedAt, frame, slug, f.file.extension)
                "  ${f.file.name} → $name [${m.source}]"
            }
            "$model: ${items.size} souborů\n$lines"
        }
    }
}
