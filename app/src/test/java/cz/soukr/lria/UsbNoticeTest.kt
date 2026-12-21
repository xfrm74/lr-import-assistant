package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbNoticeTest {
    @Test fun systemUsbNoticeIsLogged() {
        assertTrue(UsbNoticeListener.relevant("com.android.systemui", "Do úložiště USB nelze zapisovat", "Úložiště USB nepracuje správně"))
    }

    @Test fun otherAppsAndTopicsAreIgnored() {
        assertFalse(UsbNoticeListener.relevant("com.lidl.app", "Ty nakupuješ, my nasloucháme", "USB"))
        assertFalse(UsbNoticeListener.relevant("com.android.systemui", "Wi-Fi", "Připojeno"))
    }

    @Test fun pingResultText() {
        assertEquals("answered GET_STATUS in 3 ms", UsbPing.describeResult(2, 3))
        assertEquals("NO ANSWER to GET_STATUS (code -1 after 1000 ms)", UsbPing.describeResult(-1, 1000))
    }
}
