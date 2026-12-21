package cz.soukr.lria

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Minimální čtečka EXIF bez závislosti na Androidu (jde testovat na JVM).
 * Umí JPEG, TIFF-based RAW (NEF, ARW, CR2, DNG) a Fuji RAF (JPEG vložený v RAFu).
 */
object ExifReader {

    data class Exif(val dateTimeOriginal: LocalDateTime?, val model: String?, val make: String? = null)

    private const val TAG_MAKE = 0x010F
    private const val TAG_MODEL = 0x0110
    private const val TAG_DATETIME = 0x0132
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_SUB_IFDS = 0x014A
    private const val TAG_JPEG_OFFSET = 0x0201
    private const val TAG_JPEG_LENGTH = 0x0202
    private const val TAG_DATETIME_ORIGINAL = 0x9003
    private val FORMAT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    /** `null`, pokud soubor není čitelný nebo nemá EXIF. */
    fun read(file: File): Exif? = read(LocalFileSource(file))

    fun read(source: FileSource): Exif? = try {
        readOrThrow(source)
    } catch (e: Exception) {
        null
    }

    /** Jako [read], ale výjimky nepolyká (pro diagnostiku). */
    fun readOrThrow(source: FileSource): Exif? = source.openReader().use { read(it) }

    private fun read(raf: RandomReader): Exif? {
        val base = tiffBase(raf) ?: return null
        return readTiff(raf, base)
    }

    /** Pozice TIFF hlavičky v souboru (JPEG, RAF nebo přímo TIFF-based RAW), nebo `null`. */
    private fun tiffBase(raf: RandomReader): Long? {
        val head = ByteArray(16)
        raf.seek(0)
        if (raf.read(head) < 12) return null
        return when {
            String(head, 0, 15, Charsets.ISO_8859_1) == "FUJIFILMCCD-RAW" -> {
                raf.seek(84)
                jpegExifBase(raf, raf.readInt().toLong() and 0xFFFFFFFFL)
            }
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> jpegExifBase(raf, 0)
            isTiffHeader(head) -> 0L
            else -> null
        }
    }

    private fun isTiffHeader(h: ByteArray): Boolean =
        (h[0] == 'I'.code.toByte() && h[1] == 'I'.code.toByte() && h[2] == 42.toByte() && h[3] == 0.toByte()) ||
            (h[0] == 'M'.code.toByte() && h[1] == 'M'.code.toByte() && h[2] == 0.toByte() && h[3] == 42.toByte())

    /** Vrátí pozici TIFF hlavičky uvnitř APP1 "Exif" segmentu JPEGu, který začíná na [start]. */
    private fun jpegExifBase(raf: RandomReader, start: Long): Long? {
        var pos = start + 2
        repeat(64) {
            raf.seek(pos)
            if (raf.readUnsignedByte() != 0xFF) return null
            val marker = raf.readUnsignedByte()
            if (marker == 0xDA || marker == 0xD9) return null
            val len = raf.readUnsignedShort()
            if (marker == 0xE1 && len >= 8) {
                val id = ByteArray(6)
                raf.readFully(id)
                if (String(id, Charsets.ISO_8859_1) == "Exif\u0000\u0000") return pos + 10
            }
            pos += 2 + len
        }
        return null
    }

    private class Tiff(val raf: RandomReader, val base: Long, val little: Boolean) {
        fun u16(off: Long): Int {
            raf.seek(base + off)
            val a = raf.readUnsignedByte()
            val b = raf.readUnsignedByte()
            return if (little) a or (b shl 8) else (a shl 8) or b
        }

        fun u32(off: Long): Long {
            val lo = u16(off).toLong()
            val hi = u16(off + 2).toLong()
            return if (little) lo or (hi shl 16) else (lo shl 16) or hi
        }

        /** tag -> pozice záznamu (12 bajtů) */
        fun ifd(off: Long): Map<Int, Long> {
            val n = u16(off).coerceAtMost(1000)
            return (0 until n).associate { i ->
                val entry = off + 2 + i * 12L
                u16(entry) to entry
            }
        }

        fun ascii(entry: Long): String? {
            val count = u32(entry + 4).toInt()
            if (count <= 0 || count > 256) return null
            val dataOff = if (count <= 4) entry + 8 else u32(entry + 8)
            raf.seek(base + dataOff)
            val buf = ByteArray(count)
            raf.readFully(buf)
            return String(buf, Charsets.ISO_8859_1).trimEnd('\u0000', ' ')
        }
    }

    private fun readTiff(raf: RandomReader, base: Long): Exif? {
        raf.seek(base)
        val bo = ByteArray(2)
        raf.readFully(bo)
        val little = bo[0] == 'I'.code.toByte()
        val t = Tiff(raf, base, little)
        val ifd0 = t.ifd(t.u32(4))
        val model = ifd0[TAG_MODEL]?.let { t.ascii(it) }?.takeIf { it.isNotBlank() }?.take(64)
        val make = ifd0[TAG_MAKE]?.let { t.ascii(it) }?.takeIf { it.isNotBlank() }?.take(64)

        val exifIfd = ifd0[TAG_EXIF_IFD]?.let { t.ifd(t.u32(it + 8)) }.orEmpty()
        val raw = exifIfd[TAG_DATETIME_ORIGINAL]?.let { t.ascii(it) }
            ?: ifd0[TAG_DATETIME]?.let { t.ascii(it) }
        val date = raw?.let {
            try { LocalDateTime.parse(it, FORMAT).takeIf { d -> d.year in 1970..2100 } } catch (e: DateTimeParseException) { null }
        }
        if (date == null && model == null) return null
        return Exif(date, model, make)
    }

    /** Vložená JPEG miniatura souboru a jeho orientace (EXIF Orientation, 1 = bez otočení). */
    class Thumbnail(val jpeg: ByteArray, val orientation: Int)

    /** Nejmenší použitelná miniatura mezi kandidáty, kratší než tohle bývá jen proužek. */
    private const val MIN_THUMB_BYTES = 6_000
    private const val MAX_THUMB_BYTES = 3_000_000

    /**
     * Přečte miniaturu, kterou má foťák vloženou v souboru (EXIF IFD1, případně SubIFD u RAW).
     * Čte jen hlavičku a samotnou miniaturu (desítky KB), ne celý soubor. `null`, pokud ji soubor nemá
     * nebo je poškozený (volající pak zobrazí zástupný obrázek).
     */
    fun thumbnail(source: FileSource): Thumbnail? = try {
        source.openReader().use { thumbnail(it) }
    } catch (e: Exception) {
        null
    }

    private fun thumbnail(raf: RandomReader): Thumbnail? {
        val base = tiffBase(raf) ?: return null
        raf.seek(base)
        val bo = ByteArray(2)
        raf.readFully(bo)
        val t = Tiff(raf, base, bo[0] == 'I'.code.toByte())
        val ifd0Off = t.u32(4)
        val ifd0 = t.ifd(ifd0Off)
        val orientation = (ifd0[TAG_ORIENTATION]?.let { t.u16(it + 8) } ?: 1).takeIf { it in 1..8 } ?: 1

        // IFD0, IFD1 (ten následuje hned za záznamy IFD0) a SubIFD z RAWu; vadná větev ostatní nezhodí.
        val ifds = mutableListOf(ifd0)
        runCatching {
            val next = t.u32(ifd0Off + 2 + t.u16(ifd0Off).coerceAtMost(1000) * 12L)
            if (next > 0) ifds += t.ifd(next)
        }
        runCatching {
            ifd0[TAG_SUB_IFDS]?.let { e ->
                val count = t.u32(e + 4).toInt().coerceIn(0, 8)
                val offsets = if (count == 1) listOf(t.u32(e + 8)) else (0 until count).map { t.u32(t.u32(e + 8) + 4L * it) }
                offsets.forEach { off -> runCatching { ifds += t.ifd(off) } }
            }
        }

        val length = raf.length
        val candidates = ifds.mapNotNull { ifd ->
            runCatching {
                val off = t.u32(ifd[TAG_JPEG_OFFSET]!! + 8)
                val len = t.u32(ifd[TAG_JPEG_LENGTH]!! + 8)
                if (len in 1..MAX_THUMB_BYTES && base + off + len <= length) off to len.toInt() else null
            }.getOrNull()
        }
        val pick = candidates.filter { it.second >= MIN_THUMB_BYTES }.minByOrNull { it.second }
            ?: candidates.maxByOrNull { it.second }
            ?: return null
        raf.seek(base + pick.first)
        val jpeg = ByteArray(pick.second)
        raf.readFully(jpeg)
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        return Thumbnail(jpeg, orientation)
    }
}
