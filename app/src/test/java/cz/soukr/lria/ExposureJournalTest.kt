package cz.soukr.lria

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureJournalTest {
    private val batt = Conditions("batt", "21c4:0253", "idle")
    private val wireless = batt.copy(power = "wireless")
    private val rec = ExposureRecorder()

    /** Čte každých 16 s v intervalu [from]..[to] sekund. */
    private fun read(from: Int, to: Int, c: Conditions = batt, seen: Boolean = true) =
        (from..to step 16).flatMap { rec.ok(it * 1000L, it * 1000L, c, seen, null) }

    @Test fun failureKeepsTimeSinceAttach() {
        read(0, 160)
        val s = rec.failed(176_000, 176_000, batt, true, null).single()
        assertEquals(SegmentEnd.FAILED, s.end)
        assertEquals(160_000L, s.okMs)
        assertEquals(160_000L, s.runMs)
        assertTrue(s.exact)
        assertNull(rec.current())
    }

    @Test fun attachNotSeenOrGapMeansLowerBound() {
        read(0, 32, seen = false)
        assertFalse(rec.current()!!.exact)
        val r = ExposureRecorder()
        r.ok(0, 0, batt, true, null); r.ok(600_000, 600_000, batt, true, null)
        assertEquals(ExposureRecorder.MAX_GAP_MS, r.current()!!.okMs)
        assertFalse(r.current()!!.exact)
    }

    @Test fun deadReaderAtAppStartIsNotAnotherFailure() {
        assertTrue(rec.failed(1000, 1000, batt, attachSeen = false, powerChangedAt = null).isEmpty())
        assertEquals(1, rec.failed(1000, 1000, batt, attachSeen = true, powerChangedAt = null).size)
    }

    @Test fun powerChangeSplitsIntervalAtTheChange() {
        read(0, 32, wireless)
        val closed = rec.ok(48_000, 48_000, batt, true, powerChangedAt = 42_000).single()
        assertEquals(SegmentEnd.POWER_CHANGE, closed.end)
        assertEquals(42_000L, closed.okMs)
        assertEquals(6_000L, rec.current()!!.okMs)
        assertEquals(48_000L, rec.current()!!.runMs)
    }

    /** Událost z 21. 12. 23:05: chyba 10 s po sundání z bezdrátové nabíječky. */
    @Test fun failureRightAfterPowerChangeIsNotBlamedOnBattery() {
        read(0, 320, wireless)
        val s = rec.failed(336_000, 336_000, batt, true, powerChangedAt = 326_000)
        assertEquals(listOf(SegmentEnd.POWER_CHANGE, SegmentEnd.FAILED), s.map { it.end })
        assertEquals(10_000L, s[1].sincePowerMs)
        val t = ExposureReport.summary(s, ZoneOffset.UTC)
        assertTrue(t, t.contains("battery: 0 s monitored, 0 failures"))
        assertTrue(t, t.contains("failures within 30 s after a change: 1"))
    }

    @Test fun loadChangeContinuesRun() {
        read(0, 160)
        assertEquals(SegmentEnd.OTHER_CHANGE, rec.ok(176_000, 176_000, batt.copy(load = "import"), true, null).single().end)
        assertEquals(176_000L, rec.current()!!.runMs)
    }

    @Test fun restartKeepsTimeSinceAttach() {
        read(0, 160)
        rec.restart(999)
        assertEquals(0L, rec.current()!!.okMs)
        assertEquals(160_000L, rec.current()!!.runMs)
    }

    @Test fun lineRoundTripAndTornLineIgnored() {
        val s = Segment(1, 2, batt, SegmentEnd.FAILED, 3, false, 4)
        assertEquals(listOf(s), ExposureReport.parse(s.line() + s.copy(start = 9).line().dropLast(3) + "\ngarbage\n"))
        assertEquals(s.copy(sincePowerMs = null), Segment.parse(s.copy(sincePowerMs = null).line().trimEnd('\n')))
    }

    @Test fun summaryShowsUncertaintyAndConditions() {
        val h = 3_600_000L
        val t = ExposureReport.summary(listOf(
            Segment(0, 2 * h, batt, SegmentEnd.FAILED, 2 * h, true),
            Segment(10 * h, 2 * h, batt.copy(load = "import"), SegmentEnd.FAILED, 2 * h, false),
            Segment(20 * h, 9 * h, wireless, SegmentEnd.REMOVED, 9 * h, true),
        ), ZoneOffset.UTC)
        assertTrue(t, t.contains("battery: 4 h 00 min monitored, 2 failures, one per 2 h 00 min (95 %: 33 min"))
        assertTrue(t, t.contains("charger: 9 h 00 min monitored, 0 failures (95 %: less often than one per 3 h 00 min), longest stretch 9 h 00 min"))
        assertTrue(t, t.contains("· batt, reader 21c4:0253, import: 2 h 00 min monitored, 1 failure,"))
        assertTrue(t, t.contains("01-01 12:00 batt, import, after ≥ 2 h 00 min"))
        assertTrue(t, t.contains("removed: 1×"))
    }

    /** Tabulkové hodnoty (Garwood). */
    @Test fun poissonIntervalMatchesTables() {
        for ((n, lo, hi) in listOf(Triple(1, 0.0253, 5.572), Triple(3, 0.6187, 8.767), Triple(11, 5.491, 19.682))) {
            assertEquals(lo, ExposureReport.poissonInterval(n).first, 0.001)
            assertEquals(hi, ExposureReport.poissonInterval(n).second, 0.001)
        }
    }

    @Test fun testProgressCountsOnlyMatchingConditions() {
        val c = batt.copy(test = "T1")
        val list = listOf(
            Segment(0, 3_600_000, c, SegmentEnd.FAILED, 1, true),
            Segment(1, 600_000, c.copy(power = "AC"), SegmentEnd.FAILED, 1, true),
            Segment(2, 600_000, c, SegmentEnd.FAILED, 1, true, sincePowerMs = 5_000),
            Segment(3, 600_000, batt, SegmentEnd.FAILED, 1, true),
        )
        val p = ReaderTest.IDLE_BATTERY.progress(list)
        assertEquals(4_200_000L, p.okMs)
        assertEquals(1, p.failures)
        assertEquals(600_000L, p.otherMs)
        assertFalse(p.done)
        assertTrue(ReaderTest.IDLE_BATTERY.progress(list + list[0].copy(start = 9)).done)
    }

    /** Žádné podmínky nesmí patřit dvěma pokusům. */
    @Test fun testsDoNotOverlap() {
        for (p in listOf("batt", "AC", "USB", "wireless", "?")) for (r in listOf("a", "a@usb2", "a@usb3")) for (l in listOf("idle", "import", "idle, airplane", "import, airplane"))
            assertTrue("$p $r $l", ReaderTest.entries.count { it.matches(Conditions(p, r, l)) } <= 1)
        assertEquals(ReaderTest.entries.size, ReaderTest.entries.map { it.id }.toSet().size)
    }

    @Test fun dropCountsAsFailure() {
        val r = ExposureRecorder()
        r.ok(1_000, 1_000, batt, true, null)
        r.ok(17_000, 17_000, batt, true, null)
        val s = r.failed(20_000, 20_000, batt, true, null, SegmentEnd.DROPPED).single()
        assertEquals(SegmentEnd.DROPPED, s.end)
        assertEquals(s, Segment.parse(s.line().trimEnd('\n')))
        assertTrue(ExposureReport.countsAsFailure(s))
        assertTrue(ExposureReport.summary(listOf(s)).contains("1 failure,"))
        assertEquals(1, ReaderTest.USB2.progress(listOf(s.copy(cond = Conditions("batt", "14cd:1212@usb2", "idle", "T4")))).failures)
    }

    /** Zmizení čtečky stihne úsek uzavřít dřív, než se pozná, že se hned vrátila. */
    @Test fun dropAfterRemovedKeepsTimeSinceAttach() {
        val r = ExposureRecorder()
        r.ok(1_000, 1_000, batt, true, null)
        r.ok(17_000, 17_000, batt, true, null)
        r.removed()
        assertEquals(16_000L, r.failed(20_000, 20_000, batt, true, null, SegmentEnd.DROPPED).single().runMs)
    }

    @Test fun emptySummary() = assertTrue(ExposureReport.summary(emptyList()).startsWith("no data yet"))
}
