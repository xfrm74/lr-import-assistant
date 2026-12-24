package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryPlanTest {
    private val ok = RecoveryState(readers = 1, access = true, mounted = true, otherVolumes = false, locked = false)

    private fun RecoveryPlan.at(now: Long, s: RecoveryState = ok) = next(now, s).let { it.step to it.advice }

    @Test fun firstDriverThenPortResetThenUser() {
        val p = RecoveryPlan()
        val steps = (0L..200_000L step 1_000).map { p.next(it, ok) }
        assertEquals(
            listOf(RecoveryStep.REPLUG, RecoveryStep.RESET, RecoveryStep.RESET, RecoveryStep.RESET),
            steps.map { it.step }.filter { it != RecoveryStep.WAIT },
        )
        assertEquals(RecoveryAdvice.REPLUG, steps.last().advice)
    }

    @Test fun waitsForTheCardAfterEachStep() {
        val p = RecoveryPlan()
        p.at(0)
        p.stepDone(20_000)   // krok sám trval 20 s
        assertEquals(RecoveryStep.WAIT to RecoveryAdvice.RECONNECTING, p.at(30_000, ok.copy(mounted = false)))
        assertEquals(RecoveryStep.RESET to RecoveryAdvice.RECONNECTING, p.at(36_000))
    }

    @Test fun lockedPhoneIsNotReconnectedAgainAndAgain() {
        val p = RecoveryPlan()
        assertEquals(RecoveryStep.REPLUG, p.at(0, ok.copy(locked = true)).first)
        val gone = ok.copy(locked = true, mounted = false)
        for (t in 3_000L..600_000L step 3_000) assertEquals(RecoveryStep.WAIT to RecoveryAdvice.UNLOCK, p.at(t, gone))
        // Po odemčení má Android čas kartu připojit, teprve pak se zkouší dál.
        assertEquals(RecoveryStep.WAIT to RecoveryAdvice.RECONNECTING, p.at(603_000, ok.copy(mounted = false)))
        assertEquals(RecoveryStep.RESET, p.at(630_000, ok.copy(mounted = false)).first)
    }

    @Test fun neverTouchesTheReaderWhenItMustNot() {
        for (s in listOf(ok.copy(readers = 0), ok.copy(readers = 2), ok.copy(otherVolumes = true)))
            assertEquals(RecoveryStep.WAIT to RecoveryAdvice.REPLUG, RecoveryPlan().at(0, s))
        assertEquals(RecoveryStep.WAIT to RecoveryAdvice.ALLOW_ACCESS, RecoveryPlan().at(0, ok.copy(access = false)))
        assertEquals(RecoveryStep.WAIT to RecoveryAdvice.REPLUG, RecoveryPlan(enabled = false).at(0))
    }

    @Test fun readerMayDisappearShortlyAfterReset() {
        val p = RecoveryPlan()
        p.at(0)
        assertEquals(RecoveryAdvice.RECONNECTING, p.at(3_000, ok.copy(readers = 0, access = false, mounted = false)).second)
        assertEquals(RecoveryAdvice.REPLUG, p.at(60_000, ok.copy(readers = 0, access = false, mounted = false)).second)
    }

    @Test fun accessGrantedLaterStartsTheRepair() {
        val p = RecoveryPlan()
        p.at(0, ok.copy(access = false))
        assertEquals(RecoveryStep.REPLUG, p.at(3_000).first)
    }

    @Test fun limitStopsEndlessRepairs() {
        val l = RecoveryLimit(max = 2, windowMs = 1_000)
        assertTrue(l.allow(0)); assertTrue(l.allow(10)); assertFalse(l.allow(20))
        assertTrue(l.allow(1_005))
    }
}
