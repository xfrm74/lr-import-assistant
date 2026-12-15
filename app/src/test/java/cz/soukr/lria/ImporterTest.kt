package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

class ImporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val log = MemoryImportLog()
    private val inbox get() = File(tmp.root, "inbox")
    private val importer get() = Importer(inbox, log) { 1000L }

    /** Zdroj v souboru na disku, aby šel číst otisk i stream. */
    private fun planned(bytes: ByteArray, name: String? = "20260901_100000_0391_a7c.arw", problem: String? = null): PlannedFile {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        val src = SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, LocalFileSource(f))
        return PlannedFile(src, name, TimeSource.EXIF, "X", problem)
    }

    private fun run(uuid: String, batch: String, p: PlannedFile): ImportOutcome {
        val c = importer.analyze(p)
        return importer.copy(uuid, batch, c)
    }

    @Test fun copiesIntoBatchFolderAndLogsEverything() {
        val bytes = ByteArray(1000) { it.toByte() }
        assertEquals(ImportOutcome.Copied, run("UUID", "20260908-010000", planned(bytes)))
        val dest = File(inbox, "20260908-010000/20260901_100000_0391_a7c.arw")
        assertEquals(1000, dest.length())
        assertFalse(File(dest.path + ".part").exists())
        val e = log.entries.single()
        assertEquals("UUID", e.cardUuid)
        assertEquals("DCIM/100/A.ARW", e.sourcePath)
        assertEquals("20260908-010000", e.batch)
        assertEquals("20260901_100000_0391_a7c.arw", e.destName)
        assertEquals(ImportStatus.COPIED, e.status)
        assertTrue(e.crc != null && e.fingerprint != null)
    }

    @Test fun sameFileOnLaterRunIsDuplicateEvenIfInboxWasEmptied() {
        val bytes = ByteArray(5000) { (it * 7).toByte() }
        run("UUID", "20260908-010000", planned(bytes))
        inbox.deleteRecursively()                       // uživatel inbox po importu do LR smazal
        assertEquals(ImportOutcome.Duplicate, run("UUID", "20260909-020000", planned(bytes)))
        assertFalse(inbox.exists())                     // žádná prázdná dávka
        assertEquals(1, log.entries.size)
    }

    @Test fun duplicateIsRecognizedAcrossCards() {
        val bytes = ByteArray(5000) { (it * 3).toByte() }
        run("AAAA", "20260908-010000", planned(bytes))
        assertEquals(ImportOutcome.Duplicate, run("BBBB", "20260909-020000", planned(bytes)))
    }

    @Test fun sameNameAndSizeButDifferentContentIsNotSkipped() {
        val a = ByteArray(5000) { 1 }
        val b = ByteArray(5000) { 2 }           // stejná velikost, jiný obsah
        run("UUID", "20260908-010000", planned(a))
        assertEquals(ImportOutcome.Copied, run("UUID", "20260909-020000", planned(b)))
        assertEquals(2, log.entries.count { it.status == ImportStatus.COPIED })
    }

    @Test fun fingerprintCoversTailOfLargeFile() {
        val a = ByteArray(1_000_000) { 1 }
        val b = a.copyOf().also { it[999_999] = 9 }     // liší se jen poslední bajt
        val fa = Fingerprint.compute(LocalFileSource(tmp.newFile().also { it.writeBytes(a) }))
        val fb = Fingerprint.compute(LocalFileSource(tmp.newFile().also { it.writeBytes(b) }))
        assertNotEquals(fa, fb)
    }

    @Test fun neverOverwritesWithinBatch() {
        val dest = File(inbox, "20260908-010000/20260901_100000_0391_a7c.arw")
        dest.parentFile.mkdirs()
        dest.writeBytes(byteArrayOf(9, 9))
        val out = run("UUID", "20260908-010000", planned(byteArrayOf(1, 2, 3)))
        assertTrue(out is ImportOutcome.Failed)
        assertEquals(listOf<Byte>(9, 9), dest.readBytes().toList())
        assertEquals(ImportStatus.ERROR, log.entries.single().status)
    }

    @Test fun failedCopyLeavesNoPartFileAndIsNotDuplicateNextTime() {
        val good = byteArrayOf(1, 2, 3)
        val f = tmp.newFile().also { it.writeBytes(good) }
        val flaky = object : FileSource {
            override fun openReader() = LocalFileSource(f).openReader()
            override fun openStream(): InputStream = object : InputStream() {
                override fun read(): Int = throw IOException("karta odpojena")
                override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("karta odpojena")
            }
        }
        val p = PlannedFile(SourceFile("DCIM/100/A.ARW", 3, 5L, flaky), "x.arw", TimeSource.EXIF, "X")
        assertTrue(run("UUID", "B1", p) is ImportOutcome.Failed)
        assertFalse(File(inbox, "B1/x.arw.part").exists())
        assertFalse(File(inbox, "B1/x.arw").exists())
        val ok = PlannedFile(SourceFile("DCIM/100/A.ARW", 3, 5L, LocalFileSource(f)), "x.arw", TimeSource.EXIF, "X")
        assertEquals(ImportOutcome.Copied, run("UUID", "B2", ok))
    }

    @Test fun fileStartingWithZeroBytesIsRejected() {
        val bad = ByteArray(200_000) { if (it < 65536) 0 else (it % 251).toByte() }
        val out = run("UUID", "B1", planned(bad))
        assertTrue(out is ImportOutcome.Failed)
        assertFalse(File(inbox, "B1/20260901_100000_0391_a7c.arw").exists())
        assertFalse(File(inbox, "B1/20260901_100000_0391_a7c.arw.part").exists())
        assertEquals(ImportStatus.ERROR, log.entries.single().status)
    }

    @Test fun cancellationRemovesPartFile() {
        val p = planned(ByteArray(3_000_000) { 1 })
        val c = importer.analyze(p)
        var cancelled = false
        try {
            importer.copy("UUID", "B1", c, cancelled = { cancelled }, onBytes = { cancelled = true })
        } catch (e: java.util.concurrent.CancellationException) {
        }
        assertFalse(File(inbox, "B1/${p.destName}.part").exists())
        assertFalse(File(inbox, "B1/${p.destName}").exists())
    }

    @Test fun unnamedFileIsNotImported() {
        val out = run("UUID", "B1", planned(byteArrayOf(1), name = null, problem = "chybí slug"))
        assertEquals(ImportOutcome.Failed("chybí slug"), out)
        assertFalse(inbox.exists())
        assertEquals(ImportStatus.ERROR, log.entries.single().status)
    }

    @Test fun batchFolderNameFormat() {
        val zone = java.time.ZoneOffset.UTC
        val at = java.time.LocalDateTime.of(2026, 12, 8, 1, 2, 3).toInstant(zone).toEpochMilli()
        assertEquals("20261208-010203", BatchFolder.name(at, zone))
    }

    @Test fun forcedFullBackupCopiesAgainIntoNewBatch() {
        val bytes = ByteArray(5000) { (it * 5).toByte() }
        val p = planned(bytes)
        run("UUID", "20260908-010000", p)
        // běžný import: duplicita
        assertEquals(ImportOutcome.Duplicate, run("UUID", "20260909-020000", p))
        // vynucený: zkopíruje se znovu do nové dávky, stará zůstane nedotčená
        val forced = importer.analyze(p, ignoreLog = true)
        assertFalse(forced.duplicate)
        assertEquals(ImportOutcome.Copied, importer.copy("UUID", "20260910-030000", forced))
        assertTrue(File(inbox, "20260908-010000/20260901_100000_0391_a7c.arw").exists())
        assertTrue(File(inbox, "20260910-030000/20260901_100000_0391_a7c.arw").exists())
        assertEquals(2, log.entries.count { it.status == ImportStatus.COPIED })
    }

    @Test fun deletingCardLogMakesEverythingNewAgain() {
        val bytes = ByteArray(5000) { (it * 11).toByte() }
        val p = planned(bytes)
        run("AAAA", "B1", p)
        assertEquals(1, log.countCard("AAAA"))
        assertEquals(1, log.deleteCard("AAAA"))
        assertEquals(0, log.countCard("AAAA"))
        assertEquals(ImportOutcome.Copied, run("AAAA", "B2", p))   // už to není duplicita
    }

    @Test fun deletingOneCardLeavesOthersAlone() {
        log.record(ImportEntry("AAAA", "a", "n1", "B", 1, 1, 1, 1, ImportStatus.COPIED, null, 1))
        log.record(ImportEntry("BBBB", "b", "n2", "B", 1, 1, 1, 1, ImportStatus.COPIED, null, 1))
        log.deleteCard("AAAA")
        assertEquals(1, log.countCard("BBBB"))
    }

    @Test fun sameErrorIsLoggedOnlyOnce() {
        val p = planned(byteArrayOf(1), name = null, problem = "v metadatech chybí model foťáku")
        val c = importer.analyze(p)
        importer.recordFailure("UUID", c)
        importer.recordFailure("UUID", c)          // další import téhož souboru
        assertEquals(1, log.entries.count { it.status == ImportStatus.ERROR })
        // jiná chyba téhož souboru se zapíše
        importer.recordFailure("UUID", c.copy(error = "jiná chyba"))
        assertEquals(2, log.entries.count { it.status == ImportStatus.ERROR })
    }

    /** Zdroj, jehož čtečka N-krát selže a pak funguje (výpadek USB čtečky). */
    private fun flakyReader(failTimes: Int, bytes: ByteArray): PlannedFile {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        var failures = 0
        val src = object : FileSource {
            override fun openReader(): RandomReader {
                if (failures++ < failTimes) throw IOException("I/O error")
                return LocalFileSource(f).openReader()
            }
            override fun openStream(): InputStream = f.inputStream()
        }
        return PlannedFile(SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, src), "x.arw", TimeSource.EXIF, "X")
    }

    @Test fun shortReaderGlitchIsRetriedAndDoesNotFail() {
        val fast = Importer(inbox, log, retryDelayMs = 0) { 1000L }
        val c = fast.analyze(flakyReader(failTimes = 2, bytes = ByteArray(1000) { 1 }))
        assertEquals(null, c.error)
        assertFalse(c.ioFailure)
        assertTrue(c.copyable)
    }

    @Test fun persistentReadFailureIsFlaggedAsIoFailure() {
        val fast = Importer(inbox, log, retryDelayMs = 0) { 1000L }
        val c = fast.analyze(flakyReader(failTimes = 99, bytes = ByteArray(1000) { 1 }))
        assertTrue(c.ioFailure)
        assertTrue(c.error!!.contains("I/O error"))
        assertFalse(c.copyable)
    }

    @Test fun namingProblemIsNotAnIoFailure() {
        val c = importer.analyze(planned(byteArrayOf(1), name = null, problem = "camera model missing in metadata"))
        assertFalse(c.ioFailure)
    }

    @Test fun vanishedCardGetsAReadableMessage() {
        val src = object : FileSource {
            override fun openReader(): RandomReader =
                throw IllegalArgumentException("Failed to determine if X is child of Y:: java.io.FileNotFoundException: No root for 3E87-88F2")
            override fun openStream(): InputStream = throw UnsupportedOperationException()
        }
        val p = PlannedFile(SourceFile("DCIM/100/A.ARW", 10, 5L, src), "x.arw", TimeSource.EXIF, "X")
        val c = Importer(inbox, log, retryDelayMs = 0) { 1000L }.analyze(p)
        assertTrue(c.ioFailure)
        assertTrue(c.error!!.contains("no longer available"))
        assertFalse(c.error!!.contains("IllegalArgumentException"))
    }

    @Test fun targetThatAppearsDuringTheCopyIsNeverOverwritten() {
        val bytes = ByteArray(5000) { (it * 13).toByte() }
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        val dest = File(inbox, "B1/x.arw")
        val src = object : FileSource {
            override fun openReader(): RandomReader = LocalFileSource(f).openReader()
            override fun openStream(): InputStream {
                // jiný zapisovatel vytvoří cíl až po kontrole existence, ještě před přesunem
                dest.parentFile.mkdirs()
                dest.writeText("someone else")
                return f.inputStream()
            }
        }
        val p = PlannedFile(SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, src), "x.arw", TimeSource.EXIF, "X")
        val out = importer.copy("UUID", "B1", importer.analyze(p))
        assertTrue(out is ImportOutcome.Failed)
        assertEquals("someone else", dest.readText())
        assertFalse(File(inbox, "B1/x.arw.part").exists())
        assertEquals(ImportStatus.ERROR, log.entries.single().status)
    }

    /** Zdroj, jehož stream selže při čtení prvních [failOpens]-krát (výpadek čtečky uprostřed kopírování). */
    private fun dropoutSource(failOpens: Int, bytes: ByteArray, counter: IntArray = IntArray(1)): PlannedFile {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        val src = object : FileSource {
            override fun openReader(): RandomReader = LocalFileSource(f).openReader()
            override fun openStream(): InputStream = object : InputStream() {
                val real = f.inputStream()
                val fail = counter[0]++ < failOpens
                override fun read(): Int = throw IOException("unused")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (fail) throw IOException("read failed: EIO (I/O error)")
                    return real.read(b, off, len)
                }
                override fun close() = real.close()
            }
        }
        return PlannedFile(SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, src), "20260901_100000_0391_a7c.arw", TimeSource.EXIF, "X")
    }

    private fun quick(waits: Int = 2) =
        Importer(inbox, log, retryDelayMs = 0, copyRetryDelaysMs = listOf(0L, 0L), waitRounds = waits) { 1000L }

    @Test fun copyRetriesAfterShortDropoutAndLogsOnlySuccess() {
        val bytes = ByteArray(3000) { it.toByte() }
        val p = dropoutSource(failOpens = 2, bytes = bytes)
        val imp = quick()
        val c = imp.analyze(p)
        var net = 0L
        assertEquals(ImportOutcome.Copied, imp.copy("U", "20260908-010000", c) { net += it })
        assertEquals(3000L, net)                                       // neúspěšné pokusy se nezapočítaly
        assertEquals(listOf(ImportStatus.COPIED), log.entries.map { it.status })
        assertFalse(File(inbox, "20260908-010000").listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    @Test fun copyWaitsForCardWhenQuickRetriesAreNotEnough() {
        val p = dropoutSource(failOpens = 3, bytes = ByteArray(2000) { 5 })
        val imp = quick()
        val c = imp.analyze(p)
        val rounds = mutableListOf<Int>()
        val out = imp.copy("U", "20260908-010000", c, recover = { rounds += it; true })
        assertEquals(ImportOutcome.Copied, out)
        assertEquals(listOf(0), rounds)
    }

    @Test fun copyGivesUpWhenRecoverSaysNo() {
        val p = dropoutSource(failOpens = 99, bytes = ByteArray(2000) { 5 })
        val imp = quick()
        val c = imp.analyze(p)
        val out = imp.copy("U", "20260908-010000", c, recover = { false })
        assertTrue(out is ImportOutcome.Failed)
        assertTrue((out as ImportOutcome.Failed).reason.contains("after 3 attempts"))
        assertEquals(listOf(ImportStatus.ERROR), log.entries.map { it.status })
        assertFalse(File(inbox, "20260908-010000").listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    @Test fun copyStopsAfterAllWaitRounds() {
        val p = dropoutSource(failOpens = 99, bytes = ByteArray(2000) { 5 })
        val imp = quick(waits = 2)
        val c = imp.analyze(p)
        var calls = 0
        val out = imp.copy("U", "20260908-010000", c, recover = { calls++; true })
        assertTrue(out is ImportOutcome.Failed)
        assertEquals(2, calls)
        assertTrue((out as ImportOutcome.Failed).reason.contains("after 5 attempts"))
    }

    /** Zdroj, který při zmizelém svazku karty (jako Android) hází IllegalArgumentException „No root for …". */
    private fun volumeGoneSource(failOpens: Int, bytes: ByteArray): PlannedFile {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        var opens = 0
        val src = object : FileSource {
            override fun openReader(): RandomReader = LocalFileSource(f).openReader()
            override fun openStream(): InputStream {
                if (opens++ < failOpens) throw IllegalArgumentException(
                    "Failed to determine if 3E87-88F2:DCIM/A.ARW is child of 3E87-88F2:: java.io.FileNotFoundException: No root for 3E87-88F2",
                )
                return f.inputStream()
            }
        }
        return PlannedFile(SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, src), "20260901_100000_0391_a7c.arw", TimeSource.EXIF, "X")
    }

    @Test fun volumeGoneIsRetriedAndWaitedFor() {
        val imp = quick()
        val c = imp.analyze(volumeGoneSource(failOpens = 3, bytes = ByteArray(2000) { 7 }))
        val rounds = mutableListOf<Int>()
        assertEquals(ImportOutcome.Copied, imp.copy("U", "20260908-010000", c, recover = { rounds += it; true }))
        assertEquals(listOf(0), rounds)
        assertEquals(listOf(ImportStatus.COPIED), log.entries.map { it.status })
    }

    @Test fun volumeGoneGivesFriendlyMessageWhenItNeverReturns() {
        val imp = quick()
        val c = imp.analyze(volumeGoneSource(failOpens = 99, bytes = ByteArray(2000) { 7 }))
        val out = imp.copy("U", "20260908-010000", c, recover = { false }) as ImportOutcome.Failed
        assertTrue(out.reason, out.reason.contains("no longer available"))
        assertTrue(out.reason, out.reason.contains("after 3 attempts"))
    }
}
