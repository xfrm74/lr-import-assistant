package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImportHygieneTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun candidate(name: String, bad: Boolean): Candidate {
        val f = File(tmp.root, name).apply { writeText(name) }
        val source = SourceFile("DCIM/$name", 4, 0, LocalFileSource(f))
        return Candidate(PlannedFile(source, name, TimeSource.MTIME, null), null, false, if (bad) "x" else null, ioFailure = bad)
    }

    @Test fun rereadsEvenASingleUnreadableFile() {
        val list = listOf(candidate("a", false), candidate("b", true), candidate("c", false))
        val asked = mutableListOf<String>()
        val result = retryUnreadable(list, cardReady = { true }) { again ->
            again.map { p -> asked += p.source.name; Candidate(p, 1, false, null) }
        }
        assertEquals(listOf("b"), asked)
        assertTrue(result.none { it.ioFailure })
        assertEquals(listOf("a", "b", "c"), result.map { it.planned.source.name })
    }

    @Test fun givesUpAfterThreeRoundsOrWithoutACard() {
        val list = listOf(candidate("a", true))
        var rounds = 0
        retryUnreadable(list, cardReady = { true }) { rounds++; list }
        assertEquals(3, rounds)
        retryUnreadable(list, cardReady = { false }) { rounds++; list }
        assertEquals(3, rounds)
    }

    @Test fun removesOnlyItsOwnUnfinishedCopies() {
        val inbox = tmp.newFolder("inbox")
        fun file(path: String) = File(inbox, path).apply { parentFile!!.mkdirs(); writeText("x") }
        val part = file("20261225-101500/20261225_101500_0001_a7c2.arw.part")
        val done = file("20261225-101500/20261225_101500_0002_a7c2.arw")
        val foreign = file("20261225-101500/something.part")
        val elsewhere = file("other/20261225_101500_0001_a7c2.arw.part")
        assertEquals(1, PartFiles.clean(inbox))
        assertFalse(part.exists())
        assertTrue(done.exists() && foreign.exists() && elsewhere.exists())
    }

    @Test fun nomediaFollowsTheSettingAndNeverCreatesTheFolder() {
        val missing = File(tmp.root, "none")
        assertFalse(InboxVisibility.mark(missing, true))
        assertFalse(missing.exists())
        val inbox = tmp.newFolder("i")
        assertTrue(InboxVisibility.mark(inbox, true))
        assertTrue(File(inbox, ".nomedia").exists())
        assertFalse(InboxVisibility.mark(inbox, true))
        assertTrue(InboxVisibility.mark(inbox, false))
        assertFalse(File(inbox, ".nomedia").exists())
    }

    @Test fun logsTheFingerprintOfTheVerifiedCopy() {
        val good = tmp.newFile("good").apply { writeBytes(ByteArray(64) { (it + 1).toByte() }) }
        val bad = tmp.newFile("bad").apply { writeBytes(ByteArray(64) { 9 }) }
        // První čtení pro otisk vrátí jiná data než pozdější čtení celého souboru.
        val source = object : FileSource {
            override fun openReader() = LocalFileSource(bad).openReader()
            override fun openStream() = good.inputStream()
        }
        val planned = PlannedFile(SourceFile("DCIM/a.arw", 64, 0, source), "20261225_101500_0001_a.arw", TimeSource.MTIME, null)
        val log = MemoryImportLog()
        val reports = mutableListOf<String>()
        var dropped = 0
        val importer = Importer(tmp.newFolder("in"), log, onMismatch = { reports += it }, dropCache = { dropped++ })
        assertEquals(ImportOutcome.Copied, importer.copy("card", "batch", importer.analyze(planned)))
        assertEquals(Fingerprint.compute(LocalFileSource(good)), log.entries.single().fingerprint)
        assertEquals(1, reports.size)
        assertEquals(1, dropped)
    }
}
