package cz.soukr.lria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportResultTest {
    private fun result(outcome: Outcome = Outcome.DONE, failed: Int = 0) = ImportResult(outcome, "b", 5, 0, 0, failed, 5)

    @Test fun onlyCleanResultsLeaveByThemselves() {
        assertFalse(result().needsAttention)
        assertFalse(result(Outcome.STOPPED).needsAttention)
        assertTrue(result(Outcome.CARD_PROBLEM).needsAttention)
        assertTrue(result(failed = 1).needsAttention)
        assertTrue(result().copy(badReads = 1).needsAttention)
        assertTrue(result().copy(ignored = 2).needsAttention)
        assertTrue(result().copy(piProblem = "x").needsAttention)
    }

    @Test fun testWithBadReadsStays() {
        assertTrue(result(Outcome.STOPPED).copy(test = TestSummary(1, 10, 1, 0, 0, 2)).needsAttention)
        assertFalse(result(Outcome.STOPPED).copy(test = TestSummary(1, 10, 1, 0, 0, 0)).needsAttention)
        // Výpadek, který appka sama opravila, je pořád nález testu.
        assertTrue(result(Outcome.STOPPED).copy(test = TestSummary(1, 10, 1, 0, 0, 0, losses = 1)).needsAttention)
        assertFalse(result(Outcome.STOPPED).copy(test = TestSummary(0, 0, 0, 0, 0, 0)).needsAttention)
    }
}
