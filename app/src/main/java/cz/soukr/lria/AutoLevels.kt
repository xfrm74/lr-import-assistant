package cz.soukr.lria

/**
 * Automatické vyvážení jasu náhledu (vyrovnání histogramu jasu), ať je na podexponovaných snímcích
 * vidět, co na nich je. Jen pro zobrazení: soubor ani vložená miniatura se nemění.
 *
 * Vyrovnává se jas, ne každý kanál zvlášť (barvy se tak nerozjedou): pixel se vynásobí poměrem
 * nového a původního jasu. Výsledek se smíchá s originálem ([STRENGTH]) a zesílení je omezené
 * ([MAX_GAIN]), ať se šum ve tmě nenafoukne do fleku.
 */
internal object AutoLevels {
    private const val STRENGTH = 0.85f
    private const val MAX_GAIN = 8f

    /** Upraví [pixels] (ARGB, jak je dává `Bitmap.getPixels`) na místě. */
    fun equalize(pixels: IntArray) {
        if (pixels.isEmpty()) return
        val luma = IntArray(pixels.size) { luma(pixels[it]) }
        val hist = IntArray(256)
        luma.forEach { hist[it]++ }
        // Kumulativní histogram, počátek posunutý na první obsazenou hladinu (nejtmavší = 0).
        val cdf = IntArray(256)
        var sum = 0
        for (i in 0..255) { sum += hist[i]; cdf[i] = sum }
        val cdfMin = cdf.first { it > 0 }
        val denom = pixels.size - cdfMin
        if (denom <= 0) return // jednobarevný obrázek
        val map = FloatArray(256) { i ->
            val eq = (cdf[i] - cdfMin).coerceAtLeast(0).toFloat() / denom * 255f
            i + STRENGTH * (eq - i)
        }
        for (k in pixels.indices) {
            val y = luma[k]
            if (y == 0) continue
            val p = pixels[k]
            // Zesílení se omezí tak, aby žádný kanál nepřetekl přes 255 (jinak by se zkreslil odstín).
            val peak = maxOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
            val gain = (map[y] / y).coerceIn(0f, MAX_GAIN).coerceAtMost(255f / peak)
            val r = (((p shr 16) and 0xFF) * gain + 0.5f).toInt().coerceAtMost(255)
            val g = (((p shr 8) and 0xFF) * gain + 0.5f).toInt().coerceAtMost(255)
            val b = ((p and 0xFF) * gain + 0.5f).toInt().coerceAtMost(255)
            pixels[k] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }

    fun luma(p: Int): Int = ((((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000)
}
