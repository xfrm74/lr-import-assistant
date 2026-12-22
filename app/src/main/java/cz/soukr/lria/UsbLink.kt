package cz.soukr.lria

/** Údaje o USB lince z deskriptoru zařízení. Čistá logika bez Androidu; deskriptor dodá [UsbPing]. */
object UsbLink {
    /**
     * Rychlost linky z „device descriptoru“ (18 bajtů): `usb3`, `usb2`, nebo `null`, když z něj nejde poznat.
     * Bajt 7 je velikost paketu endpointu 0; u SuperSpeed je to vždy 9 (mocnina dvou), u USB 2 nejvýš 64 (v bajtech).
     */
    fun speed(raw: ByteArray?): String? {
        if (raw == null || raw.size < 18 || raw[0].toInt() != 18 || raw[1].toInt() != 1) return null
        return when (raw[7].toInt()) { 9 -> "usb3"; 8, 16, 32, 64 -> "usb2"; else -> null }
    }

    /**
     * Deklarovaný (ne naměřený) nejvyšší odběr. Android násobí hodnotu z deskriptoru dvěma (jednotka 2 mA z USB 2),
     * u USB 3 je ale jednotka 8 mA, takže skutečná hodnota je čtyřnásobek [androidMa].
     */
    fun power(androidMa: Int, speed: String?): String = when (speed) {
        "usb3" -> "declares up to ${androidMa * 4} mA"
        "usb2" -> "declares up to $androidMa mA"
        else -> "declares up to $androidMa mA on USB 2 or ${androidMa * 4} mA on USB 3"
    }
}
