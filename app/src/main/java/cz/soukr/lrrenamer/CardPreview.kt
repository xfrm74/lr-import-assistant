package cz.soukr.lrrenamer

/**
 * Náhled pro ladění. Soubory seskupí podle přípony (to je rychlé, nepotřebuje číst soubory)
 * a z každé skupiny přečte metadata jen u prvních a posledních několika, takže i karta s tisíci
 * snímky se zobrazí hned. Plné čtení všech souborů dělá až import.
 */
object CardPreview {
    fun build(
        scan: CardScan,
        samplesPerGroup: Int = 3,
        slugFor: (String?) -> String? = { null },
        read: (SourceFile) -> Metadata = { MetadataReader.read(it) },
    ): String {
        val groups = scan.files.groupBy { it.extension.lowercase() }.toSortedMap()
        return groups.entries.joinToString("\n\n") { (ext, files) ->
            val sample = (files.take(samplesPerGroup) + files.takeLast(samplesPerGroup)).distinct()
            val lines = sample.joinToString("\n") { f ->
                val m = read(f)
                val slug = slugFor(m.model) ?: Slug.normalize(m.model ?: ext) ?: "x"
                val frame = FrameNumber.parse(f.name) ?: "0000"
                val name = NameBuilder.fileName(m.capturedAt, frame, slug, f.extension)
                "  ${f.name} [${m.model ?: "bez modelu"}] → $name [${m.source}]"
            }
            ".${ext.uppercase()}: ${files.size} souborů\n$lines"
        }
    }
}
