package cz.soukr.lria

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import java.util.zip.CRC32C

/** Zdroj, jehož čtení má jít až na kartu (ne z mezipaměti systému), takže se ověřuje druhým čtením. */
interface RereadSource : FileSource

/** Soubor na kartě čtený přes Android: před každým otevřením proudu se zahodí jeho stránky v mezipaměti. */
class UncachedSource(private val original: FileSource) : RereadSource {
    override fun openReader(): RandomReader {
        // Mezipaměť patří souboru, ne popisovači, takže stačí ji zahodit přes proud.
        runCatching { original.openStream().use { if (it is java.io.FileInputStream) PageCache.drop(it.fd) } }
        return original.openReader()
    }

    override fun openStream(): java.io.InputStream = original.openStream().also { stream ->
        if (stream is java.io.FileInputStream) runCatching { PageCache.drop(stream.fd) }
    }
}

/**
 * Po zkopírování se soubor z karty přečte ještě jednou a porovná s kopií. U čtečky se stalo, že dvě čtení téhož
 * souboru dala jiný obsah, aniž by čtečka ohlásila chybu. Když se cokoli liší, čte se úsek dál, dokud se pět čtení
 * neshodne, a celý soubor pak projde [SUSPECT_PASSES] kontrolními čteními.
 */
object CardVerify {
    private const val CHUNK = 1 shl 20
    private const val MAX_READS = 6
    /** Kolik čtení úseku se musí shodnout, když se první dvě lišila. */
    const val AGREE = 5
    /** Kolik kontrolních čtení celého souboru dostane soubor, u kterého se něco lišilo. */
    const val SUSPECT_PASSES = 4
    private const val MAX_SETTLE_READS = 12

    /** Vrací CRC32C opravené kopie; když se úsek neustálí, vyhodí [IOException]. Na zdravé kartě čte soubor jednou. */
    fun verify(source: FileSource, copy: File, cancelled: () -> Boolean, report: (String) -> Unit): Long {
        val crc = CRC32C()
        RandomAccessFile(copy, "rw").use { out ->
            var changed = false
            var passes = 1
            var done = 0
            val noted = { text: String -> passes = SUSPECT_PASSES; report(text) }
            while (done++ < passes) {
                crc.reset()
                out.seek(0)
                // Každý průchod otevírá soubor znovu, takže se před ním zahodí mezipaměť systému.
                source.openStream().use { card ->
                    var at = 0L
                    while (at < out.length()) {
                        if (cancelled()) throw CancellationException("cancelled")
                        val n = minOf(CHUNK.toLong(), out.length() - at).toInt()
                        val mine = ByteArray(n).also { out.seek(at); out.readFully(it) }
                        val again = card.readNBytes(n)
                        if (again.size != n) throw IOException("file ends early on a repeated read")
                        val good = if (mine.contentEquals(again)) mine else settle(source, at, mine, again, noted)
                        if (good !== mine && !good.contentEquals(mine)) {
                            out.seek(at)
                            out.write(good)
                            changed = true
                        }
                        crc.update(good)
                        at += n
                    }
                }
            }
            if (changed) out.fd.sync()
        }
        return crc.value
    }

    /** Čte úsek dál, dokud se [AGREE] čtení neshodne, a vrátí jejich obsah. */
    private fun settle(source: FileSource, at: Long, first: ByteArray, second: ByteArray, report: (String) -> Unit): ByteArray {
        val reads = mutableListOf(first, second)
        while (reads.size < MAX_SETTLE_READS) {
            val next = readChunk(source, at, first.size)
            reads += next
            if (reads.count { it.contentEquals(next) } >= AGREE) {
                reads.forEachIndexed { i, r ->
                    if (!r.contentEquals(next)) report("read ${i + 1} of ${reads.size} was wrong at ${describe(at, next, r)}")
                }
                return next
            }
        }
        report("no $AGREE of $MAX_SETTLE_READS reads agree at offset $at; first two differ at ${describe(at, first, second)}")
        throw IOException("the card returns different data on every read")
    }

    private fun readChunk(source: FileSource, at: Long, size: Int) = source.openStream().use { s ->
        skipTo(s, at)
        s.readNBytes(size)
    }

    /** Přesune proud na [at]; na kartě je to posun bez čtení. */
    internal fun skipTo(s: java.io.InputStream, at: Long) {
        var left = at
        while (left > 0) left -= s.skip(left).also { if (it <= 0) throw IOException("cannot seek in the file") }
    }

    /** Čte úsek znovu, dokud se dvě čtení neshodnou, a vrátí shodný obsah. */
    internal fun agree(source: FileSource, at: Long, first: ByteArray, second: ByteArray, report: (String) -> Unit): ByteArray {
        val reads = mutableListOf(first, second)
        while (reads.size < MAX_READS) {
            val next = readChunk(source, at, first.size)
            val match = reads.firstOrNull { it.contentEquals(next) }
            reads += next
            if (match != null) {
                reads.forEachIndexed { i, r ->
                    if (!r.contentEquals(match)) report("read ${i + 1} of ${reads.size} was wrong at ${describe(at, match, r)}")
                }
                return match
            }
        }
        report("no two of $MAX_READS reads agree at offset $at; first two differ at ${describe(at, first, second)}")
        throw IOException("the card returns different data on every read")
    }

    /** Kde a jak se vadné čtení liší; podle toho se pozná nulový blok, posunutá data nebo náhodné bajty. */
    fun describe(at: Long, good: ByteArray, bad: ByteArray): String {
        var from = -1
        var to = -1
        var count = 0
        var zeros = 0
        for (i in 0 until minOf(good.size, bad.size)) {
            if (good[i] == bad[i]) continue
            if (from < 0) from = i
            to = i
            count++
            if (bad[i] == 0.toByte()) zeros++
        }
        if (from < 0) return "offset $at: length ${bad.size} instead of ${good.size}"
        // Vyskytuje se začátek vadných dat jinde ve správném úseku? Pak jde o posunuté čtení.
        val sample = minOf(64, bad.size - from)
        val shifted = if (sample < 16) null else (0..good.size - sample).firstOrNull { p ->
            p != from && (0 until sample).all { good[p + it] == bad[from + it] }
        }
        return "offset ${at + from}..${at + to} (${to - from + 1} B span, $count B differ, $zeros of them zero, " +
            "start mod 512 = ${(at + from) % 512}, mod 65536 = ${(at + from) % 65536}" +
            (shifted?.let { ", looks like data from offset ${at + it}" } ?: "") + ")"
    }
}
