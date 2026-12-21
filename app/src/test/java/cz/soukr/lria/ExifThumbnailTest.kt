package cz.soukr.lria

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Vložená miniatura z EXIF: JPEG, TIFF-based RAW (IFD1 i SubIFD) a Fuji RAF. */
class ExifThumbnailTest {
    private fun jpeg(size: Int, fill: Int = 0x11): ByteArray =
        ByteArray(size) { fill.toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }

    private fun ByteBuffer.entry(tag: Int, type: Int, count: Int, value: Int) {
        putShort(tag.toShort()); putShort(type.toShort()); putInt(count); putInt(value)
    }

    /** TIFF: IFD0 s Orientation, IFD1 s miniaturou (nebo bez ní, [thumb] = null). */
    private fun tiff(thumb: ByteArray?, orientation: Int = 1, thumbOffsetOverride: Int? = null): ByteArray {
        val ifd1 = 8 + 2 + 12 + 4
        val data = ifd1 + 2 + 24 + 4
        val buf = ByteBuffer.allocate(data + (thumb?.size ?: 0)).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("II".toByteArray()).putShort(42).putInt(8)
        buf.putShort(1); buf.entry(0x0112, 3, 1, orientation); buf.putInt(if (thumb != null) ifd1 else 0)
        if (thumb != null) {
            buf.putShort(2)
            buf.entry(0x0201, 4, 1, thumbOffsetOverride ?: data)
            buf.entry(0x0202, 4, 1, thumb.size)
            buf.putInt(0)
            buf.put(thumb)
        }
        return buf.array()
    }

    private fun jpegWith(tiff: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()))
        val seg = "Exif\u0000\u0000".toByteArray() + tiff
        out.write(ByteBuffer.allocate(2).putShort((seg.size + 2).toShort()).array())
        out.write(seg)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun source(bytes: ByteArray): FileSource {
        val f = File.createTempFile("thumb", ".bin").apply { deleteOnExit(); writeBytes(bytes) }
        return LocalFileSource(f)
    }

    @Test fun tiffRawGivesThumbnailAndOrientation() {
        val thumb = jpeg(8_000)
        val t = ExifReader.thumbnail(source(tiff(thumb, orientation = 6)))
        assertNotNull(t)
        assertArrayEquals(thumb, t!!.jpeg)
        assertEquals(6, t.orientation)
    }

    @Test fun jpegWithExifGivesThumbnail() {
        val thumb = jpeg(7_000, 0x22)
        val t = ExifReader.thumbnail(source(jpegWith(tiff(thumb))))
        assertArrayEquals(thumb, t!!.jpeg)
        assertEquals(1, t.orientation)
    }

    @Test fun fujiRafUsesEmbeddedJpeg() {
        val thumb = jpeg(9_000, 0x33)
        val embedded = jpegWith(tiff(thumb))
        val header = ByteArray(148)
        "FUJIFILMCCD-RAW ".toByteArray().copyInto(header)
        ByteBuffer.wrap(header).putInt(84, 148)
        assertArrayEquals(thumb, ExifReader.thumbnail(source(header + embedded))!!.jpeg)
    }

    @Test fun fileWithoutThumbnailGivesNull() {
        assertNull(ExifReader.thumbnail(source(tiff(null))))
        assertNull(ExifReader.thumbnail(source(ByteArray(64))))
    }

    @Test fun thumbnailPastEndOfFileGivesNull() {
        assertNull(ExifReader.thumbnail(source(tiff(jpeg(8_000), thumbOffsetOverride = 100_000))))
    }

    @Test fun nonJpegDataGivesNull() {
        val notJpeg = ByteArray(8_000) { 0x44 }
        assertNull(ExifReader.thumbnail(source(tiff(notJpeg))))
    }

    @Test fun badOrientationFallsBackToNormal() {
        assertEquals(1, ExifReader.thumbnail(source(tiff(jpeg(8_000), orientation = 99)))!!.orientation)
    }
}
