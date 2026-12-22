package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureStatsTest {
    @Test fun groupsSources() {
        assertEquals("battery", ExposureStats.group("batt"))
        assertEquals("charger", ExposureStats.group("AC"))
        assertEquals("charger", ExposureStats.group("wireless"))
        assertEquals("unknown", ExposureStats.group("?"))
    }

    @Test fun accumulatesTimeAndLongestRun() {
        val s = ExposureStats()
        s.tick("battery", 0)
        repeat(3) { s.tick("battery", 16_000) }
        assertEquals(48_000L, s.ms["battery"])
        assertEquals(48_000L, s.longest["battery"])
        assertEquals(48_000L, s.runMs)
    }

    @Test fun gapIsCapped() {
        val s = ExposureStats()
        s.tick("battery", 3_600_000)
        assertEquals(ExposureStats.MAX_GAP_MS, s.ms["battery"])
    }

    @Test fun changeOfSourceStartsNewRun() {
        val s = ExposureStats()
        s.tick("charger", 60_000); s.tick("charger", 60_000)
        s.tick("battery", 16_000)
        assertEquals("battery", s.runGroup)
        assertEquals(16_000L, s.runMs)
        assertEquals(120_000L, s.longest["charger"])
    }

    @Test fun failureRecordsRunAndResets() {
        val s = ExposureStats()
        s.tick("battery", 0); s.tick("battery", 90_000)
        s.failure("battery")
        assertEquals(1, s.failures["battery"])
        assertEquals(listOf("battery" to 90_000L), s.failureRuns.toList())
        assertEquals(null, s.runGroup)
    }

    @Test fun serializeRoundTrip() {
        val s = ExposureStats()
        s.tick("battery", 0); s.tick("battery", 100_000); s.failure("battery"); s.tick("charger", 60_000)
        val p = ExposureStats.parse(s.serialize())
        assertEquals(s.ms, p.ms)
        assertEquals(s.failures, p.failures)
        assertEquals(s.longest, p.longest)
        assertEquals(s.failureRuns, p.failureRuns)
    }

    @Test fun summaryText() {
        val s = ExposureStats()
        s.tick("battery", 0); repeat(30) { s.tick("battery", 120_000) }
        s.failure("battery")
        s.tick("charger", 0); s.tick("charger", 60_000)
        val t = s.summary()
        assertTrue(t, t.contains("battery: 1 h 00 min monitored, 1 failure (one per 1 h 00 min), longest run without failure 1 h 00 min"))
        assertTrue(t, t.contains("charger: 1 min monitored, 0 failures"))
        assertTrue(t, t.contains("current run: charger 1 min"))
        assertTrue(t, t.contains("battery 1 h 00 min"))
    }

    @Test fun emptySummary() = assertTrue(ExposureStats().summary().startsWith("no data yet"))

    @Test fun durations() {
        assertEquals("33 s", ExposureStats.duration(33_400))
        assertEquals("18 min", ExposureStats.duration(1_125_000))
        assertEquals("2 h 05 min", ExposureStats.duration(7_500_000))
    }
}
