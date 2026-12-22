package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProbeLogicTest {
    @Test fun failureIsReportedOnceUntilRecovery() {
        val p = ProbeLogic()
        val r = listOf(ProbeResult.SKIPPED, ProbeResult.OK, ProbeResult.OK, ProbeResult.FAILED, ProbeResult.FAILED, ProbeResult.OK, ProbeResult.FAILED)
        assertEquals(
            listOf(ProbeChange.NONE, ProbeChange.FIRST_OK, ProbeChange.STILL_OK, ProbeChange.FAILED, ProbeChange.STILL_FAILED, ProbeChange.RECOVERED, ProbeChange.FAILED),
            r.map { p.step(it) },
        )
    }

    @Test fun pulledReaderIsNotAFailure() {
        val p = ProbeLogic()
        p.step(ProbeResult.OK)
        assertEquals(TickOutcome.IDLE, ProbeLogic.outcome(listOf(p.step(ProbeResult.GONE))))
    }

    @Test fun outcomeOfMoreCards() {
        assertEquals(TickOutcome.IDLE, ProbeLogic.outcome(emptyList()))
        assertEquals(TickOutcome.IDLE, ProbeLogic.outcome(listOf(ProbeChange.STILL_FAILED, ProbeChange.NONE)))
        assertEquals(TickOutcome.OK, ProbeLogic.outcome(listOf(ProbeChange.STILL_OK, ProbeChange.NONE)))
        assertEquals(TickOutcome.FAILED, ProbeLogic.outcome(listOf(ProbeChange.STILL_OK, ProbeChange.FAILED)))
    }

    @Test fun pausesAreReportedWithSleepAndNotTooOften() {
        val d = PauseDetector()
        assertNull(d.tick(0, 0))
        assertNull(d.tick(2_000, 2_000))
        assertEquals("monitor was paused 1×, 300 s in total (phone asleep 290 s); nothing was measured in that time", d.tick(302_000, 12_000))
        assertNull(d.tick(402_000, 14_000))
        assertNull(d.tick(502_000, 16_000))
        assertEquals("monitor was paused 3×, 700 s in total (phone asleep 694 s); nothing was measured in that time", d.tick(1_002_000, 18_000))
    }
}
