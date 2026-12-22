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

    @Test fun recentIsNewestFirst() {
        val log = EventLog(tmp.root)
        listOf("a\n", "b\n", "c\n").forEach { log.append(it) }
        assertEquals(listOf("c", "b"), log.recent(2))
    }

    @Test fun rotationKeepsOlderLines() {
        val log = EventLog(tmp.root, maxBytes = 20)
        (1..5).forEach { log.append("line$it\n") }
        assertTrue(File(tmp.root, "reader-events.log.1").exists())
        assertEquals(listOf("line5", "line4", "line3", "line2", "line1"), log.recent(10))
    }

    @Test fun clearMovesEverythingToBackup() {
        val log = EventLog(tmp.root, maxBytes = 20)
        (1..5).forEach { log.append("line$it\n") }
        assertTrue(log.clear())
        assertEquals(emptyList<String>(), log.recent(10))
        val backup = File(tmp.root, "reader-events.log.cleared").readText()
        assertEquals("line1\nline2\nline3\nline4\nline5\n", backup)
        assertFalse(File(tmp.root, "reader-events.log.1").exists())
    }

    @Test fun clearOfEmptyLogKeepsOlderBackup() {
        val log = EventLog(tmp.root)
        log.append("x\n")
        log.clear()
        assertFalse(log.clear())
        assertEquals("x\n", File(tmp.root, "reader-events.log.cleared").readText())
    }
}
