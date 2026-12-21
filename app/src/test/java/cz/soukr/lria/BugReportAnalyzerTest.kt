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
        "[94909.28] usb 2-1: USB disconnect, device number 4",
        "[95088.40] usb usb2-port1: do warm reset, full device",
        "[94685.85] sd 2:0:0:0: [sdf] tag#0 device offline or changed",
        "[94685.86] I/O error, dev sdf, sector 387016 op 0x0:(READ)",
        "12-21 11:29:16.451 StorageManagerService: [BAD_REMOVAL_USB] Bad Removal",
        "unrelated line",
    )

    @Test fun findingsAndCounts() {
        val r = BugReportAnalyzer.scan(lines.asSequence())
        assertEquals(6, r.lines)
        assertEquals(5, r.total)
        val t = r.text()
        assertTrue(t.contains("USB link: 2 reset/disconnect lines from [94909.28] to [95088.40]"))
        assertTrue(t.contains("Disk went offline: 1 lines at [94685.85]"))
    }

    @Test fun nothingFound() {
        val r = BugReportAnalyzer.scan(sequenceOf("hello", "world"))
        assertEquals(0, r.total)
        assertEquals("no matching lines", r.summary())
        assertTrue(r.text().contains("USB link: no reset or disconnect in the log"))
    }

    @Test fun longRunsAreShortened() {
        val many = (1..100).map { "[$it.0] sd 2:0:0:0: [sdf] tag#0 device offline or changed $it" }
        val t = BugReportAnalyzer.scan(many.asSequence()).text()
        assertTrue(t.contains("… 95 more …"))
        assertTrue(t.contains("offline or changed 1\n"))
        assertTrue(t.contains("offline or changed 100\n"))
        assertFalse(t.contains("offline or changed 50\n"))
    }

    @Test fun duplicatesAndJunkAreNotCounted() {
        val dmesg = "[94909.28] usb 2-1: USB disconnect, device number 4"
        val junk = "/data/data/x/f.csv.bz2=" + "QlpoOTFBWSZTWSkwEQ4G".repeat(50)
        val r = BugReportAnalyzer.scan(sequenceOf(dmesg, dmesg, dmesg, junk, "text with eio inside", "read failed: EIO (I/O error)"))
        assertEquals(1, r.total)
    }

    @Test fun sameKernelLineInTwoFormatsCountsOnce() {
        val r = BugReportAnalyzer.scan(sequenceOf(
            "[104925.277260] [4:binder:10151_10:23187] sd 1:0:0:0: [sdf] tag#0 device offline or changed",
            "<3>[104925.277260][T23187] sd 1:0:0:0: [sdf] tag#0 device offline or changed",
        ))
        assertEquals(1, r.total)
    }

    @Test fun volumeKindIgnoresSettingsNoise() {
        val r = BugReportAnalyzer.scan(sequenceOf(
            "12-21 14:56:11.415 W Settings: Setting airplane_mode_on has moved ... returning read-only value.",
            "verity 0 16408 1 254:146 sha256 restart_on_corruption",
            "[104925.321441] [0: reader-events:32654] exFAT-fs (sdf1[8:81]): Filesystem has been set read-only",
            "12-21 14:58:16.775 D StorageNotification: USB MEMORY Mounted as Read-Only UEVENT.",
        ))
        assertEquals(2, r.total)
    }

    @Test fun chainFromWarmResetToOffline() {
        val t = BugReportAnalyzer.scan(sequenceOf(
            "[104913.214198] [0:kworker/0:4:27404] usb usb2-port1: do warm reset, full device",
            "[104925.277079] [3:usb-storage: 2152] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0",
        )).text()
        assertTrue(t.contains("Chain: USB link warm reset [104913.214198] → disk offline [104925.277079] (+12.1 s)"))
    }

    @Test fun dumpsysSectionsAreExtracted() {
        val t = BugReportAnalyzer.scan(sequenceOf(
            "DUMP OF SERVICE usb:", "  current_mode: host", "  unrelated", "  power_role: sink",
            "-------------------------------------------------------------------------------",
            "DUMP OF SERVICE battery:", "Current Battery Service state:", "  USB powered: false", "  level: 82",
        )).text()
        assertTrue(t.contains("== dumpsys usb\ncurrent_mode: host\npower_role: sink\n"))
        assertTrue(t.contains("USB powered: false"))
        assertFalse(t.contains("unrelated"))
    }

    @Test fun readsZipAndPlainText() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("bugreport-1.txt")); z.write(lines.joinToString("\n").toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("img.png")); z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
        }
        assertEquals(5, BugReportAnalyzer.analyse(bos.toByteArray().inputStream()).total)
        assertEquals(5, BugReportAnalyzer.analyse(lines.joinToString("\n").toByteArray().inputStream()).total)
    }

    @Test fun fullExtractKeepsMoreThanTheSummary() {
        val many = (1..100).map { "[$it.0] sd 2:0:0:0: [sdf] tag#0 device offline or changed $it" }
        val r = BugReportAnalyzer.scan(many.asSequence())
        val full = r.fullText()
        assertTrue(full.contains("offline or changed 50\n"))
        assertTrue(full.contains("offline or changed 100\n"))
        assertFalse(r.text().contains("offline or changed 50\n"))
    }

    @Test fun fullExtractIsCapped() {
        val many = (1..700).map { "[$it.0] I/O error, dev sdf, sector $it" }
        val full = BugReportAnalyzer.scan(many.asSequence()).fullText()
        assertTrue(full.contains("showing first ${BugReportAnalyzer.MAX_ALL}"))
    }
}
