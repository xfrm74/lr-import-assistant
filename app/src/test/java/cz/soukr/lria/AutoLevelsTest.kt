package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLevelsTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun mean(p: IntArray) = p.map { AutoLevels.luma(it) }.average()

    @Test fun darkImageGetsBrighter() {
        // Podexponovaný přechod: jas jen 5..60.
        val px = IntArray(1000) { val v = 5 + it * 55 / 999; rgb(v, v, v) }
        val before = mean(px)
        AutoLevels.equalize(px)
        assertTrue("před $before, po ${mean(px)}", mean(px) > before * 2)
        assertTrue(px.all { (it ushr 24) == 0xFF })
    }

    @Test fun orderOfBrightnessIsKept() {
        val px = IntArray(500) { val v = 10 + it % 50; rgb(v, v, v) }
        val lumaBefore = px.map { AutoLevels.luma(it) }
        AutoLevels.equalize(px)
        val after = px.map { AutoLevels.luma(it) }
        for (i in px.indices) for (j in px.indices step 37) {
            if (lumaBefore[i] < lumaBefore[j]) assertTrue(after[i] <= after[j])
        }
    }

    @Test fun flatImageAndEmptyAreUntouched() {
        val flat = IntArray(50) { rgb(20, 20, 20) }
        AutoLevels.equalize(flat)
        assertTrue(flat.all { it == rgb(20, 20, 20) })
        AutoLevels.equalize(IntArray(0))
    }

    @Test fun colourRatioStaysAndNoOverflow() {
        val px = IntArray(200) { if (it % 2 == 0) rgb(40, 20, 10) else rgb(4, 2, 1) }
        AutoLevels.equalize(px)
        val c = px[0]
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF
        assertTrue(r in 0..255 && r > 40)
        assertEquals(2.0, r.toDouble() / g, 0.2)
    }
}
