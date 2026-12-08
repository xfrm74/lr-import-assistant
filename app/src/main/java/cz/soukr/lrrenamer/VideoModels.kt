package cz.soukr.lrrenamer

/**
 * Videa nemají vždy model v souboru (Canon AVI, Sony MP4 bez sidecaru). Model se pak odvodí
 * ze značky: pokud je mezi fotkami na kartě od téže značky právě jeden model, patří video jemu.
 * Jinak dostane zástupný model „<značka> (video)", na který se uživatel zeptá a odpověď se pamatuje.
 */
object VideoModels {
    fun brand(make: String?): String? {
        val m = make?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            "sony" in m -> "sony"
            "nikon" in m -> "nikon"
            "fuji" in m -> "fuji"
            "canon" in m -> "canon"
            else -> m.substringBefore(' ')
        }
    }

    /** Fotka bez modelu v EXIF (např. upravený JPG): slug se zadá jednou a pamatuje se. */
    const val NO_MODEL = "(bez modelu)"

    fun placeholder(make: String?) = "${make?.trim()?.takeIf { it.isNotEmpty() } ?: "neznámá značka"} (video)"

    fun resolve(metas: Map<SourceFile, Metadata>): Map<SourceFile, Metadata> {
        val modelsByBrand: Map<String, Set<String>> = metas.entries
            .filter { !Media.isVideo(it.key.extension) }
            .mapNotNull { (_, m) ->
                val b = brand(m.make)
                if (b != null && m.model != null) b to m.model else null
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

        return metas.mapValues { (f, m) ->
            if (m.model != null || m.readError != null) m
            else if (!Media.isVideo(f.extension)) m.copy(model = NO_MODEL)
            else {
                // Sony XAVC S videa leží vždy v PRIVATE/M4ROOT.
                val make = m.make ?: if (f.relativePath.startsWith("PRIVATE/M4ROOT/", ignoreCase = true)) "Sony" else null
                val candidates = brand(make)?.let { modelsByBrand[it] }.orEmpty()
                val model = if (candidates.size == 1) candidates.single() else placeholder(make)
                m.copy(model = model, make = make)
            }
        }
    }
}
