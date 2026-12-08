package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/** Ověření na skutečných souborech z foťáků. Spouští se jen tam, kde existuje složka `samples/` (není v gitu). */
class SamplesTest {
    private val dir = listOf(File("../samples"), File("samples")).firstOrNull { it.isDirectory }

    private fun sample(name: String): File {
        assumeTrue("chybí samples/", dir != null)
        val f = File(dir, name)
        assumeTrue("chybí $name", f.exists())
        return f
    }

    private fun meta(f: File) = MetadataReader.read(SourceFile(f.name, f.length(), 0L, LocalFileSource(f)))

    @Test fun fujiRaf() {
        val m = meta(sample("20211016_114941_8845_x100f.RAF"))
        assertEquals(LocalDateTime.of(2021, 10, 16, 11, 49, 41), m.capturedAt)
        assertEquals("X100F", m.model)
        assertEquals(true, m.make?.contains("FUJI", ignoreCase = true))
    }

    @Test fun nikonNef() {
        val m = meta(sample("20210213_025408_6546_D90.NEF"))
        assertEquals(LocalDateTime.of(2021, 2, 13, 2, 54, 8), m.capturedAt)
        assertEquals("NIKON D90", m.model)
    }

    @Test fun canonCr2() {
        val m = meta(sample("20120309_105112_1886_G9.CR2"))
        assertEquals(LocalDateTime.of(2012, 3, 9, 10, 51, 12), m.capturedAt)
        assertEquals("Canon PowerShot G9", m.model)
    }

    @Test fun sonyArw() {
        val m = meta(sample("20260901-103058-00666-a7c.arw"))
        assertEquals(LocalDateTime.of(2026, 9, 1, 10, 30, 58), m.capturedAt)
        assertEquals("ILCE-7CM2", m.model)
    }

    @Test fun fujiMov() {
        val m = meta(sample("20190127_131148_2609_x100f.MOV"))
        assertEquals(LocalDateTime.of(2019, 1, 27, 13, 11, 48), m.capturedAt)   // místní čas, ne UTC
        assertEquals("X100F", m.model)
    }

    @Test fun nikonAvi() {
        val m = meta(sample("20131101_190850_5015_D90.AVI"))
        assertEquals(LocalDateTime.of(2013, 11, 1, 19, 8, 49), m.capturedAt)
        assertEquals("NIKON D90", m.model)
    }

    @Test fun canonAviHasBrandOnly() {
        val m = meta(sample("20120203_150206_1854_G9.AVI"))
        assertEquals(LocalDateTime.of(2012, 2, 3, 15, 2, 6), m.capturedAt)
        assertEquals(null, m.model)
        assertEquals("Canon", m.make)
    }

    @Test fun defaultSlugsMapToRealModels() {
        val store = SlugStore(MemoryStore())
        assertEquals("x100f", store.slugFor(meta(sample("20211016_114941_8845_x100f.RAF")).model))
        assertEquals("d90", store.slugFor(meta(sample("20210213_025408_6546_D90.NEF")).model))
        assertEquals("g9", store.slugFor(meta(sample("20120309_105112_1886_G9.CR2")).model))
        assertEquals("a7c", store.slugFor(meta(sample("20260901-103058-00666-a7c.arw")).model))
    }
}
