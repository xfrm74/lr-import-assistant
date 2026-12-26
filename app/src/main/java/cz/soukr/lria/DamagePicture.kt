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

        /** Jas, který se ukáže jako bílý: 99. percentil zelené z řídkého vzorku, ať mají všechny výřezy stejný jas. */
        fun white(raw: DamageCheck.Raw): Float {
            val p = raw.pixels
            val sample = IntArray(p.size / 997) { (p[it * 997].toInt() and 0xFFFF) - 512 }.also { it.sort() }
            return if (sample.isEmpty()) 64f else sample[sample.size * 99 / 100].coerceAtLeast(64).toFloat()
        }

        /**
         * Výřez [w]×[h] pixelů senzoru od ([left], [top]), zmenšený [step]krát ([step] 1 = plné rozlišení, barvy se
         * dopočítají ze sousedů; jinak sudý a jeden bod je jedna čtveřice RGGB). Nálezy v [findings] se orámují.
         */
        fun region(
            raw: DamageCheck.Raw, left: Int, top: Int, w: Int, h: Int, step: Int, white: Float,
            findings: List<DamageCheck.Finding> = emptyList(),
        ): DamagePicture {
            val picture = if (step == 1) full(raw, left, top, w, h, white)
            else render(raw, left, top, w / step, h / step, step, white)
            findings.forEach { picture.mark(it, raw.width, left, top, step, 8) }
            return picture
        }

        private fun tone(v: Float, white: Float) = (sqrt((v / white).coerceIn(0f, 1f)) * 255).toInt()

        private fun full(raw: DamageCheck.Raw, left: Int, top: Int, w: Int, h: Int, white: Float): DamagePicture {
            val p = raw.pixels
            val width = raw.width
            val height = p.size / width
            fun at(x: Int, y: Int): Float {
                val cx = if (x < 0) 1 else if (x >= width) width - 2 else x
                val cy = if (y < 0) 1 else if (y >= height) height - 2 else y
                return ((p[cy * width + cx].toInt() and 0xFFFF) - 512).coerceAtLeast(0).toFloat()
            }
            val argb = IntArray(w * h)
            for (j in 0 until h) for (i in 0 until w) {
                val x = left + i
                val y = top + j
                val here = at(x, y)
                val sides = (at(x - 1, y) + at(x + 1, y)) / 2
                val updown = (at(x, y - 1) + at(x, y + 1)) / 2
                val cross = (sides + updown) / 2
                val corners = (at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1)) / 4
                val evenX = x % 2 == 0
                val evenY = y % 2 == 0
                val r = if (evenY && evenX) here else if (evenY) sides else if (evenX) updown else corners
                val g = if (evenX == evenY) cross else here
                val b = if (!evenY && !evenX) here else if (!evenY) sides else if (!evenX) updown else corners
                argb[j * w + i] = (0xFF shl 24) or (tone(r * 2.2f, white) shl 16) or (tone(g, white) shl 8) or tone(b * 1.6f, white)
            }
            return DamagePicture(w, h, argb)
        }

        private fun render(raw: DamageCheck.Raw, left: Int, top: Int, w: Int, h: Int, step: Int, fixedWhite: Float? = null): DamagePicture {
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
            val white = fixedWhite ?: FloatArray(w * h) { rgb[it * 3 + 1] }.also { it.sort() }[w * h * 99 / 100].coerceAtLeast(64f)
            val argb = IntArray(w * h) {
                (0xFF shl 24) or (tone(rgb[it * 3], white) shl 16) or (tone(rgb[it * 3 + 1], white) shl 8) or tone(rgb[it * 3 + 2], white)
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
