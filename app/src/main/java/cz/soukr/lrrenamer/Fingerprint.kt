package cz.soukr.lrrenamer

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.CRC32C

/**
 * Levný otisk souboru pro deduplikaci: CRC32C z prvních a posledních 256 KB.
 * Čte se jen zlomek souboru, takže se celá karta zkontroluje rychle.
 */
object Fingerprint {
    private const val N = 256 * 1024

    fun compute(source: FileSource): Long {
        val crc = CRC32C()
        source.openReader().use { r ->
            val size = r.length
            val head = ByteArray(minOf(N.toLong(), size).toInt())
            r.seek(0)
            r.readFully(head)
            crc.update(head, 0, head.size)
            val tailStart = maxOf(N.toLong(), size - N)
            if (tailStart < size) {
                val tail = ByteArray((size - tailStart).toInt())
                r.seek(tailStart)
                r.readFully(tail)
                crc.update(tail, 0, tail.size)
            }
        }
        return crc.value
    }
}

object BatchFolder {
    private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    /** Název složky dávky v `lria-inbox`: okamžik, kdy uživatel řekl „Ulož". */
    fun name(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        FORMAT.format(Instant.ofEpochMilli(epochMillis).atZone(zone))
}
