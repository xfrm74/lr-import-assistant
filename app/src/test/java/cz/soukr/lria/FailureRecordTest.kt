package cz.soukr.lria

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FailureRecordTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun appendsAndTrimsToWholeRecords() {
        val f = File(tmp.root, "r.txt")
        repeat(20) { FailureRecord.appendTo(f, "=== failure record $it ===\nline $it\n", max = 200) }
        val t = f.readText()
        assertTrue(t, t.startsWith("=== failure record ") && t.endsWith("line 19\n") && t.length <= 200)
    }

    @Test fun trimWithoutHeaderKeepsTail() = assertEquals("cde", FailureRecord.trim("abcde", 3))
}
