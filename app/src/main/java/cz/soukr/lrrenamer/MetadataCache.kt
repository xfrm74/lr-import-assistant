package cz.soukr.lrrenamer

import java.io.File
import java.time.LocalDateTime

/**
 * Uložená metadata souborů z karty, po jedné kartě (podle UUID). Platí, dokud sedí cesta, velikost
 * a čas změny souboru; nový nebo změněný soubor se přečte znovu. Chyby čtení se neukládají.
 */
class MetadataCache(private val dir: File) {

    data class Entry(val path: String, val size: Long, val modified: Long, val meta: Metadata)

    private fun file(uuid: String) = File(dir, uuid.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".tsv")

    fun load(uuid: String): Map<String, Entry> {
        val f = file(uuid)
        if (!f.isFile) return emptyMap()
        val lines = try { f.readLines() } catch (e: Exception) { return emptyMap() }
        if (lines.firstOrNull() != HEADER && lines.firstOrNull() != OLD_HEADER) return emptyMap()
        return lines.drop(1).mapNotNull(::parse).associateBy { it.path }
    }

    fun save(uuid: String, entries: Collection<Entry>) {
        dir.mkdirs()
        val tmp = File(dir, file(uuid).name + ".tmp")
        tmp.writeText((listOf(HEADER) + entries.map(::format)).joinToString("\n"))
        tmp.renameTo(file(uuid))
    }

    fun clear(uuid: String) { file(uuid).delete() }

    private fun format(e: Entry): String = listOf(
        e.path, e.size, e.modified, e.meta.capturedAt, e.meta.source.name, e.meta.model.orEmpty(), e.meta.make.orEmpty(),
    ).joinToString("\t") { it.toString().replace('\t', ' ').replace('\n', ' ') }

    private fun parse(line: String): Entry? = try {
        val p = line.split('\t')
        if (p.size < 7) null else Entry(
            p[0], p[1].toLong(), p[2].toLong(),
            Metadata(LocalDateTime.parse(p[3]), TimeSource.valueOf(p[4]), p[5].ifEmpty { null }, make = p[6].ifEmpty { null }),
        )
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val HEADER = "lria-metadata-v1"
        /** Dřívější značka souboru (appka se jmenovala LR Renamer); čte se dál, nová cache se zapisuje s novou. */
        const val OLD_HEADER = "lr-renamer-metadata-v1"
    }
}

/** Čtení metadat všech souborů s využitím [MetadataCache]: čte se jen to, co v cache není nebo se změnilo. */
object CachedMetadata {
    data class Result(val metas: Map<SourceFile, Metadata>, val reused: Int, val read: Int)

    fun lookup(cached: Map<String, MetadataCache.Entry>, f: SourceFile): Metadata? =
        cached[f.relativePath]?.takeIf { it.size == f.size && it.modified == f.lastModified }?.meta

    fun readAll(
        uuid: String,
        files: List<SourceFile>,
        cache: MetadataCache,
        threads: Int = 6,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        reader: (SourceFile) -> Metadata = { MetadataReader.read(it) },
    ): Result {
        val cached = cache.load(uuid)
        val hits = files.mapNotNull { f -> lookup(cached, f)?.let { f to it } }.toMap()
        val misses = files.filter { it !in hits }
        val fresh = if (misses.isEmpty()) emptyMap()
        else MetadataReader.readAll(misses, threads, onProgress, reader)

        val all = hits + fresh
        // Uložit jen to, co se přečetlo bez chyby; seznam odpovídá aktuálnímu obsahu karty.
        cache.save(uuid, files.mapNotNull { f ->
            all[f]?.takeIf { it.readError == null }?.let { MetadataCache.Entry(f.relativePath, f.size, f.lastModified, it) }
        })
        return Result(files.associateWith { all.getValue(it) }, hits.size, misses.size)
    }
}
