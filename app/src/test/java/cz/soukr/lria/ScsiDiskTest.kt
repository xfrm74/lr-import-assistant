package cz.soukr.lria

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ScsiDiskTest {
    /** Čtečka se 100 bloky po 512 B; [fail] určí, které další příkazy selžou a s jakým sense key. */
    private class FakeReader : BulkTransport {
        val fail = ArrayDeque<Pair<Int, Int>>()
        private val replies = ArrayDeque<ByteArray>()
        private var sense = 0 to 0

        override fun send(data: ByteArray) {
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val tag = b.getInt(4)
            val length = b.getInt(8)
            val op = data[15].toInt()
            var status = 0
            var payload = ByteArray(length)
            if (op == 0x03) {
                payload[2] = sense.first.toByte(); payload[12] = sense.second.toByte()
            } else if (fail.isNotEmpty()) {
                sense = fail.removeFirst(); status = 1
            } else if (op == 0x25) {
                payload = ByteBuffer.allocate(8).putInt(99).putInt(512).array()
            } else if (op == 0x28) {
                val lba = ByteBuffer.wrap(data).getInt(17)
                payload = ByteArray(length) { (lba + it / 512).toByte() }
            }
            if (length > 0) replies.add(payload)
            replies.add(ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).putInt(0x53425355).putInt(tag)
                .putInt(if (status == 0) 0 else length).put(status.toByte()).array())
        }

        override fun receive(dst: ByteArray, offset: Int, length: Int) {
            val r = replies.removeFirst()
            if (r.size != length) throw IOException("length")
            r.copyInto(dst, offset)
        }

        override fun clearInputStall() {}
    }

    private fun disk(reader: FakeReader) = ScsiDisk(reader, pause = {}).also { it.start() }

    @Test fun readsBlocks() {
        val d = disk(FakeReader())
        assertEquals(100L, d.blockCount)
        val out = ByteArray(1024)
        d.read(5, 2, out, 0)
        assertArrayEquals(ByteArray(1024) { (5 + it / 512).toByte() }, out)
    }

    @Test fun cardChangedReportIsRetried() {
        val reader = FakeReader()
        val d = disk(reader)
        reader.fail.add(6 to 0x28)
        val out = ByteArray(512)
        d.read(7, 1, out, 0)
        assertEquals(1, d.attentions)
        assertEquals(7, out[0].toInt())
    }

    @Test fun mediumErrorIsNotRetried() {
        val reader = FakeReader()
        val d = disk(reader)
        reader.fail.add(3 to 0x11)
        assertThrows(ScsiException::class.java) { d.read(7, 1, ByteArray(512), 0) }
    }

    @Test fun readOutsideTheCard() {
        assertThrows(IOException::class.java) { disk(FakeReader()).read(99, 2, ByteArray(1024), 0) }
    }
}
