package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDateTime

/** Parsery čtou nedůvěryhodné soubory z karty: podvržené velikosti a počty nesmí zdržet ani shodit appku. */
class VideoReaderHardeningTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun box(type: String, payload: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray()).put(payload).array()

    private fun movFile(vararg parts: ByteArray): File =
        tmp.newFile().also { f -> f.writeBytes(parts.fold(ByteArray(0)) { a, b -> a + b }) }

    private fun mvhdV1(seconds: Long): ByteArray {
        val payload = ByteBuffer.allocate(12).put(1).put(byteArrayOf(0, 0, 0)).putLong(seconds).array()
        return box("moov", box("mvhd", payload))
    }

    @Test fun boxWithAbsurdExtendedSizeDoesNotOverflowOrThrow() {
        // size == 1 → 64bitová velikost 0x7FFFFFFFFFFFFFF0
        val huge = ByteBuffer.allocate(16).putInt(1).put("free".toByteArray()).putLong(0x7FFFFFFFFFFFFFF0L).array()
        val f = movFile(box("ftyp", ByteArray(4)), huge, mvhdV1(3_000_000_000L))
        assertNull(VideoReader.creationTime(LocalFileSource(f), "mov"))
    }

    @Test fun tensOfThousandsOfTinyBoxesAreCappedInsteadOfStallingTheReader() {
        val out = ByteArrayOutputStream()
        out.write(box("ftyp", ByteArray(4)))
        repeat(30_000) { out.write(box("free")) }
        out.write(mvhdV1(3_000_000_000L))
        val f = tmp.newFile().also { it.writeBytes(out.toByteArray()) }
        val start = System.nanoTime()
        assertNull(VideoReader.creationTime(LocalFileSource(f), "mov"))   // moov leží za limitem boxů
        assertEquals(true, (System.nanoTime() - start) < 2_000_000_000L)
    }

    @Test fun implausibleCreationDatesAreRejected() {
        assertNull(VideoReader.creationTime(LocalFileSource(movFile(mvhdV1(4_000_000_000_000L))), "mov"))   // daleko za rokem 2100
        assertNull(VideoReader.creationTime(LocalFileSource(movFile(mvhdV1(1L))), "mov"))                    // 1904
    }

    @Test fun normalDateStillWorks() {
        val secs = java.time.Duration.between(LocalDateTime.of(1904, 1, 1, 0, 0), LocalDateTime.of(2026, 9, 1, 10, 30, 58)).seconds
        assertEquals(LocalDateTime.of(2026, 9, 1, 10, 30, 58), VideoReader.creationTime(LocalFileSource(movFile(mvhdV1(secs))), "mov"))
    }

    @Test fun veryLongModelFromSidecarIsTruncated() {
        val mov = movFile(box("ftyp", ByteArray(4)))
        val xml = tmp.newFile("C0001M01.XML").also { it.writeText("""<D modelName="${"X".repeat(5000)}" manufacturer="Sony"/>""") }
        val id = VideoReader.identity(LocalFileSource(mov), "mp4", LocalFileSource(xml))
        assertEquals(64, id.model!!.length)
    }
}
