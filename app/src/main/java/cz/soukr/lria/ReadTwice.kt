package cz.soukr.lria

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.CRC32C

/**
 * Kontrola čtení bez zápisu do telefonu (Test import): soubor se po úsecích přečte z karty dvakrát a porovná v paměti.
 * Neshodu řeší stejně jako import ([CardVerify]). Jedna instance drží jednu sadu bloků paměti, používá ji jen jedno vlákno.
 * [windowMb] = kolik MB se přečte, než se totéž čte podruhé; běžné RAW se vejde skoro celé, dlouhé video se dělí.
 */
class ReadTwice(windowMb: Int = defaultWindowMb()) {
    private val blocks = arrayOfNulls<ByteArray>(windowMb)
    private val again = ByteArray(CHUNK)

    /** Doba prvního a druhého čtení posledního souboru, bez opakování po chybě. */
    var firstMillis = 0L
        private set
    var secondMillis = 0L
        private set

    /** Vrací CRC32C souboru; při chybě čtení vyhodí výjimku. [onBytes] hlásí jen první čtení. */
    fun crc(source: FileSource, size: Long, cancelled: () -> Boolean, report: (String) -> Unit, onBytes: (Long) -> Unit = {}): Long {
        firstMillis = 0
        secondMillis = 0
        val crc = CRC32C()
        var at = 0L
        while (at < size) {
            val length = minOf(size - at, blocks.size.toLong() * CHUNK)
            val t0 = System.nanoTime()
            // Každé otevření zahodí mezipaměť souboru (UncachedSource), takže obě čtení jdou až na kartu.
            pass(source, at, length, cancelled, onBytes, buffer = { i -> blocks[i] ?: ByteArray(CHUNK).also { blocks[i] = it } })
            val t1 = System.nanoTime()
            pass(source, at, length, cancelled, {}, { again }) { i, n ->
                val first = blocks[i]!!
                var good = first
                if (!java.util.Arrays.equals(first, 0, n, again, 0, n)) {
                    good = CardVerify.agree(source, at + i.toLong() * CHUNK, first.copyOf(n), again.copyOf(n), report)
                }
                // Stejné pravidlo jako u importu: nulový začátek je chyba čtení, ne obsah fotky.
                if (at == 0L && i == 0 && n >= 16 && (0 until minOf(n, HEAD_CHECK)).all { good[it] == 0.toByte() }) {
                    throw IOException("file starts with zero bytes (read error from the card?)")
                }
                crc.update(good, 0, n)
            }
            firstMillis += (t1 - t0) / 1_000_000
            secondMillis += (System.nanoTime() - t1) / 1_000_000
            at += length
        }
        return crc.value
    }

    private fun pass(
        source: FileSource, from: Long, length: Long, cancelled: () -> Boolean, onBytes: (Long) -> Unit,
        buffer: (Int) -> ByteArray, done: (index: Int, n: Int) -> Unit = { _, _ -> },
    ) = source.openStream().use { s ->
        CardVerify.skipTo(s, from)
        var left = length
        var i = 0
        while (left > 0) {
            if (cancelled()) throw CancellationException("cancelled")
            val n = minOf(left, CHUNK.toLong()).toInt()
            if (s.readNBytes(buffer(i), 0, n) != n) throw IOException("file ends early")
            onBytes(n.toLong())
            done(i, n)
            left -= n
            i++
        }
    }

    companion object {
        private const val CHUNK = 1 shl 20
        private const val HEAD_CHECK = 4096
        /** Osmina paměti, kterou appka smí mít. */
        fun defaultWindowMb() = (Runtime.getRuntime().maxMemory() / 8 / CHUNK).coerceIn(16, 64).toInt()

        /**
         * Opakování po chybě čtení jako u importu: 2 s, 5 s a pak [recover], dokud vrací `true` (nejvýš [rounds]×).
         * Zrušení ([CancellationException]) prochází ven, po vyčerpání pokusů se vyhodí poslední chyba.
         */
        fun <T> withRetries(delaysMs: List<Long> = listOf(2_000L, 5_000L), rounds: Int, recover: () -> Boolean, block: () -> T): T {
            var failures = 0
            while (true) {
                try {
                    return block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (failures < delaysMs.size) Thread.sleep(delaysMs[failures])
                    else if (failures >= delaysMs.size + rounds || !recover()) throw e
                    failures++
                }
            }
        }
    }
}
