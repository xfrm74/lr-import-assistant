package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InboxLocationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val legacy get() = File(tmp.root, "lr-inbox")
    private val target get() = File(tmp.root, "Pictures/lr-inbox")

    @Test fun nothingToMoveWhenNoLegacyFolder() {
        assertEquals(InboxLocation.Migration.NotNeeded, InboxLocation.migrate(legacy, target))
    }

    @Test fun legacyFolderWithBatchesIsMovedIntact() {
        File(legacy, "20261208-010000").mkdirs()
        File(legacy, "20261208-010000/a.arw").writeText("x")
        val r = InboxLocation.migrate(legacy, target)
        assertTrue(r is InboxLocation.Migration.Moved)
        assertFalse(legacy.exists())
        assertEquals("x", File(target, "20261208-010000/a.arw").readText())
    }

    @Test fun neverMergesWhenBothExist() {
        File(legacy, "old").mkdirs()
        File(target, "new").mkdirs()
        val r = InboxLocation.migrate(legacy, target)
        assertTrue(r is InboxLocation.Migration.BothExist)
        assertTrue(File(legacy, "old").exists())
        assertTrue(File(target, "new").exists())
    }

    @Test fun byteFormatting() {
        assertEquals("0 B", Bytes.format(0))
        assertEquals("512 MB", Bytes.format(512L * 1024 * 1024))
        assertEquals("1.5 GB", Bytes.format((1.5 * 1024 * 1024 * 1024).toLong()))
        assertEquals("48 KB", Bytes.format(48 * 1024))
    }

    @Test fun spaceOfNonexistentFolderUsesNearestExistingParent() {
        val s = StorageSpace.of(File(tmp.root, "a/b/c"))
        assertTrue(s.total > 0 && s.free > 0)
    }
}
