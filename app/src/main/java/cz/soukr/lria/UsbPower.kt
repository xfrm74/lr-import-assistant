package cz.soukr.lria

import java.util.Locale

/**
 * Stav napájení telefonu, ze kterého čtečka bere proud (bez systémových práv jde zjistit jen zdroj nabíjení,
 * okamžitý proud baterie a napětí; `dumpsys usb` ani údaje o portu USB běžná appka nedostane).
 * Díky tomu je v logu u každého řádku vidět, jestli telefon běžel na baterii, nebo na nabíječce.
 */
object UsbPower {
    // Hodnoty `BatteryManager.EXTRA_PLUGGED`; vlastní konstanty, aby šla logika testovat bez Androidu.
    private const val PLUGGED_AC = 1
    private const val PLUGGED_USB = 2
    private const val PLUGGED_WIRELESS = 4
    private const val PLUGGED_DOCK = 8

    /** `batt` = telefon neběží z nabíječky, tedy čtečka jede z baterie. */
    fun source(plugged: Int): String = when {
        plugged == 0 -> "batt"
        plugged and PLUGGED_AC != 0 -> "AC"
        plugged and PLUGGED_USB != 0 -> "USB"
        plugged and PLUGGED_WIRELESS != 0 -> "wireless"
        plugged and PLUGGED_DOCK != 0 -> "dock"
        else -> "?"
    }

    /**
     * `BATTERY_PROPERTY_CURRENT_NOW` v mikroampérech (záporný = proud teče z baterie ven, kladný = do ní);
     * systém bez podpory vrací nejmenší celé číslo, což je tady `null`.
     */
    fun currentOrNull(raw: Long): Long? = raw.takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() }

    /** Např. `pwr=batt -850mA 4.21V`; chybějící proud nebo napětí se vynechá. */
    fun text(plugged: Int, currentMicroA: Long?, voltageMv: Int): String = buildString {
        append("pwr=").append(source(plugged))
        if (currentMicroA != null) append(' ').append(String.format(Locale.ROOT, "%+dmA", Math.round(currentMicroA / 1000.0)))
        if (voltageMv > 0) append(' ').append(String.format(Locale.ROOT, "%.2fV", voltageMv / 1000.0))
    }
}
