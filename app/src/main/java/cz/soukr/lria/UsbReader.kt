package cz.soukr.lria

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException

/**
 * Otevřená čtečka karet. Převzetí rozhraní (`claimInterface` s `force`) odpojí ovladač jádra, takže karta zmizí
 * z Androidu a nikdo jiný do ní nezasahuje. Zpátky se objeví po odpojení a připojení čtečky.
 */
class UsbReader private constructor(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint,
) : BulkTransport {

    override fun send(data: ByteArray) {
        val started = System.currentTimeMillis()
        val n = connection.bulkTransfer(output, data, data.size, TIMEOUT_MS)
        if (n != data.size) throw IOException("USB send failed: result $n of ${data.size} after ${System.currentTimeMillis() - started} ms")
    }

    override fun receive(dst: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val started = System.currentTimeMillis()
            val n = connection.bulkTransfer(input, dst, offset + done, minOf(length - done, CHUNK), TIMEOUT_MS)
            if (n <= 0) throw IOException("USB receive failed: result $n, $done of $length B after ${System.currentTimeMillis() - started} ms")
            done += n
        }
    }

    override fun clearInputStall() {
        // CLEAR_FEATURE(ENDPOINT_HALT)
        connection.controlTransfer(0x02, 1, 0, input.address, null, 0, TIMEOUT_MS)
    }

    /** Počet slotů čtečky (LUN). */
    fun lunCount(): Int {
        val b = ByteArray(1)
        return if (connection.controlTransfer(0xA1, 0xFE, 0, iface.id, b, 1, TIMEOUT_MS) == 1) b[0] + 1 else 1
    }

    /**
     * Uvolnění rozhraní (`releaseInterface`) vrací čtečku ovladači jádra a Android si kartu znovu připojí.
     * Mezi dvěma pokusy se to nedělá, jen se zavře spojení.
     */
    fun close(giveBackToAndroid: Boolean) {
        if (giveBackToAndroid) connection.releaseInterface(iface)
        connection.close()
    }

    /** Jak čtečku po převzetí připravit; zkouší se po řadě, dokud některý způsob nezačne číst. */
    enum class Takeover { PLAIN, RESET, SET_INTERFACE }

    companion object {
        private const val TIMEOUT_MS = 10_000
        private const val CHUNK = 16 * 1024
        private const val BULK_ONLY = 0x50
        private const val SETTLE_MS = 500L

        private fun storageInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && it.interfaceProtocol == BULK_ONLY }

        private fun describe(device: UsbDevice) = (0 until device.interfaceCount).map { device.getInterface(it) }
            .joinToString { "${it.id}/${it.alternateSetting} protocol ${it.interfaceProtocol}" }

        fun findAll(manager: UsbManager): List<UsbDevice> = manager.deviceList.values.filter { storageInterface(it) != null }

        fun find(manager: UsbManager): UsbDevice? = findAll(manager).firstOrNull()

        private const val ACTION_PERMISSION = "cz.soukr.lria.USB_PERMISSION"

        /** Vyžádá přístup k zařízení (systémový dialog) a zavolá [answer] s výsledkem; když už ho appka má, hned. */
        fun requestAccess(context: Context, device: UsbDevice, answer: (Boolean) -> Unit) {
            val app = context.applicationContext
            val manager = app.getSystemService(UsbManager::class.java)
            if (manager.hasPermission(device)) { answer(true); return }
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    app.unregisterReceiver(this)
                    answer(manager.hasPermission(device))
                }
            }, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
            manager.requestPermission(device, PendingIntent.getBroadcast(
                app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE,
            ))
        }

        fun open(manager: UsbManager, device: UsbDevice, takeover: Takeover, log: (String) -> Unit): UsbReader {
            val iface = storageInterface(device) ?: throw IOException("not a mass storage reader")
            val endpoints = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: throw IOException("no input endpoint")
            val output = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: throw IOException("no output endpoint")
            val connection = manager.openDevice(device) ?: throw IOException("cannot open the reader")
            if (!connection.claimInterface(iface, true)) {
                connection.close()
                throw IOException("cannot claim the reader")
            }
            // Po odpojení ovladače jádra chvíli počkat. `setInterface` se běžně nevolá: na Samsungu po něm první
            // přenos skončil chybou protokolu (v logu jádra `BULK error ret=-71`).
            Thread.sleep(SETTLE_MS)
            var steps = "claim only"
            if (takeover == Takeover.RESET) {
                steps = "reset result ${connection.controlTransfer(0x21, 0xFF, 0, iface.id, null, 0, TIMEOUT_MS)}"
                Thread.sleep(SETTLE_MS)
            } else if (takeover == Takeover.SET_INTERFACE) {
                steps = "set interface ${connection.setInterface(iface)}"
            }
            log("reader taken over ($steps): interfaces ${describe(device)}, using ${iface.id}/${iface.alternateSetting}, " +
                "endpoints in ${input.address} out ${output.address}")
            return UsbReader(connection, iface, input, output)
        }
    }
}
