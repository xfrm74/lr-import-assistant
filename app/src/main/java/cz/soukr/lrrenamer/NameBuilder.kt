package cz.soukr.lrrenamer

import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object Slug {
    /** Malá písmena, číslice a pomlčky; `null`, pokud nic nezbyde. */
    fun normalize(input: String): String? {
        val ascii = Normalizer.normalize(input.trim().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return ascii.replace(Regex("[\\s_]+"), "-")
            .replace(Regex("[^a-z0-9-]"), "")
            .trim('-')
            .takeIf { it.isNotEmpty() }
    }
}

object FrameNumber {
    /** Poslední 4 číslice z posledního bloku číslic v názvu: DSCF5086 → 5086, DSC01234 → 1234. */
    fun parse(fileName: String): String? {
        val base = fileName.substringBeforeLast('.')
        val digits = Regex("\\d+").findAll(base).lastOrNull()?.value ?: return null
        return digits.takeLast(4).padStart(4, '0')
    }
}

object Media {
    private val VIDEO = setOf("mov", "mp4", "avi")
    fun isVideo(extension: String) = extension.lowercase() in VIDEO
}

object NameBuilder {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** `20190827_153012_5086_x100f.jpg` */
    fun fileName(capturedAt: LocalDateTime, frame: String, slug: String, extension: String): String =
        "${STAMP.format(capturedAt)}_${frame}_${slug}.${extension.lowercase()}"

    /** Video: jen čas, bez čísla snímku a slugu: `20190827_153012.mov` */
    fun videoFileName(capturedAt: LocalDateTime, extension: String): String =
        "${STAMP.format(capturedAt)}.${extension.lowercase()}"

    /** Název podle druhu souboru: video bez slugu a čísla, ostatní podle specifikace. */
    fun forFile(capturedAt: LocalDateTime, frame: String, slug: String?, extension: String): String =
        if (Media.isVideo(extension)) videoFileName(capturedAt, extension)
        else fileName(capturedAt, frame, requireNotNull(slug) { "chybí slug" }, extension)

    /** `2019/2019-08-27` */
    fun directory(capturedAt: LocalDateTime): String =
        "${capturedAt.year}/${DAY.format(capturedAt)}"
}
