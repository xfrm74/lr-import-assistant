package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class ImporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val log = MemoryImportLog()
    private val inbox get() = File(tmp.root, "inbox")
    private val importer get() = Importer(inbox, log) { 1000L }

    private fun planned(bytes: ByteArray, dest: String? = "2026/2026-09-01/a.arw", problem: String? = null): PlannedFile {
        val src = SourceFile("DCIM/100/A.ARW", bytes.size.toLong(), 5L, object : FileSource {
            override fun openReader(): RandomReader = throw UnsupportedOperationException()
            override fun openStream(): InputStream = ByteArrayInputStream(bytes)
        })
        return PlannedFile(src, dest, TimeSource.EXIF, "X", problem)
    }

    @Test fun copiesAndLogs() {
        val out = importer.importFile("UUID", planned(byteArrayOf(1, 2, 3)))
        assertEquals(ImportOutcome.Copied, out)
        assertEquals(3, File(inbox, "2026/2026-09-01/a.arw").length())
        assertFalse(File(inbox, "2026/2026-09-01/a.arw.part").exists())
        val e = log.entries.single()
        assertEquals("UUID", e.cardUuid)
        assertEquals("DCIM/100/A.ARW", e.sourcePath)
        assertEquals("2026/2026-09-01/a.arw", e.destPath)
        assertEquals(ImportStatus.COPIED, e.status)
    }

    @Test fun secondRunIsSkippedByLog() {
        val p = planned(byteArrayOf(1, 2, 3))
        importer.importFile("UUID", p)
        assertEquals(ImportOutcome.AlreadyLogged, importer.importFile("UUID", p))
        assertEquals(1, log.entries.size)
    }

    @Test fun otherCardIsNotSkippedByLog() {
        val p = planned(byteArrayOf(1, 2, 3))
        importer.importFile("AAAA", p)
        // stejná cesta na jiné kartě, cíl už ale existuje se stejnou velikostí
        assertEquals(ImportOutcome.AlreadyThere, importer.importFile("BBBB", p))
    }

    @Test fun neverOverwritesDifferentFile() {
        val dest = File(inbox, "2026/2026-09-01/a.arw")
        dest.parentFile.mkdirs()
        dest.writeBytes(byteArrayOf(9, 9))
        val out = importer.importFile("UUID", planned(byteArrayOf(1, 2, 3)))
        assertTrue(out is ImportOutcome.Failed)
        assertEquals(listOf<Byte>(9, 9), dest.readBytes().toList())
        assertEquals(ImportStatus.ERROR, log.entries.single().status)
    }

    @Test fun failedCopyLeavesNoPartFileAndIsRetried() {
        val src = SourceFile("DCIM/100/A.ARW", 3, 5L, object : FileSource {
            override fun openReader(): RandomReader = throw UnsupportedOperationException()
            override fun openStream(): InputStream = object : InputStream() {
                override fun read(): Int = throw IOException("karta odpojena")
            }
        })
        val p = PlannedFile(src, "2026/2026-09-01/a.arw", TimeSource.EXIF, "X")
        assertTrue(importer.importFile("UUID", p) is ImportOutcome.Failed)
        assertFalse(File(inbox, "2026/2026-09-01/a.arw.part").exists())
        assertFalse(File(inbox, "2026/2026-09-01/a.arw").exists())
        // chyba se nepočítá jako hotovo, takže další pokus proběhne
        assertEquals(ImportOutcome.Copied, importer.importFile("UUID", planned(byteArrayOf(1, 2, 3))))
    }

    @Test fun sizeMismatchIsAnError() {
        val bytes = byteArrayOf(1, 2, 3)
        val p = planned(bytes).let { it.copy(source = it.source.copy(size = 99)) }
        assertTrue(importer.importFile("UUID", p) is ImportOutcome.Failed)
        assertFalse(File(inbox, "2026/2026-09-01/a.arw").exists())
    }

    @Test fun unnamedFileIsNotImported() {
        val out = importer.importFile("UUID", planned(byteArrayOf(1), dest = null, problem = "chybí slug"))
        assertEquals(ImportOutcome.Failed("chybí slug"), out)
        assertFalse(inbox.exists() && inbox.walkTopDown().any { it.isFile })
    }
}
