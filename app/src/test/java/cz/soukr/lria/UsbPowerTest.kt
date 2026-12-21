package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbPowerTest {
    @Test fun sourceNamesTheCharger() {
        assertEquals("batt", UsbPower.source(0))
        assertEquals("AC", UsbPower.source(1))
        assertEquals("USB", UsbPower.source(2))
        assertEquals("wireless", UsbPower.source(4))
        assertEquals("dock", UsbPower.source(8))
        assertEquals("AC", UsbPower.source(1 or 4))   // víc zdrojů: první v pořadí
        assertEquals("?", UsbPower.source(16))
    }

    @Test fun textShowsSourceCurrentAndVoltage() {
        assertEquals("pwr=batt -850mA 4.21V", UsbPower.text(0, -850_000, 4210))
        assertEquals("pwr=AC +1250mA 4.30V", UsbPower.text(1, 1_250_000, 4300))
        assertEquals("pwr=batt +0mA 4.00V", UsbPower.text(0, 0, 4000))
    }

    @Test fun missingCurrentOrVoltageIsLeftOut() {
        assertEquals("pwr=batt", UsbPower.text(0, null, -1))
        assertEquals("pwr=USB 4.35V", UsbPower.text(2, null, 4350))
    }

    @Test fun unsupportedCurrentIsNull() {
        assertNull(UsbPower.currentOrNull(Int.MIN_VALUE.toLong()))
        assertNull(UsbPower.currentOrNull(Long.MIN_VALUE))
        assertEquals(-500_000L, UsbPower.currentOrNull(-500_000))
    }
}
