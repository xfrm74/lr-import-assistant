package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BugReportAnalyzerTest {
    private val lines = listOf(
        "12-21 11:12:30 kernel: usb 2-1: reset SuperSpeed USB device number 3 using xhci-hcd",
        "12-21 11:12:30 kernel: usb usb2-port1: warm reset",
        "12-21 11:12:31 kernel: sd 0:0:0:0: [sda] tag#1 Unit Attention ASC=0x28",
        "12-21 11:12:32 kernel: blk_update_request: I/O error, dev sda, sector 123",
        "12-21 11:12:33 vold: Volume public:8,97 read-only mount",
        "12-21 11:12:34 unrelated line",
    )

    @Test fun findsKinds() {
        val r = BugReportAnalyzer.scan("x", lines.asSequence())
        assertEquals(6, r.lines)
        assertEquals(5, r.total)
        assertTrue(r.text().contains("warm reset"))
        assertTrue(r.text().contains("Unit Attention"))
    }

    @Test fun nothingFound() {
        val r = BugReportAnalyzer.scan("x", sequenceOf("hello", "world"))
        assertEquals(0, r.total)
        assertEquals("no matching lines", r.summary())
    }

    @Test fun readsZipAndPlainText() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("bugreport-1.txt")); z.write(lines.joinToString("\n").toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("img.png")); z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
        }
        assertEquals(5, BugReportAnalyzer.analyse("a.zip", bos.toByteArray().inputStream()).total)
        assertEquals(5, BugReportAnalyzer.analyse("a.txt", lines.joinToString("\n").toByteArray().inputStream()).total)
    }

    @Test fun alertOnlyWhileActive() {
        assertFalse(DisconnectAlert.shouldAlert(null))
        assertTrue(DisconnectAlert.shouldAlert(ImportProgress(Phase.COPYING)))
        assertFalse(DisconnectAlert.shouldAlert(ImportProgress(Phase.FINISHED)))
    }

    @Test fun latestFromFolderTreeScansExtractedFolder() {
        val root = kotlin.io.path.createTempDirectory("dl").toFile()
        try {
            val old = java.io.File(root, "bugreport-old.txt").apply { writeText("nothing"); setLastModified(1_000) }
            val dir = java.io.File(root, "x/bugreport-new").apply { mkdirs() }
            java.io.File(dir, "bugreport-new.txt").writeText("usb usb2-port1: warm reset\n")
            java.io.File(dir, "sub").mkdirs()
            java.io.File(dir, "sub/dumpstate_log.txt").writeText("sd 0:0:0:0: Unit Attention\n")
            java.io.File(dir, "bugreport-new.txt").setLastModified(5_000)
            java.io.File(dir, "sub/dumpstate_log.txt").setLastModified(6_000)   // nejnovější je v podsložce: stejně se projde celá složka
            assertEquals("dumpstate_log.txt", BugReportAnalyzer.latest(root)?.name)
            val r = BugReportAnalyzer.analyseLatest(root)!!
            assertEquals(2, r.total)
            assertTrue(old.exists())
            assertEquals(null, BugReportAnalyzer.analyseLatest(java.io.File(root, "none")))
        } finally { root.deleteRecursively() }
    }
}
