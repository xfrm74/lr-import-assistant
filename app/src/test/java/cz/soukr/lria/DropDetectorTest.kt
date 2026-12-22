package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DropDetectorTest {
    private val a = mapOf("/dev/bus/usb/001/004" to "14cd:1212")
    private val b = mapOf("/dev/bus/usb/001/007" to "14cd:1212")

    @Test fun swapBetweenTwoPolls() {
        val d = DropDetector()
        assertNull(d.tick(0, a))
        assertNull(d.tick(2_000, a))
        assertEquals(2_000L, d.tick(4_000, b))
        assertNull(d.tick(6_000, b))
    }

    @Test fun missingForOnePoll() {
        val d = DropDetector()
        d.tick(0, a)
        assertNull(d.tick(2_000, emptyMap()))
        assertEquals(4_000L, d.tick(4_000, b))
    }

    /** 22. 12. 2026 18:25:18: odpojení a návrat po 2 s, v seznamu zařízení ale chyběla dvě kola. */
    @Test fun missingForTwoPolls() {
        val d = DropDetector()
        d.tick(0, a)
        d.tick(2_000, emptyMap()); d.tick(4_000, emptyMap())
        assertEquals(6_000L, d.tick(6_000, b))
    }

    @Test fun replugByHandOrAnotherReaderIsNotADrop() {
        val d = DropDetector()
        d.tick(0, a)
        d.tick(2_000, emptyMap()); d.tick(4_000, emptyMap()); d.tick(6_000, emptyMap())
        assertNull(d.tick(8_000, b))
        assertNull(d.tick(10_000, mapOf("/dev/bus/usb/002/002" to "21c4:0253")))
    }
}
