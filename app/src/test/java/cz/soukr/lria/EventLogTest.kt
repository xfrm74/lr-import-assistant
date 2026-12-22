package cz.soukr.lria

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventLogTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun log(max: Long = 20) = EventLog(tmp.root, maxBytes = max, maxPending = 3)
    private fun EventLog.lines(r: IntRange) = r.forEach { append("line$it\n") }
    private fun expected(r: IntRange) = r.map { "line$it" }.reversed()

    @Test fun recentGoesAcrossRotatedFiles() {
        val l = log()
        l.lines(1..12)
        assertEquals(expected(1..12), l.recent(100))
        assertEquals(expected(8..12), l.recent(5))
    }

    @Test fun rotationDropsOnlyTheOldest() {
        val l = log()
        l.lines(1..40)
        val r = l.recent(100)
        assertEquals("line40", r.first())
        assertEquals(expected((41 - r.size)..40), r)
        assertTrue("${r.size}", r.size in 10..12)   // čtyři soubory po třech řádcích
    }

    @Test fun repeatedClearLosesNothing() {
        val l = log(1000)
        l.lines(1..3); assertTrue(l.clear())
        assertEquals(emptyList<String>(), l.recent(10))
        l.lines(4..5); assertTrue(l.clear())
        l.lines(6..7)
        assertTrue(l.undoClear())
        assertEquals(expected(1..7), l.recent(10))
        assertFalse(l.canUndo())
    }

    @Test fun undoWithRotatedFilesKeepsOrder() {
        val l = log()
        l.lines(1..6); l.clear(); l.lines(7..12); l.undoClear()
        assertEquals(expected(1..12), l.recent(100))
    }

    @Test fun unwritableLinesWaitAndLossIsReported() {
        val l = log(1_000_000)
        val blocker = File(tmp.root, "reader-events.log")
        blocker.mkdir()
        (1..5).forEach { assertFalse(l.append("line$it\n")) }
        assertEquals(expected(3..5), l.recent(10))
        blocker.delete()
        assertTrue(l.append("line6\n"))
        val r = l.recent(10)
        assertEquals(expected(4..6), r.take(3))
        assertTrue(r[3], r[3].startsWith("(3 older lines"))
    }

    @Test fun backupFromOlderVersionCanBeRestored() {
        File(tmp.root, "reader-events.log.old").writeText("line1\n")
        val l = log()
        assertTrue(l.undoClear())
        assertEquals(listOf("line1"), l.recent(5))
    }
}
