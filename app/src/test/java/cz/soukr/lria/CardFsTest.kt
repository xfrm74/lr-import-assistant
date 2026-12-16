package cz.soukr.lria

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.util.zip.GZIPInputStream

/** Obrazy disků vytvořil macOS (`hdiutil`), takže se ověřuje proti cizímu zápisu, ne proti vlastní představě o formátu. */
class CardFsTest {
    private class ImageDevice(private val bytes: ByteArray) : BlockDevice {
        override val blockSize = 512
        override val blockCount = bytes.size / 512L
        override fun read(lba: Long, count: Int, dst: ByteArray, offset: Int) {
            System.arraycopy(bytes, (lba * 512).toInt(), dst, offset, count * 512)
        }
    }

    private fun image(name: String) = ImageDevice(
        GZIPInputStream(javaClass.getResourceAsStream("/cards/$name.img.gz")!!).use { it.readBytes() }
    )

    private fun data(seed: Int, n: Int) = ByteArray(n) { ((it * 31 + seed * 7 + (it shr 9)) and 0xFF).toByte() }

    private fun CardFs.child(dir: CardEntry, name: String) = list(dir).first { it.name == name }

    private fun CardFs.readAll(file: CardEntry, chunk: Int): ByteArray {
        val out = ByteArray(file.size.toInt())
        var at = 0
        while (at < out.size) at += read(file, at.toLong(), out, at, minOf(chunk, out.size - at))
        return out
    }

    private fun check(name: String, type: String) {
        val fs = CardFs.open(image(name))
        assertEquals(type, fs.type)
        assertEquals(9, fs.serial.length)
        val dcim = fs.child(fs.root, "DCIM")
        val folder = fs.child(dcim, "100MSDCF")
        val photos = fs.list(folder).filter { it.name.startsWith("DSC") }   // bez `._` souborů od macOS
        assertEquals(150, photos.size)
        assertArrayEquals(data(149, 100), fs.readAll(photos.first { it.name == "DSC00149.ARW" }, 4096))

        val video = fs.child(dcim, "Dlouhý název videa číslo jedna.MP4")
        val expected = data(1, 3_000_000)
        assertEquals(expected.size.toLong(), video.size)
        assertArrayEquals(expected, fs.readAll(video, 100_000))
        // Čtení z prostředka, přes hranice bloků a clusterů.
        val part = ByteArray(70_000)
        assertEquals(part.size, fs.read(video, 1_234_567, part))
        assertArrayEquals(expected.copyOfRange(1_234_567, 1_304_567), part)
        assertEquals(-1, fs.read(video, video.size, part))
        assertEquals(10, fs.read(video, video.size - 10, part))
    }

    @Test fun exfatWithMbr() = check("exfat-mbr", "exFAT")

    @Test fun exfatWithGpt() = check("exfat-gpt", "exFAT")

    @Test fun fat32WithMbr() = check("fat32-mbr", "FAT32")

    @Test fun unknownContent() {
        assertThrows(IOException::class.java) { CardFs.open(ImageDevice(ByteArray(4096))) }
    }
}
