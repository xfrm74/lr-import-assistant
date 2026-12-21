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

    @Test fun duplicatesAndJunkAreNotCounted() {
        val dmesg = "[94909.28] usb 2-1: USB disconnect, device number 4"
        val junk = "/data/data/x/f.csv.bz2=" + "QlpoOTFBWSZTWSkwEQ4G".repeat(50)
        val r = BugReportAnalyzer.scan("x", sequenceOf(dmesg, dmesg, dmesg, junk, "text with eio inside", "read failed: EIO (I/O error)"))
        assertEquals(1, r.counts["USB reset / disconnect"])
        assertEquals(1, r.counts["I/O error on disk"])
    }

    @Test fun dumpsysSectionsAreExtracted() {
        val r = BugReportAnalyzer.scan("x", sequenceOf(
            "DUMP OF SERVICE usb:", "  current_mode: host", "  unrelated", "  power_role: sink",
            "-------------------------------------------------------------------------------",
            "DUMP OF SERVICE battery:", "Current Battery Service state:", "  USB powered: false", "  level: 82", "  voltage: 4162",
        ))
        assertEquals(listOf("current_mode: host", "power_role: sink"), r.sections["dumpsys usb"])
        assertTrue(r.sections["dumpsys battery"]!!.contains("USB powered: false"))
    }

    @Test fun listsFoldersAndZipsByContent() {
        val root = kotlin.io.path.createTempDirectory("dl").toFile()
        try {
            // Rozbalená složka s jiným názvem než bugreport (např. po sdílení).
            val dir = java.io.File(root, "DOC-20261221-WA0001").apply { mkdirs() }
            java.io.File(dir, "bugreport-x.txt").writeText("usb usb2-port1: warm reset\n")
            java.io.File(dir, "FS").mkdirs(); java.io.File(dir, "FS/other.txt").writeText("sd 0:0:0:0: Unit Attention\n")
            dir.setLastModified(5_000); java.io.File(dir, "bugreport-x.txt").setLastModified(5_000)
            // Zip s hlášením a zip bez něj.
            val z = java.io.File(root, "reports/b.zip").apply { parentFile.mkdirs() }
            ZipOutputStream(z.outputStream()).use { o -> o.putNextEntry(ZipEntry("dumpstate-1.txt")); o.write("usb usb2-port1: warm reset\n".toByteArray()); o.closeEntry() }
            z.setLastModified(9_000)
            ZipOutputStream(java.io.File(root, "photos.zip").outputStream()).use { o -> o.putNextEntry(ZipEntry("a.jpg")); o.write(1); o.closeEntry() }
            java.io.File(root, "notes.txt").writeText("nothing")
            val list = BugReportAnalyzer.list(root)
            assertEquals(listOf("reports/b.zip", "DOC-20261221-WA0001/"), list.map { it.label })
            assertEquals(1, BugReportAnalyzer.analyse(list[0]).total)
            val folder = BugReportAnalyzer.analyse(list[1])
            assertEquals(2, folder.total)
            assertTrue(folder.file.contains("2 files"))
        } finally { root.deleteRecursively() }
    }
}
