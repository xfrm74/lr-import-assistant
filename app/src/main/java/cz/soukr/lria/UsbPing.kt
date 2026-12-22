package cz.soukr.lria

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.edit

/**
 * Kontrola, jestli čtečka na úrovni USB ještě odpovídá. Pošle standardní požadavek GET_STATUS na řídicí endpoint 0
 * (jen čtení stavu zařízení; nesahá na rozhraní ani na kartu a nevytlačí ovladač jádra).
 *
 * Výsledek při první chybě čtení rozliší dvě situace:
 *  - čtečka neodpovídá → spadla linka nebo napájení,
 *  - čtečka odpovídá, ale svazek nejde číst → svazek odhodilo jádro (SCSI `offline or changed`).
 *
 * Potřebuje běžné potvrzení USB přístupu (dialog systému), ne ladění přes adb.
 */
object UsbPing {
    private val asked = HashSet<String>()

    private fun key(d: UsbDevice) = "%04x:%04x:%s".format(java.util.Locale.ROOT, d.vendorId, d.productId, d.deviceName)

    fun massStorage(usb: UsbManager): List<UsbDevice> = usb.deviceList.values.filter { d ->
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
    }

    private val links = HashMap<String, String>()
    private val lastSpeed = HashMap<String, String>()

    /**
     * Rychlost linky čtečky (`usb3`/`usb2`), nebo `null` bez potvrzeného přístupu. Zjišťuje se jednou za připojení
     * z deskriptoru, který si Android načetl při připojení, takže se čtečce nic neposílá.
     */
    @Synchronized
    fun link(ctx: Context, d: UsbDevice): String? {
        links[key(d)]?.let { return it.ifEmpty { null } }
        val usb = ctx.getSystemService(UsbManager::class.java)
        if (!usb.hasPermission(d)) return null
        val speed = runCatching {
            val c = usb.openDevice(d) ?: return null
            try { UsbLink.speed(c.rawDescriptors) } finally { c.close() }
        }.getOrNull()
        // Nepoznaná rychlost se uloží taky, aby se čtečka neotevírala při každém dotazu znovu.
        links[key(d)] = speed.orEmpty()
        if (speed == null) return null
        lastSpeed[id(d)] = speed
        if (speed == "usb3") prefs(ctx).edit { putBoolean(usb3Key(d), true) }
        ReaderEvents.log(ctx, "USB link of the reader: ${if (speed == "usb3") "USB 3 (SuperSpeed)" else "USB 2"}, ${UsbLink.power(ReaderDiagnostics.declaredMa(d), speed)}")
        return speed
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun usb3Key(d: UsbDevice) = "ran_usb3_%04x:%04x".format(java.util.Locale.ROOT, d.vendorId, d.productId)

    /** Tenhle typ čtečky (VID:PID) už někdy na USB 3 běžel. */
    fun ranUsb3(ctx: Context, d: UsbDevice) = prefs(ctx).getBoolean(usb3Key(d), false)

    fun id(d: UsbDevice) = "%04x:%04x".format(java.util.Locale.ROOT, d.vendorId, d.productId)

    /** Zapomene rychlost odpojených zařízení; po novém připojení se zjistí znovu. */
    @Synchronized fun keepLinks(present: List<UsbDevice>) { links.keys.retainAll(present.map { key(it) }.toSet()) }

    /**
     * Čtečka zmizela a hned se vrátila: povolení USB přístupu tím ztratila, takže její rychlost teď zjistit nejde.
     * Je to ale pořád stejná čtečka ve stejném portu, proto platí poslední známá.
     */
    @Synchronized fun inheritLinks(ctx: Context) {
        val usb = ctx.getSystemService(UsbManager::class.java)
        for (d in massStorage(usb)) if (!usb.hasPermission(d)) lastSpeed[id(d)]?.let { links.putIfAbsent(key(d), it) }
    }

    /** Vyžádá povolení USB přístupu ke čtečce, jednou za připojení (nebo vždy při [force]). */
    @Synchronized
    fun requestIfNeeded(ctx: Context, force: Boolean = false) {
        val usb = ctx.getSystemService(UsbManager::class.java)
        val devices = massStorage(usb)
        asked.retainAll(devices.map { key(it) }.toSet())
        for (d in devices) {
            if (usb.hasPermission(d) || (!force && !asked.add(key(d)))) continue
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent("cz.soukr.lria.USB_PERMISSION").setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE,
            )
            usb.requestPermission(d, pi)
        }
    }

    fun hasAccess(ctx: Context): Boolean {
        val usb = ctx.getSystemService(UsbManager::class.java)
        val devices = massStorage(usb)
        return devices.isNotEmpty() && devices.all { usb.hasPermission(it) }
    }

    /** Výsledek jednoho pingu jako text do časové osy. */
    fun describeResult(bytes: Int, ms: Long) =
        if (bytes >= 0) "answered GET_STATUS in $ms ms" else "NO ANSWER to GET_STATUS (code $bytes after $ms ms)"

    /** Zapíše do časové osy, jestli čtečka odpovídá. [why] říká, proč se ptáme (např. „at read failure“). */
    fun run(ctx: Context, why: String) {
        try {
            val usb = ctx.getSystemService(UsbManager::class.java)
            val devices = massStorage(usb)
            if (devices.isEmpty()) { ReaderEvents.log(ctx, "USB ping ($why): no mass-storage device attached to the phone"); return }
            for (d in devices) {
                val name = ReaderDiagnostics.describe(d)
                if (!usb.hasPermission(d)) {
                    ReaderEvents.log(ctx, "USB ping ($why): $name: no USB access granted (open Reader diagnostics → Allow reader access)")
                    continue
                }
                val c = usb.openDevice(d)
                if (c == null) { ReaderEvents.log(ctx, "USB ping ($why): $name: cannot open the device (it may already be gone)"); continue }
                try {
                    val t0 = System.currentTimeMillis()
                    val n = c.controlTransfer(0x80, 0x00, 0, 0, ByteArray(2), 2, 1_000)
                    ReaderEvents.log(ctx, "USB ping ($why): $name: ${describeResult(n, System.currentTimeMillis() - t0)}")
                } finally {
                    c.close()
                }
            }
        } catch (e: Exception) {
            ReaderEvents.log(ctx, "USB ping ($why) error: ${CardProbe.causeChain(e)}")
        }
    }
}
