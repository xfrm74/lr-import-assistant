package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class CardPreviewTest {
    private fun src(name: String) = SourceFile("DCIM/100/$name", 1, 0, LocalFileSource(File("/card/DCIM/100/$name")))
    private val t = LocalDateTime.of(2026, 9, 1, 10, 30, 58)

    @Test fun groupsByExtensionAndReadsOnlySamples() {
        val files = (1..9).map { src("DSC0000$it.ARW") } + (1..2).map { src("_DSC000$it.NEF") }
        val scan = CardScan(FileNode(File("/card")), files)
        var reads = 0
        val out = CardPreview.build(scan, 3) { f ->
            reads++
            Metadata(t, TimeSource.EXIF, if (f.extension == "ARW") "ILCE-7CM2" else "NIKON D750")
        }
        assertEquals(8, reads)   // ARW: první 3 + poslední 3 z 9, NEF: oba
        assertTrue(out.contains(".ARW: 9 souborů"))
        assertTrue(out.contains(".NEF: 2 souborů"))
        assertTrue(out.contains("2026/2026-09-01/20260901_103058_0001_ilce-7cm2.arw"))
    }
}
