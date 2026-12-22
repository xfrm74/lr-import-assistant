package cz.soukr.lria

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureRecordTest {
    @Test fun appendsToFile() {
        val f = File.createTempFile("failrec", ".txt")
        FailureRecord.appendTo(f, "=== failure record a ===\n")
        FailureRecord.appendTo(f, "line\n")
        assertEquals("=== failure record a ===\nline\n", f.readText())
        f.delete()
    }

    @Test fun trimKeepsWholeRecord() {
        val all = "=== failure record old ===\n" + "x".repeat(50) + "\n=== failure record new ===\nline\n"
        val t = FailureRecord.trim(all, 40)
        assertTrue(t, t.startsWith("=== failure record new"))
    }

    @Test fun trimWithoutHeaderKeepsTail() {
        assertEquals("cde", FailureRecord.trim("abcde", 3))
    }
}
