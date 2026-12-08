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

    @Test fun storageLevelsSwitchAtEightyAndNinetyPercent() {
        assertEquals(StorageLevel.NORMAL, StorageLevel.of(0.0))
        assertEquals(StorageLevel.NORMAL, StorageLevel.of(0.7999))
        assertEquals(StorageLevel.WARNING, StorageLevel.of(0.80))
        assertEquals(StorageLevel.WARNING, StorageLevel.of(0.8999))
        assertEquals(StorageLevel.CRITICAL, StorageLevel.of(0.90))
        assertEquals(StorageLevel.CRITICAL, StorageLevel.of(1.0))
    }

    @Test fun usedFractionIncludesWhatWillBeAdded() {
        val s = StorageSpace(free = 300L, total = 1000L)
        assertEquals(0.70, s.usedFraction(), 1e-9)
        assertEquals(0.85, s.usedFraction(adding = 150L), 1e-9)
        assertEquals(1.0, s.usedFraction(adding = 10_000L), 1e-9)      // nikdy přes 100 %
        assertEquals(0.0, StorageSpace(0, 0).usedFraction(), 1e-9)       // nulová velikost nespadne
    }
}
