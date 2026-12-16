package cz.soukr.lria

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
) : BulkTransport, AutoCloseable {

    override fun send(data: ByteArray) {
        if (connection.bulkTransfer(output, data, data.size, TIMEOUT_MS) != data.size) throw IOException("USB send failed")
    }

    override fun receive(dst: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val n = connection.bulkTransfer(input, dst, offset + done, minOf(length - done, CHUNK), TIMEOUT_MS)
            if (n <= 0) throw IOException("USB receive failed")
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

    override fun close() {
        connection.releaseInterface(iface)
        connection.close()
    }

    companion object {
        private const val TIMEOUT_MS = 10_000
        private const val CHUNK = 16 * 1024
        private const val BULK_ONLY = 0x50

        private fun storageInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && it.interfaceProtocol == BULK_ONLY }

        fun find(manager: UsbManager): UsbDevice? = manager.deviceList.values.firstOrNull { storageInterface(it) != null }

        fun open(manager: UsbManager, device: UsbDevice): UsbReader {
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
            connection.setInterface(iface)
            return UsbReader(connection, iface, input, output)
        }
    }
}
