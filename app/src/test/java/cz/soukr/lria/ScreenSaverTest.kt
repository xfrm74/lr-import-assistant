package cz.soukr.lria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenSaverTest {
    private val running = ImportProgress(Phase.COPYING)
    private fun dimmed(idle: Long, p: ImportProgress?) = ScreenSaver.dimmed(idle, 0, p)

    @Test fun dimsOnlyAfterAMinuteOfARunningImport() {
        assertFalse(dimmed(ScreenSaver.IDLE_MS - 1, running))
        assertTrue(dimmed(ScreenSaver.IDLE_MS, running))
        assertFalse(dimmed(ScreenSaver.IDLE_MS, null))
        assertFalse(dimmed(ScreenSaver.IDLE_MS, ImportProgress(Phase.FINISHED)))
    }

    @Test fun staysBrightWhenTheUserIsNeeded() {
        val waiting = running.copy(waitUntil = 1)
        assertTrue(dimmed(ScreenSaver.IDLE_MS, waiting.copy(advice = RecoveryAdvice.RECONNECTING)))
        for (a in RecoveryAdvice.entries - RecoveryAdvice.RECONNECTING) assertFalse(dimmed(ScreenSaver.IDLE_MS, waiting.copy(advice = a)))
    }

    @Test fun greenCheckOnlyWhenSomethingWasSavedCleanly() {
        val ok = ImportResult(Outcome.DONE, "b", copied = 3, duplicates = 0, problems = 0, failed = 0, toCopy = 3)
        assertEquals(true, ScreenSaver.allSaved(ok))
        assertEquals(false, ScreenSaver.allSaved(ok.copy(copied = 0, duplicates = 3)))
        assertEquals(false, ScreenSaver.allSaved(ok.copy(damaged = 1)))
        assertEquals(false, ScreenSaver.allSaved(ok.copy(failed = 1)))
        assertEquals(false, ScreenSaver.allSaved(ok.copy(ignored = 1)))
        assertEquals(false, ScreenSaver.allSaved(ok.copy(outcome = Outcome.STOPPED)))
    }
}
