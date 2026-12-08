package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteProtectionTest {
    private val create = WriteProtection.FLAG_DIR_SUPPORTS_CREATE

    @Test fun folderThatSupportsCreatingFilesMeansUnlockedCard() {
        assertFalse(WriteProtection.isProtected(volumeReadOnly = false, flags = create or 0x40))
    }

    @Test fun folderWithoutCreateFlagMeansLockedCard() {
        assertTrue(WriteProtection.isProtected(volumeReadOnly = false, flags = 0))
        assertTrue(WriteProtection.isProtected(volumeReadOnly = false, flags = 0x40))
    }

    @Test fun readOnlyVolumeStateAlwaysMeansLocked() {
        assertTrue(WriteProtection.isProtected(volumeReadOnly = true, flags = create))
    }

    @Test fun unknownFlagsFallBackToVolumeState() {
        assertFalse(WriteProtection.isProtected(volumeReadOnly = false, flags = null))
        assertTrue(WriteProtection.isProtected(volumeReadOnly = true, flags = null))
    }

    @Test fun descriptionIsReadable() {
        val d = WriteProtection.describe("mounted", create)
        assertTrue(d.contains("mounted") && d.contains("0x8") && d.contains("create files: yes"))
        assertEquals(true, WriteProtection.describe("mounted", null).contains("unknown"))
    }
}
