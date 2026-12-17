package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportSpeedTest {
    private val mb = 1_048_576L

    @Test fun `copy and check speeds`() {
        val s = ImportSpeed().apply { add(100 * mb, 10_000, 5_000) }
        assertEquals("copy 10.0 MB/s, check 20.0 MB/s", s.describe())
        assertFalse(s.checkFromMemory)
    }

    @Test fun `a check served from memory is flagged`() {
        val s = ImportSpeed().apply { add(100 * mb, 10_000, 100) }
        assertTrue(s.checkFromMemory)
    }

    @Test fun `without a check only the copy speed is shown`() {
        assertEquals("copy 50.0 MB/s", ImportSpeed().apply { add(100 * mb, 2_000, null) }.describe())
    }
}
