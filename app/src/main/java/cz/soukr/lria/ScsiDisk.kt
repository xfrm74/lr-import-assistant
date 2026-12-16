package cz.soukr.lria

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Dva bulk kanály USB zařízení třídy Mass Storage (Bulk-Only Transport). */
interface BulkTransport {
    fun send(data: ByteArray)

    /** Přečte přesně [length] bajtů, jinak vyhodí [IOException]. */
    fun receive(dst: ByteArray, offset: Int, length: Int)

    /** Po zaseknutém přenosu (STALL) uvolní vstupní kanál, aby šel přečíst stav příkazu. */
    fun clearInputStall()
}

class ScsiException(val senseKey: Int, val asc: Int) :
    IOException("SCSI error: sense key 0x%x, ASC 0x%02x".format(senseKey, asc))

/**
 * Čtení karty SCSI příkazy přímo přes USB, mimo jádro Androidu. Hlášení „karta se mohla vyměnit" (UNIT ATTENTION),
 * po kterém systém odmítá všechno další čtení, se tady jen zapíše a příkaz se zopakuje.
 * Volající musí po zvýšení [attentions] ověřit, že je to pořád táž karta.
 */
class ScsiDisk(
    private val transport: BulkTransport,
    private val lun: Int = 0,
    private val log: (String) -> Unit = {},
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : BlockDevice {
    private var tag = 0
    var attentions = 0
        private set
    override var blockSize = 512
        private set
    override var blockCount = 0L
        private set

    /** Počká na kartu a zjistí její velikost. */
    fun start() {
        execute(byteArrayOf(0, 0, 0, 0, 0, 0), null, 0, 0)   // TEST UNIT READY
        val capacity = ByteArray(8)
        execute(byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0), capacity, 0, 8)
        val b = ByteBuffer.wrap(capacity)
        blockCount = (b.getInt(0).toLong() and 0xFFFFFFFFL) + 1
        blockSize = b.getInt(4)
        if (blockSize !in listOf(512, 1024, 2048, 4096)) throw IOException("unsupported block size $blockSize")
    }

    override fun read(lba: Long, count: Int, dst: ByteArray, offset: Int) {
        if (lba < 0 || count !in 1..0xFFFF || lba + count > blockCount) throw IOException("read outside the card: $lba+$count")
        val cdb = ByteBuffer.allocate(10)
        cdb.put(0, 0x28).putInt(2, lba.toInt()).putShort(7, count.toShort())
        execute(cdb.array(), dst, offset, count * blockSize)
    }

    private fun execute(cdb: ByteArray, dst: ByteArray?, offset: Int, length: Int) {
        var attempt = 0
        while (true) {
            if (command(cdb, dst, offset, length)) return
            val sense = requestSense()
            when {
                sense.senseKey == UNIT_ATTENTION -> {
                    attentions++
                    log("reader reports unit attention (ASC 0x%02x, 0x28 = card may have changed), retrying".format(sense.asc))
                }
                sense.senseKey == NOT_READY -> pause(500)
                else -> throw sense
            }
            if (++attempt >= MAX_ATTEMPTS) throw sense
        }
    }

    private fun requestSense(): ScsiException {
        val data = ByteArray(18)
        if (!command(byteArrayOf(0x03, 0, 0, 0, 18, 0), data, 0, 18)) throw IOException("REQUEST SENSE failed")
        return ScsiException(data[2].toInt() and 0x0F, data[12].toInt() and 0xFF)
    }

    /** Jeden příkaz: hlavička (CBW), data, stav (CSW). Vrací `false`, když zařízení hlásí neúspěch. */
    private fun command(cdb: ByteArray, dst: ByteArray?, offset: Int, length: Int): Boolean {
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        cbw.putInt(0x43425355).putInt(++tag).putInt(length).put(if (length > 0) 0x80.toByte() else 0).put(lun.toByte())
            .put(cdb.size.toByte()).put(cdb)
        transport.send(cbw.array())
        var dataFailure: IOException? = null
        if (length > 0) {
            try {
                transport.receive(dst!!, offset, length)
            } catch (e: IOException) {
                dataFailure = e
                transport.clearInputStall()
            }
        }
        val csw = ByteArray(13)
        transport.receive(csw, 0, csw.size)
        val b = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x53425355 || b.getInt(4) != tag) throw IOException("bad status from the reader")
        val ok = csw[12].toInt() == 0
        if (ok && dataFailure != null) throw dataFailure
        if (ok && b.getInt(8) != 0 && length > 0 && cdb[0] == 0x28.toByte()) throw IOException("short read from the reader")
        return ok
    }

    private companion object {
        const val NOT_READY = 2
        const val UNIT_ATTENTION = 6
        const val MAX_ATTEMPTS = 20
    }
}
