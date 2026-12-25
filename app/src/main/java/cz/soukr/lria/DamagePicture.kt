package cz.soukr.lria

import kotlin.math.sqrt

/**
 * Náhled podezřelého místa kreslený přímo ze senzorových dat (vestavěný JPEG v ARW by poškození neukázal).
 * Barvy jsou jen přibližné. Bez Androidu, aby šlo testovat.
 */
class DamagePicture(val width: Int, val height: Int, val argb: IntArray) {
    companion object {
        private const val RED = 0xFFFF2020.toInt()
        private const val CROP_W = 1536
        private const val CROP_H = 768

        /** Celý snímek zmenšený, nálezy v červených rámečcích. */
        fun overview(raw: DamageCheck.Raw, findings: List<DamageCheck.Finding>): DamagePicture {
            val height = raw.pixels.size / raw.width
            val step = ((raw.width + 799) / 800).coerceAtLeast(1) * 2
            return render(raw, 0, 0, raw.width / step, height / step, step).also { p ->
                findings.forEach { f -> p.mark(f, raw.width, 0, 0, step, 3) }
            }
        }

        /** Výřez kolem prvního nálezu v polovičním rozlišení; rámečky mají odstup, ať data nezakrývají. */
        fun detail(raw: DamageCheck.Raw, findings: List<DamageCheck.Finding>): DamagePicture {
            val height = raw.pixels.size / raw.width
            val first = findings.first()
            val w = minOf(CROP_W, raw.width)
            val h = minOf(CROP_H, height)
            val left = (first.pixel % raw.width + first.length / 2 - w / 2).coerceIn(0, raw.width - w) / 2 * 2
            val top = (first.pixel / raw.width - h / 2).coerceIn(0, height - h) / 2 * 2
            return render(raw, left, top, w / 2, h / 2, 2).also { p ->
                findings.forEach { f -> p.mark(f, raw.width, left, top, 2, 6) }
            }
        }

        private fun render(raw: DamageCheck.Raw, left: Int, top: Int, w: Int, h: Int, step: Int): DamagePicture {
            val p = raw.pixels
            val width = raw.width
            fun at(i: Int) = ((p[i].toInt() and 0xFFFF) - 512).coerceAtLeast(0).toFloat()
            val rgb = FloatArray(w * h * 3)
            for (y in 0 until h) for (x in 0 until w) {
                // Čtveřice senzoru RGGB dá jeden barevný bod.
                val i = (top + y * step) * width + left + x * step
                val o = (y * w + x) * 3
                rgb[o] = at(i) * 2.2f
                rgb[o + 1] = (at(i + 1) + at(i + width)) / 2
                rgb[o + 2] = at(i + width + 1) * 1.6f
            }
            // Jas podle 99. percentilu zelené, ať je něco vidět i na nočních záběrech.
            val greens = FloatArray(w * h) { rgb[it * 3 + 1] }.also { it.sort() }
            val white = greens[greens.size * 99 / 100].coerceAtLeast(64f)
            fun tone(v: Float) = (sqrt((v / white).coerceIn(0f, 1f)) * 255).toInt()
            val argb = IntArray(w * h) {
                (0xFF shl 24) or (tone(rgb[it * 3]) shl 16) or (tone(rgb[it * 3 + 1]) shl 8) or tone(rgb[it * 3 + 2])
            }
            return DamagePicture(w, h, argb)
        }
    }

    /** Rámeček kolem nálezu; [margin] = odstup ve výstupních bodech. */
    private fun mark(f: DamageCheck.Finding, rawWidth: Int, left: Int, top: Int, step: Int, margin: Int) {
        val row = f.pixel / rawWidth
        val column = f.pixel % rawWidth
        val rows = (column + f.length - 1) / rawWidth
        val from = if (rows > 0) 0 else column
        val to = if (rows > 0) rawWidth else column + f.length
        val x0 = Math.floorDiv(from - left, step) - margin
        val x1 = Math.floorDiv(to - left, step) + margin
        val y0 = Math.floorDiv(row - top, step) - margin
        val y1 = Math.floorDiv(row + rows - top, step) + margin
        fun set(x: Int, y: Int) { if (x in 0 until width && y in 0 until height) argb[y * width + x] = RED }
        for (x in x0..x1) { set(x, y0); set(x, y1) }
        for (y in y0..y1) { set(x0, y); set(x1, y) }
    }
}
