package cz.soukr.lria

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

class DirectCardTest {
    private fun image(name: String) =
        GZIPInputStream(javaClass.getResourceAsStream("/cards/$name.img.gz")!!).use { it.readBytes() }

    private fun data(seed: Int, n: Int) = ByteArray(n) { ((it * 31 + seed * 7 + (it shr 9)) and 0xFF).toByte() }

    /** Čtečka nad obrazem karty; po [dropAfter] čteních přestane odpovídat, dokud se neotevře znovu. */
    private class Reader(private val image: ByteArray, private var dropAfter: Int) : BulkTransport {
        private val replies = ArrayDeque<ByteArray>()

        override fun send(data: ByteArray) {
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val tag = b.getInt(4)
            val length = b.getInt(8)
            val payload = ByteArray(length)
            when (data[15].toInt()) {
                0x25 -> ByteBuffer.wrap(payload).putInt(image.size / 512 - 1).putInt(512)
                0x28 -> {
                    if (dropAfter-- <= 0) throw IOException("USB send failed")
                    val lba = ByteBuffer.wrap(data).getInt(17)
                    image.copyInto(payload, 0, lba * 512, lba * 512 + length)
                }
            }
            if (length > 0) replies.add(payload)
            replies.add(ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).putInt(0x53425355).putInt(tag).array())
        }

        override fun receive(dst: ByteArray, offset: Int, length: Int) {
            replies.removeFirst().copyInto(dst, offset)
        }

        override fun clearInputStall() {}
    }

    private fun link(image: ByteArray, dropAfter: Int = Int.MAX_VALUE) =
        CardLink(ScsiDisk(Reader(image, dropAfter), pause = {}).also { it.start() }) {}

    private val path = "DCIM/Dlouhý název videa číslo jedna.MP4"

    private fun readVideo(card: DirectCard): ByteArray {
        val entry = card.find(path)!!
        return card.source(entry).openStream().use { it.readBytes() }
    }

    @Test fun dropInTheMiddleOfAFileContinuesWhereItWas() {
        for (name in listOf("exfat-mbr", "fat32-mbr")) {
            val image = image(name)
            val serial = CardFs.open(link(image).disk).serial
            var opened = 0
            // Každé otevření vydrží jen pár čtení, takže soubor nejde přečíst na jeden zátah.
            val card = DirectCard(serial, connect = { opened++; link(image, dropAfter = 25) }, pause = {})
            card.open()
            assertArrayEquals(data(1, 3_000_000), readVideo(card))
            assertTrue("$name: $opened", opened > 2)
            assertEquals(opened - 1, card.recoveries)
        }
    }

    @Test fun anotherCardIsNotAccepted() {
        val image = image("exfat-mbr")
        val other = image("fat32-mbr")
        val serial = CardFs.open(link(image).disk).serial
        var opened = 0
        var now = 0L
        val card = DirectCard(
            serial, connect = { if (opened++ == 0) link(image, dropAfter = 10) else link(other) },
            clock = { now }, pause = { now += 60_000 },
        )
        card.open()
        assertThrows(IOException::class.java) { readVideo(card) }
        assertTrue(card.dead)
    }

    @Test fun missingFile() {
        val image = image("exfat-gpt")
        val card = DirectCard(CardFs.open(link(image).disk).serial, connect = { link(image) })
        card.open()
        assertEquals(null, card.find("DCIM/100MSDCF/NENI.ARW"))
        assertEquals(100L, card.find("DCIM/100MSDCF/DSC00149.ARW")!!.size)
    }
}
