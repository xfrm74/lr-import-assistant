package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderInfoTest {
    private val info = ReaderInfo("Lexar RW470", "usb3", 224, true, "batt", 76, -850, 4050, 29.5f, 720_000, true, 8_000)
    private fun ReaderInfo.value(label: String) = rows().first { it.label == label }.value

    @Test fun onBatteryOverUsb3() {
        assertEquals("USB 3 (SuperSpeed)", info.value("USB link"))
        assertEquals("On battery · 76 %", info.value("Phone power"))
        assertEquals("-850 mA · 4.05 V · 29.5 °C", info.value("Battery now"))
        assertEquals("declares up to 896 mA", info.value("Reader draw"))
        assertTrue(info.value("Check read").startsWith("OK"))
        assertFalse(info.rows().any { it.alert || it.label == "Test" })
    }

    @Test fun shortLineClaimsOkOnlyAfterARead() {
        assertEquals("Reader OK · USB 3 · on battery", info.shortLine())
        assertEquals("Reader connected · charging (AC)", info.copy(readOk = null, link = null, power = "AC").shortLine())
    }

    @Test fun accessIsAskedOnlyForAConnectedReaderWithoutIt() {
        assertFalse(info.needsAccess)
        assertTrue(info.copy(hasAccess = false).needsAccess)
        assertFalse(info.copy(hasAccess = false, goneMs = 1_000).needsAccess)
    }

    @Test fun missingValuesAreNotInvented() {
        val i = info.copy(link = null, percent = -1, currentMa = null, voltageMv = -1, attachedMs = null, readOk = null, power = "wireless")
        assertEquals("unknown", i.value("USB link"))
        assertEquals("External (wireless)", i.value("Phone power"))
        assertEquals("29.5 °C", i.value("Battery now"))
        assertEquals("since before the app started", i.value("Connected"))
        assertEquals("not yet", i.value("Check read"))
    }

    @Test fun failedReadIsHighlighted() {
        val i = info.copy(readOk = false)
        assertTrue(i.alert)
        assertTrue(i.value("Check read").startsWith("FAILED"))
        assertEquals("Probably lost (was USB 3): the card stopped answering", i.value("USB link"))
    }

    @Test fun usb2IsAProblemOnlyForAReaderThatRanOnUsb3() {
        assertFalse(info.alert)
        assertFalse(info.copy(link = "usb2").alert)
        assertTrue(info.copy(link = "usb2", ranUsb3 = true).alert)
    }

    @Test fun recentDropIsHighlighted() {
        assertTrue(info.copy(drops = 2, dropAgoMs = 60_000).alert)
        assertFalse(info.copy(drops = 2, dropAgoMs = 3_600_000).alert)
    }

    @Test fun goneReaderShowsOnlyTheLostLink() {
        val row = info.copy(goneMs = 12_000).rows().single()
        assertTrue(row.alert)
        assertTrue(row.value.startsWith("Lost"))
    }
}
