package cz.soukr.lrrenamer

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.Executors

enum class TimeSource { EXIF, CONTAINER, MTIME }

/**
 * [readError] je vyplněné, jen když čtení selhalo výjimkou (i po opakování). Pak je [capturedAt]
 * jen náhradní čas z mtime a soubor se podle něj nesmí pojmenovat.
 */
data class Metadata(
    val capturedAt: LocalDateTime,
    val source: TimeSource,
    val model: String?,
    val readError: String? = null,
    val make: String? = null,
)

object MetadataReader {
    /** Soubor bez metadat je v pořádku (čas z mtime); výjimka se zopakuje a pak nahlásí v `readError`. */
    fun read(file: SourceFile, zone: ZoneId = ZoneId.systemDefault(), attempts: Int = 3): Metadata {
        val ext = file.extension.lowercase()
        val mtime = LocalDateTime.ofInstant(Instant.ofEpochMilli(file.lastModified), zone)
        var error: String? = null
        repeat(attempts) {
            try {
                if (Media.isVideo(ext)) {
                    val time = VideoReader.creationTimeOrThrow(file.source, ext)
                    val id = VideoReader.identity(file.source, ext, file.sidecar)
                    return if (time != null) Metadata(time, TimeSource.CONTAINER, id.model, make = id.make)
                    else Metadata(mtime, TimeSource.MTIME, id.model, make = id.make)
                }
                val exif = ExifReader.readOrThrow(file.source)
                exif?.dateTimeOriginal?.let { return Metadata(it, TimeSource.EXIF, exif.model, make = exif.make) }
                return Metadata(mtime, TimeSource.MTIME, exif?.model, make = exif?.make)
            } catch (e: Exception) {
                error = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
        return Metadata(mtime, TimeSource.MTIME, null, readError = error)
    }

    /** Přečte metadata všech souborů ve více vláknech (SAF má velkou režii na jeden soubor). */
    fun readAll(
        files: List<SourceFile>,
        threads: Int = 6,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        reader: (SourceFile) -> Metadata = { read(it) },
    ): Map<SourceFile, Metadata> {
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val done = java.util.concurrent.atomic.AtomicInteger()
            val futures = files.map { f ->
                pool.submit(Callable {
                    val m = reader(f)
                    onProgress(done.incrementAndGet(), files.size)
                    f to m
                })
            }
            return futures.associate { it.get() }
        } finally {
            pool.shutdown()
        }
    }
}
