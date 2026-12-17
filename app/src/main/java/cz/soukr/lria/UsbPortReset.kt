package cz.soukr.lria

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

/**
 * Softwarové „přepojení" čtečky: reset USB portu. Zaseknutá čtečka zůstane na sběrnici, ale neodpovídá ani na
 * reset třídy Mass Storage; Android API reset portu nemá, proto nativní `ioctl` nad otevřeným zařízením.
 */
object UsbPortReset {
    private const val SETTLE_MS = 2_000L

    private external fun ioctlReset(fd: Int): Int

    /** Vrací popis výsledku pro časovou osu. Po resetu chvíli počká, než se čtečka probere. */
    fun reset(manager: UsbManager, device: UsbDevice): String = try {
        System.loadLibrary("usbreset")
        val connection = manager.openDevice(device)
        if (connection == null) "port reset: cannot open the reader"
        else {
            val error = try { ioctlReset(connection.fileDescriptor) } finally { connection.close() }
            Thread.sleep(SETTLE_MS)
            if (error == 0) "port reset done" else "port reset failed, errno $error"
        }
    } catch (e: Throwable) {   // i UnsatisfiedLinkError
        "port reset failed: ${CardProbe.causeChain(e)}"
    }
}
