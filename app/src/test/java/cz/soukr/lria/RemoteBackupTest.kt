package cz.soukr.lria

import java.io.File
import java.nio.file.Files
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

class RemoteBackupTest {
    private fun tmp(): File = Files.createTempDirectory("rb").toFile()

    @Test fun nothingSelectedIgnoresEverything() {
        val t = RemoteBackup.buildIgnore(emptyList())
        assertEquals("*", t.trim().lines().last())
        assertTrue(RemoteBackup.parseSelected(t).isEmpty())
    }

    @Test fun allowedBatchesComeBeforeCatchAll() {
        val t = RemoteBackup.buildIgnore(listOf("20261208-143000", "20261208-101500"))
        val lines = t.trim().lines().filter { !it.startsWith("#") }
        assertEquals(
            listOf("*.part", "!/20261208-101500", "!/20261208-101500/**", "!/20261208-143000", "!/20261208-143000/**", "*"),
            lines,
        )
        assertEquals(setOf("20261208-101500", "20261208-143000"), RemoteBackup.parseSelected(t))
    }

    @Test fun specialCharactersAreEscapedAndRoundTrip() {
        val name = "a*b[1]!#x"
        val t = RemoteBackup.buildIgnore(listOf(name))
        assertTrue("!/a\\*b\\[1\\]\\!\\#x" in t)
        assertEquals(setOf(name), RemoteBackup.parseSelected(t))
    }

    @Test fun badNamesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { RemoteBackup.buildIgnore(listOf("../x")) }
        assertThrows(IllegalArgumentException::class.java) { RemoteBackup.buildIgnore(listOf("")) }
    }

    @Test fun foreignIgnoreFileIsNotTakenAsSelection() {
        assertTrue(RemoteBackup.parseSelected("!/abc\n*\n").isEmpty())
        assertTrue(RemoteBackup.parseSelected(null).isEmpty())
    }

    @Test fun saveAndLoad() {
        val d = tmp()
        File(d, "20261208-101500").mkdirs()
        val r = RemoteBackup.save(d, listOf("20261208-101500"))
        assertEquals(RemoteBackup.SaveResult.Saved(1, false), r)
        assertEquals(setOf("20261208-101500"), RemoteBackup.load(d))
        assertTrue(!File(d, ".stignore.tmp").exists())
    }

    @Test fun foreignRulesAreBackedUpOnce() {
        val d = tmp()
        File(d, ".stignore").writeText("*.tmp\n")
        val r = RemoteBackup.save(d, listOf("x"))
        assertEquals(RemoteBackup.SaveResult.Saved(1, true), r)
        assertEquals("*.tmp\n", File(d, ".stignore.lria-backup").readText())
        RemoteBackup.save(d, listOf("y"))
        assertEquals("*.tmp\n", File(d, ".stignore.lria-backup").readText())
    }

    @Test fun listBatchesSkipsHiddenAndCounts() {
        val d = tmp()
        File(d, ".stfolder").mkdirs()
        File(d, "20261208-101500").apply { mkdirs(); File(this, "a.jpg").writeBytes(ByteArray(10)); File(this, "b.jpg").writeBytes(ByteArray(5)) }
        File(d, "20261201-090000").mkdirs()
        File(d, "loose.txt").writeText("x")
        val l = RemoteBackup.listBatches(d)
        assertEquals(listOf("20261208-101500", "20261201-090000"), l.map { it.name })
        assertEquals(2, l[0].files); assertEquals(15L, l[0].bytes)
    }

    @Test fun prettyName() {
        assertEquals("2026-12-08 10:15", RemoteBackup.prettyName("20261208-101500"))
        assertEquals("custom", RemoteBackup.prettyName("custom"))
    }

    @Test fun deleteRemovesOnlyChosenBatches() {
        val d = tmp()
        File(d, "20261208-101500/sub").mkdirs(); File(d, "20261208-101500/a.jpg").writeText("x"); File(d, "20261208-101500/sub/b.jpg").writeText("y")
        File(d, "20261201-090000").mkdirs(); File(d, "20261201-090000/c.jpg").writeText("z")
        File(d, ".stignore").writeText("*")
        val r = RemoteBackup.deleteBatches(d, listOf("20261208-101500"))
        assertEquals(listOf("20261208-101500"), r.deleted); assertTrue(r.failed.isEmpty())
        assertTrue(!File(d, "20261208-101500").exists())
        assertTrue(File(d, "20261201-090000/c.jpg").exists())
        assertTrue(File(d, ".stignore").exists())
    }

    @Test fun deleteRefusesDangerousNames() {
        val parent = tmp()
        val d = File(parent, "inbox").apply { mkdirs() }
        File(parent, "outside").mkdirs(); File(parent, "outside/keep.txt").writeText("k")
        File(d, ".hidden").mkdirs()
        val r = RemoteBackup.deleteBatches(d, listOf("../outside", "", ".hidden", "a/b", "..", "missing"))
        assertTrue(r.deleted.isEmpty())
        assertEquals(6, r.failed.size)
        assertTrue(File(parent, "outside/keep.txt").exists())
        assertTrue(File(d, ".hidden").exists())
    }

    @Test fun deleteDoesNotFollowSymlinks() {
        val parent = tmp()
        val d = File(parent, "inbox").apply { mkdirs() }
        val target = File(parent, "target").apply { mkdirs() }; File(target, "keep.txt").writeText("k")
        java.nio.file.Files.createSymbolicLink(File(d, "link").toPath(), target.toPath())
        val r = RemoteBackup.deleteBatches(d, listOf("link"))
        assertTrue(r.deleted.isEmpty())
        assertTrue(File(target, "keep.txt").exists())
    }

    @Test fun updateKeepsBatchesMarkedMeanwhile() {
        val d = tmp()
        RemoteBackup.save(d, listOf("a", "b"))
        RemoteBackup.update(d, add = listOf("new"))                      // import, zatímco je výběr otevřený
        RemoteBackup.update(d, add = listOf("c"), remove = listOf("a"))  // uložení okna s výběrem
        assertEquals(setOf("b", "c", "new"), RemoteBackup.load(d))
    }

    @Test fun unreadableSelectionIsNotOverwritten() {
        val d = tmp()
        File(d, ".stignore").mkdirs()       // čtení selže
        assertEquals(null, RemoteBackup.load(d))
        assertTrue(RemoteBackup.update(d, add = listOf("x")) is RemoteBackup.SaveResult.Failed)
        assertTrue(File(d, ".stignore").isDirectory)
    }
}
