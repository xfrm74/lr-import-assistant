package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderEventsSinceTest {
    @Test fun formatsSinceAttach() {
        assertEquals("since attach unknown", ReaderEvents.formatSince(null))
        assertEquals("since attach 33 s", ReaderEvents.formatSince(33_400))
        assertEquals("since attach 3 min 29 s", ReaderEvents.formatSince(209_000))
    }
}
