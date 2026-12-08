package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class MetadataCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cache get() = MetadataCache(File(tmp.root, "cache"))
    private val t = LocalDateTime.of(2026, 9, 1, 10, 30, 58)

    private fun src(path: String, size: Long = 100, modified: Long = 5) =
        SourceFile(path, size, modified, LocalFileSource(File("/card/$path")))

    @Test fun roundTripKeepsAllFieldsIncludingNulls() {
        val e1 = MetadataCache.Entry("a/1.ARW", 10, 20, Metadata(t, TimeSource.EXIF, "ILCE-7CM2", make = "SONY"))
        val e2 = MetadataCache.Entry("a/2.MP4", 11, 21, Metadata(t, TimeSource.CONTAINER, null))
        cache.save("3E87-88F2", listOf(e1, e2))
        val back = cache.load("3E87-88F2")
        assertEquals(e1, back["a/1.ARW"])
        assertEquals(e2, back["a/2.MP4"])
    }

    @Test fun unknownCardAndCorruptFileGiveEmpty() {
        assertTrue(cache.load("NOPE").isEmpty())
        File(tmp.root, "cache").mkdirs()
        File(tmp.root, "cache/BAD.tsv").writeText("garbage\nline")
        assertTrue(cache.load("BAD").isEmpty())
    }

    @Test fun secondRunReadsNothingWhenUnchanged() {
        val files = (1..5).map { src("DCIM/100/F$it.ARW") }
        var reads = 0
        val reader = { _: SourceFile -> reads++; Metadata(t, TimeSource.EXIF, "X") }
        val first = CachedMetadata.readAll("U", files, cache, reader = reader)
        assertEquals(5, first.read)
        assertEquals(5, reads)
        val second = CachedMetadata.readAll("U", files, cache, reader = reader)
        assertEquals(5, second.reused)
        assertEquals(0, second.read)
        assertEquals(5, reads)          // nic se znovu nečetlo
        assertEquals(5, second.metas.size)
    }

    @Test fun onlyNewOrChangedFilesAreReread() {
        val a = src("DCIM/100/A.ARW")
        val b = src("DCIM/100/B.ARW")
        val reads = mutableListOf<String>()
        val reader = { f: SourceFile -> reads += f.relativePath; Metadata(t, TimeSource.EXIF, "X") }
        CachedMetadata.readAll("U", listOf(a, b), cache, reader = reader)
        reads.clear()
        val bChanged = src("DCIM/100/B.ARW", size = 999)         // jiná velikost = jiný soubor
        val c = src("DCIM/100/C.ARW")                              // nový soubor
        val r = CachedMetadata.readAll("U", listOf(a, bChanged, c), cache, reader = reader)
        assertEquals(setOf("DCIM/100/B.ARW", "DCIM/100/C.ARW"), reads.toSet())
        assertEquals(1, r.reused)
    }

    @Test fun changedModifiedTimeForcesReread() {
        var reads = 0
        val reader = { _: SourceFile -> reads++; Metadata(t, TimeSource.EXIF, "X") }
        CachedMetadata.readAll("U", listOf(src("a.ARW", modified = 1)), cache, reader = reader)
        CachedMetadata.readAll("U", listOf(src("a.ARW", modified = 2)), cache, reader = reader)
        assertEquals(2, reads)
    }

    @Test fun readErrorsAreNeverCached() {
        var reads = 0
        val reader = { _: SourceFile -> reads++; Metadata(t, TimeSource.MTIME, null, readError = "IOException") }
        val f = listOf(src("a.ARW"))
        CachedMetadata.readAll("U", f, cache, reader = reader)
        CachedMetadata.readAll("U", f, cache, reader = reader)
        assertEquals(2, reads)          // chyba se zkusí při dalším spuštění znovu
        assertNull(CachedMetadata.lookup(cache.load("U"), f.single()))
    }

    @Test fun clearForcesFullReread() {
        var reads = 0
        val reader = { _: SourceFile -> reads++; Metadata(t, TimeSource.EXIF, "X") }
        val f = listOf(src("a.ARW"))
        CachedMetadata.readAll("U", f, cache, reader = reader)
        cache.clear("U")
        CachedMetadata.readAll("U", f, cache, reader = reader)
        assertEquals(2, reads)
    }
}
