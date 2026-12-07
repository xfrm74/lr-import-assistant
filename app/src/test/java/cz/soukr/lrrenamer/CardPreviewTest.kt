package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class CardPreviewTest {
    private fun src(name: String) = SourceFile("DCIM/100/$name", 1, 0, LocalFileSource(File("/card/DCIM/100/$name")))
    private val t = LocalDateTime.of(2026, 9, 1, 10, 30, 58)

    @Test fun groupsByModelAndLimitsSamples() {
        val files = (1..5).map { src("DSC0000$it.ARW") } + (1..2).map { src("_DSC000$it.NEF") }
        val scan = CardScan(FileNode(File("/card")), files)
        val out = CardPreview.build(scan, 3) { f ->
            Metadata(t, TimeSource.EXIF, if (f.extension == "ARW") "ILCE-7CM2" else "NIKON D750")
        }
        assertTrue(out.contains("ILCE-7CM2: 5 souborů"))
        assertTrue(out.contains("NIKON D750: 2 souborů"))
        assertEquals(3, out.lines().count { it.contains("ARW →") })
        assertTrue(out.contains("2026/2026-09-01/20260901_103058_0001_ilce-7cm2.arw"))
    }
}
