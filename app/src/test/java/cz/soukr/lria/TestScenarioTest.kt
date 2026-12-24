package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.CRC32C

class TestScenarioTest {
    private val data = ByteArray(5_300_000) { ((it * 31 + (it shr 9)) and 0xFF).toByte() }
    private val crc = CRC32C().also { it.update(data) }.value

    private fun source(content: ByteArray = data, change: (read: Int, bytes: ByteArray) -> Unit = { _, _ -> }) = object : FileSource {
        var reads = 0
        override fun openReader() = throw UnsupportedOperationException()
        override fun openStream() = ByteArrayInputStream(content.copyOf().also { change(++reads, it) })
    }

    private fun read(s: FileSource, reports: MutableList<String> = mutableListOf(), window: Int = 2, onBytes: (Long) -> Unit = {}) =
        ReadTwice(window).crc(s, data.size.toLong(), { false }, reports::add, onBytes)

    @Test fun readsEveryPartTwiceAndCountsItOnce() {
        val s = source()
        var bytes = 0L
        assertEquals(crc, read(s) { bytes += it })
        assertEquals(6, s.reads)   // 3 úseky po 2 MB, každý dvakrát
        assertEquals(data.size.toLong(), bytes)
        assertEquals(crc, read(source(), window = 16))
    }

    @Test fun wrongReadIsReportedInAnyWindow() {
        for (bad in 1..6) {
            val reports = mutableListOf<String>()
            // Vadná jsou jen čtení, která úsek na 4,5 MB opravdu čtou: 5. a 6. otevření.
            val result = read(source { read, b -> if (read == bad) b.fill(0, 4_500_000, 4_500_512) }, reports)
            assertEquals(crc, result)
            assertEquals(if (bad >= 5) 1 else 0, reports.size)
            if (bad >= 5) assertTrue(reports[0], "read ${bad - 4} of 3" in reports[0] && "offset 4500000..4500511" in reports[0])
        }
    }

    @Test fun badDataFails() {
        assertThrows(IOException::class.java) { read(source { read, b -> b[100] = (100 + read).toByte() }) }
        assertThrows(IOException::class.java) { read(source(data.copyOf().also { it.fill(0, 0, 4096) })) }
        assertThrows(IOException::class.java) { read(source(data.copyOf(5_000_000))) }
    }

    @Test fun retriesThenRecoversThenGivesUp() {
        var calls = 0
        var recoveries = 0
        val delays = listOf(0L, 0L)
        assertEquals(5, ReadTwice.withRetries(delays, 4, { recoveries++; true }) { if (++calls < 5) throw IOException("EIO") else calls })
        assertEquals(2, recoveries)
        calls = 0
        assertThrows(IOException::class.java) { ReadTwice.withRetries(delays, 4, { false }) { calls++; throw IOException("EIO") } }
        assertEquals(3, calls)
        calls = 0
        assertThrows(IOException::class.java) { ReadTwice.withRetries(delays, 4, { true }) { calls++; throw IOException("EIO") } }
        assertEquals(7, calls)
        calls = 0
        assertThrows(CancellationException::class.java) { ReadTwice.withRetries(delays, 4, { true }) { calls++; throw CancellationException() } }
        assertEquals(1, calls)
    }

    @Test fun breaksAndLossTimes() {
        val b = BreakPlan(everyBytes = 100, pauseMs = 10, afterMs = 1_000)
        assertFalse(b.due(99)); assertTrue(b.due(100))
        assertEquals(LossTime.READING, b.lossTime(5))
        b.ended(10_000, 130)
        assertFalse(b.due(229)); assertTrue(b.due(230))
        assertEquals(LossTime.AFTER_BREAK, b.lossTime(10_500))
        assertEquals(LossTime.READING, b.lossTime(11_000))
    }

    @Test fun lossWithoutReturnIsNeverOk() {
        val clean = TestSummary(1, 10, 1, 0, 0, 0, scenario = TestScenario.WITH_BREAKS)
        assertTrue(clean.ok)
        val lost = clean.copy(lossTimes = listOf(LossTime.IN_BREAK))
        assertFalse(lost.ok)
        assertTrue(lost.text(), "0 while reading, 1 during a break, 0 right after a break" in lost.text())
        assertFalse(lost.copy(files = 0).empty)
    }

    @Test fun continuousTestsCountForT2AndBreaksDoNot() {
        fun t2(s: TestScenario) = ReaderTest.IMPORT_BATTERY.matches(Conditions("batt", "21c4:0253@usb3", s.load))
        assertTrue(t2(TestScenario.READ_ONLY)); assertTrue(t2(TestScenario.FULL_COPY)); assertFalse(t2(TestScenario.WITH_BREAKS))
    }
}
