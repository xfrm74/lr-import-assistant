package cz.soukr.lria

import android.app.Activity
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle

/**
 * Neviditelná aktivita jen pro automatický přístup k čtečce: když uživatel v dialogu systému jednou zvolí „vždy“,
 * Android při každém zapojení přístup sám udělí a spustí ji. Nic neukazuje a hned skončí.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val app = applicationContext
            ReaderMonitor.start(app)
            val d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            if (d != null && getSystemService(UsbManager::class.java).hasPermission(d)) {
                Thread { ReaderEvents.log(app, "USB access to the reader granted automatically by the system") }.start()
            }
        }
        finish()
    }
}
