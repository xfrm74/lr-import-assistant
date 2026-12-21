package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerTrailTest {
    private fun s(t: Long, plugged: Int, ma: Long, mv: Int = 3700) = PowerTrail.Sample(t, plugged, ma * 1000, mv, true, false, 30f)

    @Test fun keepsOnlyCapacity() {
        val p = PowerTrail(3)
        for (i in 0L..5L) p.add(s(i * 2000, 0, -500))
        assertEquals(3, p.snapshot().size)
        assertEquals(6000L, p.snapshot().first().at)
    }

    @Test fun formatsSummaryAndSamples() {
        val list = listOf(s(0, 4, 700), s(2000, 0, -900, 3650))
        val lines = PowerTrail.format(list, 4000)
        assertEquals(3, lines.size)
        assertTrue(lines[0], lines[0].contains("source wireless→batt"))
        assertTrue(lines[0], lines[0].contains("-900..700 mA"))
        assertTrue(lines[2], lines[2].contains("-2 s") && lines[2].contains("pwr=batt"))
    }

    @Test fun emptyList() {
        assertEquals(listOf("power trail: no samples"), PowerTrail.format(listOf<PowerTrail.Sample>(), 0L))
    }
}
