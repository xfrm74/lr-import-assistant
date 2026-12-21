package cz.soukr.lria

import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Obsah jedné zálohované dávky (`Pictures/lria-inbox/<dávka>/`) po dnech pro náhled při ověření zálohy.
 * Čas bere z názvu `YYYYMMDD_HHMMSS_…` (formát názvů appky), jinak z času změny souboru.
 */
object BatchContents {
    private val STAMP = Regex("^(\\d{4})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})_")
    private val MEDIA = setOf("jpg", "jpeg", "raf", "nef", "arw", "cr2", "dng", "mov", "mp4", "avi")

    fun timeOf(name: String, lastModified: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime =
        STAMP.find(name)?.destructured?.let { (y, mo, d, h, mi, s) ->
            runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()) }.getOrNull()
        } ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(lastModified), zone)

    /** Fotky a videa ve složce [dir] po dnech (nejnovější den první); chybějící složka dá prázdný seznam. */
    fun days(dir: File): List<Day> {
        val metas = dir.listFiles { f -> f.isFile && f.extension.lowercase() in MEDIA }.orEmpty().associate { f ->
            val file = SourceFile("${dir.name}/${f.name}", f.length(), f.lastModified(), LocalFileSource(f))
            file to Metadata(timeOf(f.name, f.lastModified()), TimeSource.MTIME, null)
        }
        return DayGroups.build(metas)
    }
}
