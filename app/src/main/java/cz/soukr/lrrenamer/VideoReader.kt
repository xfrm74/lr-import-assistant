package cz.soukr.lrrenamer

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Čas pořízení videa z kontejneru.
 *
 * Pozor: u MOV/MP4 je `mvhd` creation time formálně UTC, ale Fuji X100F do něj
 * zapisuje místní čas (ověřeno na vzorku). Hodnota se proto bere jako místní čas.
 * U Sony a7c to ještě není ověřeno.
 */
data class VideoIdentity(val make: String?, val model: String?, val createdLocal: LocalDateTime? = null)

object VideoReader {

    private val EPOCH_1904 = LocalDateTime.of(1904, 1, 1, 0, 0)

    /** Rozumné meze, aby podvržená hodnota nevyrobila nesmyslný název souboru nebo výjimku. */
    private const val MAX_BOXES = 10_000
    private const val MIN_YEAR = 1970
    private const val MAX_YEAR = 2100
    private const val MAX_SECONDS = 6_500_000_000L
    /** Model/značka z karty se zkracuje, aby jeden soubor nemohl nafouknout UI a log. */
    private const val MAX_TEXT = 64
    private val IDIT = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.ENGLISH)
    private val FUJI_MODEL = Regex("FUJIFILM DIGITAL CAMERA ([A-Za-z0-9-]+)")
    private val NIKON_MODEL = Regex("NIKON D[0-9]+[A-Za-z]?")
    private val XML_MODEL = Regex("modelName=\"([^\"]+)\"")
    private val XML_MAKE = Regex("manufacturer=\"([^\"]+)\"")
    /** Sony: `<CreationDate value="2026-12-08T01:44:37+01:00"/>`, tedy místní čas kamery (posun se ignoruje). */
    private val XML_CREATED = Regex("CreationDate value=\"(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d)")
    private val EXIF_STYLE = Regex("(\\d{4}):(\\d\\d):(\\d\\d) (\\d\\d):(\\d\\d):(\\d\\d)")

    fun creationTime(file: File): LocalDateTime? = creationTime(LocalFileSource(file), file.extension)

    fun creationTime(source: FileSource, extension: String): LocalDateTime? = try {
        creationTimeOrThrow(source, extension)
    } catch (e: Exception) {
        null
    }

    /** Jako [creationTime], ale výjimky nepolyká. */
    fun creationTimeOrThrow(source: FileSource, extension: String): LocalDateTime? =
        when (extension.lowercase()) {
            "mov", "mp4" -> source.openReader().use { mvhd(it) }
            "avi" -> source.openReader().use { avi(it) }
            else -> null
        }

    /**
     * Značka a model foťáku z videa nebo sidecaru: Fuji MOV (text v `moov`), Nikon AVI (`nctg`),
     * Canon AVI (jen značka) a Sony XML (`modelName`). Co nejde zjistit, je `null`.
     */
    fun identity(source: FileSource, extension: String, sidecar: FileSource? = null): VideoIdentity = try {
        var make: String? = null
        var model: String? = null
        var created: LocalDateTime? = null
        when (extension.lowercase()) {
            "mov", "mp4" -> source.openReader().use { r ->
                val moov = findBox(r, 0, r.length, "moov")
                if (moov != null) {
                    val buf = ByteArray(minOf(moov.second - moov.first, 4L shl 20).toInt())
                    r.seek(moov.first)
                    r.readFully(buf)
                    val text = String(buf, Charsets.ISO_8859_1)
                    FUJI_MODEL.find(text)?.let { make = "Fujifilm"; model = it.groupValues[1].take(MAX_TEXT) }
                    if (make == null && "FUJIFILM" in text) make = "Fujifilm"
                }
            }
            "avi" -> source.openReader().use { r ->
                val buf = ByteArray(minOf(r.length, 65536L).toInt())
                r.readFully(buf)
                val text = String(buf, Charsets.ISO_8859_1)
                NIKON_MODEL.find(text)?.let { make = "Nikon"; model = it.value.take(MAX_TEXT) }
                if (make == null && "NIKON" in text) make = "Nikon"
                if (make == null && "Canon" in text) make = "Canon"
            }
        }
        if (sidecar != null) {
            val xml = sidecar.openStream().use { it.readNBytes(65536) }.toString(Charsets.UTF_8)
            XML_MODEL.find(xml)?.let { model = it.groupValues[1].take(MAX_TEXT) }
            XML_MAKE.find(xml)?.let { make = it.groupValues[1].take(MAX_TEXT) }
            XML_CREATED.find(xml)?.let { created = runCatching { LocalDateTime.parse(it.groupValues[1]) }.getOrNull() }
        }
        VideoIdentity(make, model, created)
    } catch (e: Exception) {
        VideoIdentity(null, null)
    }

    private fun mvhd(raf: RandomReader): LocalDateTime? {
        val moov = findBox(raf, 0, raf.length, "moov") ?: return null
        val mvhd = findBox(raf, moov.first, moov.second, "mvhd") ?: return null
        raf.seek(mvhd.first)
        val version = raf.readUnsignedByte()
        raf.skipBytes(3)
        val seconds = if (version == 1) raf.readLong() else raf.readInt().toLong() and 0xFFFFFFFFL
        if (seconds <= 0 || seconds > MAX_SECONDS) return null
        return EPOCH_1904.plusSeconds(seconds).takeIf { it.year in MIN_YEAR..MAX_YEAR }
    }

    /** Vrátí [začátek obsahu, konec obsahu] prvního boxu daného typu v rozsahu. */
    private fun findBox(raf: RandomReader, from: Long, to: Long, type: String): Pair<Long, Long>? {
        var pos = from
        var boxes = 0
        // Omezení počtu boxů: soubor z miliard drobných boxů by jinak zdržel čtení o minuty.
        while (pos + 8 <= to && boxes++ < MAX_BOXES) {
            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val name = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) {
                size = raf.readLong()
                header = 16
            } else if (size == 0L) {
                size = to - pos
            }
            if (size < header) return null
            val remaining = to - pos
            if (name == type) return (pos + header) to (if (size > remaining) to else pos + size)
            // Box delší než zbytek souboru: nelze pokračovat (a `pos + size` by mohlo přetéct).
            if (size > remaining) return null
            pos += size
        }
        return null
    }

    private fun avi(raf: RandomReader): LocalDateTime? {
        val buf = ByteArray(minOf(raf.length, 65536L).toInt())
        raf.readFully(buf)
        val text = String(buf, Charsets.ISO_8859_1)

        // Canon: chunk IDIT s textem "Fri Feb  3 15:02:06 2012"
        val i = text.indexOf("IDIT")
        if (i >= 0 && i + 8 < text.length) {
            val len = (buf[i + 4].toInt() and 0xFF) or ((buf[i + 5].toInt() and 0xFF) shl 8)
            val s = text.substring(i + 8, minOf(i + 8 + len, text.length))
                .trim('\u0000', '\n', ' ').replace(Regex("\\s+"), " ")
            runCatching { return LocalDateTime.parse(s, IDIT) }
        }
        // Nikon: text ve tvaru "2013:11:01 19:08:49" v hlavičce
        val m = EXIF_STYLE.find(text) ?: return null
        val (y, mo, d, h, mi, s) = m.destructured
        return runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()) }
            .getOrNull()
    }
}
