package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbLinkTest {
    private fun descriptor(packet: Int) = ByteArray(18).also { it[0] = 18; it[1] = 1; it[7] = packet.toByte() }

    @Test fun speedFromPacketSize() {
        assertEquals("usb3", UsbLink.speed(descriptor(9)))
        assertEquals("usb2", UsbLink.speed(descriptor(64)))
        assertNull(UsbLink.speed(descriptor(0)))
        assertNull(UsbLink.speed(ByteArray(4)))
        assertNull(UsbLink.speed(null))
    }

    @Test fun lexarDeclares896mAOnUsb3() {
        assertEquals("declares up to 896 mA", UsbLink.power(224, "usb3"))
        assertEquals("declares up to 224 mA", UsbLink.power(224, "usb2"))
    }
}
