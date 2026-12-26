package cz.soukr.lria

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.CRC32C

class CardVerifyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val data = ByteArray(3_000_000) { ((it * 31 + (it shr 9)) and 0xFF).toByte() }
    private val crc = CRC32C().also { it.update(data) }.value

    /** Každé otevření vrátí obsah upravený podle pořadí čtení. */
    private fun source(change: (read: Int, bytes: ByteArray) -> Unit) = object : FileSource {
        var reads = 0
        override fun openReader() = throw UnsupportedOperationException()
        override fun openStream() = ByteArrayInputStream(data.copyOf().also { change(++reads, it) })
    }

    private fun copyWith(damage: (ByteArray) -> Unit) = tmp.newFile().apply { writeBytes(data.copyOf().also(damage)) }

    @Test fun badCopyIsRepaired() {
        val copy = copyWith { it.fill(0, 2_000_000, 2_000_512) }
        val reports = mutableListOf<String>()
        assertEquals(crc, CardVerify.verify(source { _, _ -> }, copy, { false }, reports::add))
        assertArrayEquals(data, copy.readBytes())
        assertEquals(1, reports.size)
        assertTrue(reports[0], "read 1 of 6" in reports[0] && "offset 2000000..2000511" in reports[0])
    }

    @Test fun badSecondReadLeavesTheCopy() {
        val copy = copyWith {}
        val reports = mutableListOf<String>()
        val source = source { read, bytes -> if (read == 1) bytes[100] = 1 }
        assertEquals(crc, CardVerify.verify(source, copy, { false }, reports::add))
        assertArrayEquals(data, copy.readBytes())
        assertTrue(reports.single(), "read 2 of 6" in reports.single())
    }

    @Test fun healthyFileIsReadOnceMore() {
        val source = source { _, _ -> }
        assertEquals(crc, CardVerify.verify(source, copyWith {}, { false }) {})
        assertEquals(1, source.reads)
    }

    @Test fun differingFileGetsAllPasses() {
        val source = source { _, _ -> }
        CardVerify.verify(source, copyWith { it[100] = 1 }, { false }) {}
        // Kontrolní čtení, čtyři čtení úseku do shody pěti a tři další průchody celým souborem.
        assertEquals(1 + 4 + 3, source.reads)
    }

    @Test fun differentEveryTimeFails() {
        val source = source { read, bytes -> bytes[100] = (100 + read).toByte() }
        assertThrows(IOException::class.java) { CardVerify.verify(source, copyWith {}, { false }) {} }
    }

    @Test fun shiftedDataIsRecognised() {
        val bad = data.copyOf().also { data.copyInto(it, 512, 0, 512) }
        assertTrue(CardVerify.describe(0, data.copyOf(4096), bad.copyOf(4096)).contains("looks like data from offset 0"))
    }
}
