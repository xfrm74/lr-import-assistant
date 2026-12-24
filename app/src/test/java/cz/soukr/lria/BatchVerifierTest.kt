package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BatchVerifierTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun card(path: String, bytes: ByteArray, modified: Long): SourceFile {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        return SourceFile(path, bytes.size.toLong(), modified, LocalFileSource(f))
    }
    private fun crc(b: ByteArray) = BatchVerifier.crcOf(b.inputStream())

    @Test fun detectsMismatchMissingAndNotBackedUp() {
        val good = ByteArray(5000) { (it % 251).toByte() }
        val broken = ByteArray(5000) { if (it < 100) 0 else (it % 251).toByte() }   // na kartě správně, v záloze poškozené
        val files = listOf(
            card("DCIM/A.ARW", good, 100), card("DCIM/B.ARW", good, 110),
            card("DCIM/D.ARW", good, 112),                                           // nikdy nezazálohováno
        )
        val entries = listOf(
            VerifyEntry("DCIM/A.ARW", "a.arw", 5000, 100, crc(good)),
            VerifyEntry("DCIM/B.ARW", "b.arw", 5000, 110, crc(broken)),
            VerifyEntry("DCIM/C.ARW", "c.arw", 5000, 115, crc(good)),                // už není na kartě
        )
        val keys = entries.map { BatchVerifier.key(it.sourcePath, it.size) }.toSet()
        val r = BatchVerifier.verify(entries, files, keys, null)
        assertEquals(1, r.ok)
        assertEquals(listOf("DCIM/B.ARW (content differs from the backed-up copy, read 3 times)"), r.mismatch)
        assertEquals(listOf("DCIM/C.ARW"), r.missingOnCard)
        assertEquals(listOf("DCIM/D.ARW"), r.missingInBackup)
        assertTrue(!r.clean)
    }

    @Test fun checksInboxCopy() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        val files = listOf(card("DCIM/A.ARW", data, 100))
        val dir = File(tmp.root, "batch").also { it.mkdirs() }
        File(dir, "a.arw").writeBytes(data.copyOf().also { it[10] = 0 })
        val e = listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data)), VerifyEntry("DCIM/A.ARW", "gone.arw", 3000, 100, crc(data)))
        val r = BatchVerifier.verify(e, files, setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), dir)
        assertEquals(1, r.inboxMismatch.size)
        assertEquals(listOf("batch/gone.arw"), r.missingInInbox)
    }

    @Test fun cleanWhenEverythingMatches() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        val r = BatchVerifier.verify(
            listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data))),
            listOf(card("DCIM/A.ARW", data, 100)), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null,
        )
        assertTrue(r.clean)
    }

    @Test fun statisticsByModelAndExtension() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        val e = listOf(
            VerifyEntry("DCIM/A.ARW", "20261216_100837_0001_a7c.arw", 3000, 100, crc(data)),
            VerifyEntry("DCIM/B.JPG", "20261216_100838_0002_x100f.jpg", 3000, 101, crc(data)),
        )
        val r = BatchVerifier.verify(
            e, listOf(card("DCIM/A.ARW", data, 100), card("DCIM/B.JPG", data, 101)),
            e.map { BatchVerifier.key(it.sourcePath, it.size) }.toSet(), null,
        )
        assertEquals(setOf("a7c", "x100f"), r.stats.byModel.keys)
        assertEquals(setOf("arw", "jpg"), r.stats.byExtension.keys)
        assertEquals(6000L, r.stats.cardBytes)
        assertEquals("?", BatchVerifier.modelOf(null))
    }

    @Test fun unreadableFileIsReportedNotThrown() {
        val data = ByteArray(3000) { 5 }
        val broken = object : FileSource {
            override fun openReader(): RandomReader = throw java.io.IOException("I/O error")
            override fun openStream(): java.io.InputStream = throw java.io.IOException("I/O error")
        }
        val r = BatchVerifier.verify(
            listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data))),
            listOf(SourceFile("DCIM/A.ARW", 3000, 100, broken)), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null,
        )
        assertEquals(1, r.readErrors.size)
        assertEquals(2, r.stats.retries)
        assertEquals(0, r.ok)
        assertTrue(!r.clean)
    }

    @Test fun phoneOnlyCheckNeedsNoCard() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        val dir = File(tmp.root, "batch").also { it.mkdirs() }
        File(dir, "a.arw").writeBytes(data)
        File(dir, "b.arw").writeBytes(data.copyOf().also { it[10] = 0 })
        val entries = listOf("a.arw", "b.arw", "gone.arw").map { VerifyEntry("DCIM/$it", it, 3000, 100, crc(data)) }
        val r = BatchVerifier.verifyPhone(entries, dir)
        assertEquals(1, r.ok)
        assertEquals(3, r.checked)
        assertEquals(listOf("batch/b.arw (content differs from the log)"), r.inboxMismatch)
        assertEquals(listOf("batch/gone.arw"), r.missingInInbox)
        assertTrue(!r.clean)
        assertTrue(BatchVerifier.verifyPhone(entries.take(1), dir).clean)
        assertTrue(!BatchVerifier.verifyPhone(entries.takeLast(1), dir).clean)
    }

    @Test fun oneBadCardReadIsNotADifference() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        var reads = 0
        val flaky = object : FileSource {
            override fun openReader(): RandomReader = throw UnsupportedOperationException()
            override fun openStream(): java.io.InputStream =
                (if (reads++ == 0) data.copyOf().also { it[10] = 0 } else data).inputStream()
        }
        val r = BatchVerifier.verify(
            listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data))),
            listOf(SourceFile("DCIM/A.ARW", 3000, 100, flaky)), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null,
        )
        assertEquals(1, r.ok)
        assertEquals(listOf("DCIM/A.ARW (matched on read 2)"), r.badReads)
        assertTrue(r.clean)
    }

    @Test fun nothingComparedIsNotOk() {
        val e = listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, 1L))
        val r = BatchVerifier.verify(e, emptyList(), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null)
        assertEquals(0, r.checked)
        assertEquals(BatchVerifier.Verdict.INCOMPLETE, r.verdict)
        assertEquals(BatchVerifier.Verdict.INCOMPLETE, BatchVerifier.verifyPhone(emptyList(), tmp.root).verdict)
    }

    @Test fun lostCardStopsAfterThreeFilesAndDoesNotThrow() {
        // Zmizelý svazek hlásí Android i jinou výjimkou než IOException.
        val gone = object : FileSource {
            override fun openReader(): RandomReader = throw IllegalArgumentException("No root for 27C5")
            override fun openStream(): java.io.InputStream = throw IllegalArgumentException("No root for 27C5")
        }
        val entries = (1..5).map { VerifyEntry("DCIM/$it.ARW", "$it.arw", 3000, 100, 1L) }
        val r = BatchVerifier.verify(
            entries, entries.map { SourceFile(it.sourcePath, 3000, 100, gone) },
            entries.map { BatchVerifier.key(it.sourcePath, it.size) }.toSet(), null,
        )
        assertEquals(3, r.readErrors.size)
        assertEquals(2, r.notChecked)
        assertEquals(BatchVerifier.Verdict.PROBLEMS, r.verdict)
    }

    @Test fun unconfirmedDifferenceIsAReadError() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        var reads = 0
        val dying = object : FileSource {
            override fun openReader(): RandomReader = throw UnsupportedOperationException()
            override fun openStream(): java.io.InputStream =
                if (reads++ == 0) data.copyOf().also { it[10] = 0 }.inputStream() else throw java.io.IOException("EIO")
        }
        val r = BatchVerifier.verify(
            listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data))),
            listOf(SourceFile("DCIM/A.ARW", 3000, 100, dying)), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null,
        )
        assertTrue(r.mismatch.isEmpty())
        assertEquals(1, r.readErrors.size)
    }

    /** Čtečka se po výpadku opraví: soubor se dočte a dávka je v pořádku. */
    @Test fun continuesAfterTheCardComesBack() {
        val data = ByteArray(3000) { (it % 7 + 1).toByte() }
        var alive = false
        val source = object : FileSource {
            override fun openReader(): RandomReader = throw java.io.IOException("EIO")
            override fun openStream(): java.io.InputStream = if (alive) data.inputStream() else throw java.io.IOException("EIO")
        }
        fun run(recover: () -> Boolean) = BatchVerifier.verify(
            listOf(VerifyEntry("DCIM/A.ARW", "a.arw", 3000, 100, crc(data))),
            listOf(SourceFile("DCIM/A.ARW", 3000, 100, source)), setOf(BatchVerifier.key("DCIM/A.ARW", 3000)), null, recover = recover,
        )
        assertEquals(BatchVerifier.Verdict.PROBLEMS, run { false }.verdict)
        assertEquals(BatchVerifier.Verdict.OK, run { alive = true; true }.verdict)
    }
}
