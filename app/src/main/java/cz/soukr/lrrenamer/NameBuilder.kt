package cz.soukr.lrrenamer

import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object Slug {
    /** Nejdelší slug v názvu souboru (delší název by mohl přesáhnout limit souborového systému). */
    const val MAX_LENGTH = 32

    /** Malá písmena, číslice a pomlčky; `null`, pokud nic nezbyde. [maxLen] zkrátí výsledek. */
    fun normalize(input: String, maxLen: Int = Int.MAX_VALUE): String? {
        val ascii = Normalizer.normalize(input.trim().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return ascii.replace(Regex("[\\s_]+"), "-")
            .replace(Regex("[^a-z0-9-]"), "")
            .take(maxLen)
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

    /** `2019/2019-08-27` */
    fun directory(capturedAt: LocalDateTime): String =
        "${capturedAt.year}/${DAY.format(capturedAt)}"
}
