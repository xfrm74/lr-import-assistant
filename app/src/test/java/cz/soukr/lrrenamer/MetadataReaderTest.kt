package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime

class MetadataReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val at = LocalDateTime.of(2021, 10, 16, 11, 49, 41)

    /** Minimální TIFF: IFD0 {Model, ExifIFD ptr} + ExifIFD {DateTimeOriginal}. */
    private fun tiff(little: Boolean, model: String, date: String): ByteArray {
        val order = if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.allocate(512).order(order)
        val modelBytes = (model + "\u0000").toByteArray()
        val dateBytes = (date + "\u0000").toByteArray()
        buf.put(if (little) "II".toByteArray() else "MM".toByteArray())
        buf.putShort(42); buf.putInt(8)
        // IFD0 @8: 2 záznamy
        buf.position(8); buf.putShort(2)
        val modelOff = 8 + 2 + 2 * 12 + 4            // za IFD0
        val exifIfdOff = modelOff + modelBytes.size
        buf.putShort(0x0110); buf.putShort(2); buf.putInt(modelBytes.size); buf.putInt(modelOff)
        buf.putShort(0x8769.toShort()); buf.putShort(4); buf.putInt(1); buf.putInt(exifIfdOff)
        buf.putInt(0)
        buf.put(modelBytes)
        // ExifIFD: 1 záznam
        val dateOff = exifIfdOff + 2 + 12 + 4
        buf.putShort(1)
        buf.putShort(0x9003.toShort()); buf.putShort(2); buf.putInt(dateBytes.size); buf.putInt(dateOff)
        buf.putInt(0)
        buf.put(dateBytes)
        return buf.array().copyOf(buf.position())
    }

    private fun jpegWith(tiff: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        val seg = "Exif\u0000\u0000".toByteArray() + tiff
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
        out.write(ByteBuffer.allocate(2).putShort((seg.size + 2).toShort()).array())
        out.write(seg)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun file(name: String, bytes: ByteArray): File =
        tmp.newFile(name).also { it.writeBytes(bytes) }

    private fun source(f: File) = SourceFile(f.name, f.length(), 0L, LocalFileSource(f))

    @Test fun tiffRawLittleEndian() {
        val f = file("a.arw", tiff(true, "ILCE-7CM2", "2021:10:16 11:49:41"))
        val e = ExifReader.read(f)!!
        assertEquals(at, e.dateTimeOriginal)
        assertEquals("ILCE-7CM2", e.model)
    }

    @Test fun tiffRawBigEndian() {
        val f = file("a.nef", tiff(false, "NIKON D90", "2021:10:16 11:49:41"))
        assertEquals(at, ExifReader.read(f)!!.dateTimeOriginal)
    }

    @Test fun jpeg() {
        val f = file("a.jpg", jpegWith(tiff(true, "X100F", "2021:10:16 11:49:41")))
        assertEquals("X100F", ExifReader.read(f)!!.model)
    }

    @Test fun fujiRafWrapsJpeg() {
        val jpeg = jpegWith(tiff(true, "X100F", "2021:10:16 11:49:41"))
        val header = ByteArray(148)
        "FUJIFILMCCD-RAW ".toByteArray().copyInto(header)
        ByteBuffer.wrap(header).putInt(84, 148)
        val f = file("a.raf", header + jpeg)
        val e = ExifReader.read(f)!!
        assertEquals(at, e.dateTimeOriginal)
        assertEquals("X100F", e.model)
    }

    @Test fun garbageGivesNull() {
        assertNull(ExifReader.read(file("a.jpg", ByteArray(64))))
    }

    @Test fun mtimeFallbackWhenNoMetadata() {
        val f = file("a.jpg", ByteArray(64))
        val m = MetadataReader.read(source(f), java.time.ZoneOffset.UTC)
        assertEquals(TimeSource.MTIME, m.source)
        assertEquals(LocalDateTime.of(1970, 1, 1, 0, 0), m.capturedAt)
    }

    /** MOV: ftyp + moov{mvhd}. 1904-epoch sekundy odpovídají 2019-01-27 13:11:48. */
    @Test fun movCreationTime() {
        val secs = java.time.Duration.between(LocalDateTime.of(1904, 1, 1, 0, 0),
            LocalDateTime.of(2019, 1, 27, 13, 11, 48)).seconds
        val mvhd = ByteBuffer.allocate(108).putInt(108).put("mvhd".toByteArray())
            .putInt(0).putInt(secs.toInt()).array()
        val moov = ByteBuffer.allocate(8 + mvhd.size).putInt(8 + mvhd.size).put("moov".toByteArray())
            .put(mvhd).array()
        val ftyp = ByteBuffer.allocate(12).putInt(12).put("ftyp".toByteArray()).putInt(0).array()
        val f = file("a.mov", ftyp + moov)
        assertEquals(LocalDateTime.of(2019, 1, 27, 13, 11, 48), VideoReader.creationTime(f))
    }

    @Test fun aviCanonIdit() {
        val text = "Fri Feb  3 15:02:06 2012\n\u0000"
        val chunk = "IDIT".toByteArray() +
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(text.length).array() +
            text.toByteArray()
        val f = file("a.avi", "RIFF".toByteArray() + ByteArray(8) + chunk)
        assertEquals(LocalDateTime.of(2012, 2, 3, 15, 2, 6), VideoReader.creationTime(f))
    }

    @Test fun aviNikonTextStamp() {
        val f = file("a.avi", "RIFF....AVI nctg 2013:11:01 19:08:49 ".toByteArray())
        assertEquals(LocalDateTime.of(2013, 11, 1, 19, 8, 49), VideoReader.creationTime(f))
    }

    @Test fun exceptionIsRetriedAndThenReportedNotSilentlyMtime() {
        var opens = 0
        val failing = SourceFile("a.jpg", 10, 0L, object : FileSource {
            override fun openReader(): RandomReader { opens++; throw java.io.IOException("USB výpadek") }
            override fun openStream() = throw UnsupportedOperationException()
        })
        val m = MetadataReader.read(failing, java.time.ZoneOffset.UTC)
        assertEquals(3, opens)
        assertTrue(m.readError!!.contains("USB výpadek"))
    }

    @Test fun readAllReturnsEveryFileInParallel() {
        val files = (1..40).map { SourceFile("f$it.jpg", 1, 0L, LocalFileSource(File("/x/$it"))) }
        val result = MetadataReader.readAll(files, threads = 4) { Metadata(at, TimeSource.EXIF, null) }
        assertEquals(40, result.size)
    }

    // --- čas videa: mvhd je UTC (Sony), Fuji zapisuje místní čas, sidecar má přednost

    private val prague = java.time.ZoneId.of("Europe/Prague")

    private fun mov(text: String, secsStored: LocalDateTime): File {
        val secs = java.time.Duration.between(LocalDateTime.of(1904, 1, 1, 0, 0), secsStored).seconds
        val mvhd = ByteBuffer.allocate(108).putInt(108).put("mvhd".toByteArray())
            .putInt(0).putInt(secs.toInt()).array()
        val extra = ByteArray(100) + text.toByteArray()
        val moov = ByteBuffer.allocate(8 + mvhd.size + extra.size).putInt(8 + mvhd.size + extra.size)
            .put("moov".toByteArray()).put(mvhd).put(extra).array()
        val ftyp = ByteBuffer.allocate(12).putInt(12).put("ftyp".toByteArray()).putInt(0).array()
        return tmp.newFile().also { it.writeBytes(ftyp + moov) }
    }

    @Test fun sonyMp4TimeIsUtcAndConvertedToLocal() {
        val f = mov("", LocalDateTime.of(2026, 12, 8, 0, 44, 37))
        val m = MetadataReader.read(SourceFile("C0001.MP4", f.length(), 0L, LocalFileSource(f)), prague)
        assertEquals(LocalDateTime.of(2026, 12, 8, 1, 44, 37), m.capturedAt)
    }

    @Test fun utcConversionRespectsSummerTime() {
        val f = mov("", LocalDateTime.of(2026, 7, 1, 10, 0, 0))
        val m = MetadataReader.read(SourceFile("C0001.MP4", f.length(), 0L, LocalFileSource(f)), prague)
        assertEquals(LocalDateTime.of(2026, 7, 1, 12, 0, 0), m.capturedAt)
    }

    @Test fun fujiMovTimeStaysLocal() {
        val f = mov("FUJIFILM DIGITAL CAMERA X100F", LocalDateTime.of(2019, 1, 27, 13, 11, 48))
        val m = MetadataReader.read(SourceFile("DSCF2609.MOV", f.length(), 0L, LocalFileSource(f)), prague)
        assertEquals(LocalDateTime.of(2019, 1, 27, 13, 11, 48), m.capturedAt)
        assertEquals("X100F", m.model)
    }

    @Test fun sonySidecarCreationDateWinsOverMvhd() {
        val f = mov("", LocalDateTime.of(2026, 12, 8, 0, 44, 37))
        val xml = tmp.newFile("C0001M01.XML").also {
            it.writeText("""<NonRealTimeMeta><CreationDate value="2026-12-08T01:44:37+01:00"/>
                <Device manufacturer="Sony" modelName="ILCE-7CM2"/></NonRealTimeMeta>""")
        }
        val src = SourceFile("C0001.MP4", f.length(), 0L, LocalFileSource(f), LocalFileSource(xml))
        val m = MetadataReader.read(src, java.time.ZoneId.of("Asia/Tokyo"))   // zóna se ignoruje
        assertEquals(LocalDateTime.of(2026, 12, 8, 1, 44, 37), m.capturedAt)
        assertEquals("ILCE-7CM2", m.model)
    }
}
