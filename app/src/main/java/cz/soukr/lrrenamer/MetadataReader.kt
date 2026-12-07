package cz.soukr.lrrenamer

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

enum class TimeSource { EXIF, CONTAINER, MTIME }

data class Metadata(val capturedAt: LocalDateTime, val source: TimeSource, val model: String?)

object MetadataReader {
    private val VIDEO = setOf("mov", "mp4", "avi")

    fun read(file: SourceFile, zone: ZoneId = ZoneId.systemDefault()): Metadata {
        val ext = file.extension.lowercase()
        if (ext in VIDEO) {
            VideoReader.creationTime(file.source, ext)?.let { return Metadata(it, TimeSource.CONTAINER, null) }
        } else {
            val exif = ExifReader.read(file.source)
            exif?.dateTimeOriginal?.let { return Metadata(it, TimeSource.EXIF, exif.model) }
        }
        val mtime = LocalDateTime.ofInstant(Instant.ofEpochMilli(file.lastModified), zone)
        return Metadata(mtime, TimeSource.MTIME, null)
    }
}
