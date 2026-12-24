package cz.soukr.lria

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.storage.StorageManager
import java.util.Locale

/**
 * Jeden bod kontroly stability čtečky; [warn] = něco, co může odpojování způsobovat. [background] = jen na vědomí
 * (běh na baterii, dřívější výpadky): v diagnostice se ukáže, na hlavní obrazovce by svítilo pořád.
 */
data class ReaderCheck(val title: String, val detail: String, val warn: Boolean, val background: Boolean = false)

/**
 * Kontrola nastavení telefonu, která mohou způsobovat odpojování USB čtečky (napájení, úspora energie, teplota),
 * a výpis připojených USB zařízení. Nic se nemění, jen se čte.
 */
object ReaderDiagnostics {

    class Snapshot(
        val percent: Int, val charging: Boolean, val tempC: Float, val powerSave: Boolean, val thermal: Int,
        /** `BatteryManager.EXTRA_PLUGGED`: 0 = na baterii, jinak zdroj nabíjení. */
        val plugged: Int = 0,
        /** Okamžitý proud baterie v µA (záporný = z baterie ven), `null` když ho telefon nehlásí. */
        val currentMicroA: Long? = null,
        val voltageMv: Int = -1,
    ) {
        val power: String get() = UsbPower.text(plugged, currentMicroA, voltageMv)
    }

    fun snapshot(context: Context): Snapshot {
        val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val pm = context.getSystemService(PowerManager::class.java)
        val current = runCatching {
            UsbPower.currentOrNull(context.getSystemService(BatteryManager::class.java).getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
        }.getOrNull()
        return Snapshot(
            if (level >= 0 && scale > 0) level * 100 / scale else -1,
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            temp, pm.isPowerSaveMode, pm.currentThermalStatus,
            plugged = b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            currentMicroA = current,
            voltageMv = b?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1,
        )
    }

    private fun thermalName(s: Int) = when (s) {
        PowerManager.THERMAL_STATUS_NONE -> "normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "light"
        PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
        else -> "?"
    }

    /** Krátký popis aktuálního stavu pro řádky logu. */
    fun stateText(context: Context): String {
        val s = snapshot(context)
        return "bat ${s.percent}%${if (s.charging) " chg" else ""} ${"%.1f".format(Locale.ROOT, s.tempC)}C " +
            "thermal=${thermalName(s.thermal)}${if (s.powerSave) " POWERSAVE" else ""} ${s.power}"
    }

    /** Odběr, jak ho počítá Android (platí pro USB 2, viz [UsbLink.power]). */
    fun declaredMa(d: UsbDevice) = if (d.configurationCount > 0) d.getConfiguration(0).maxPower else 0

    fun describe(d: UsbDevice): String {
        val mass = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
        val name = listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").ifBlank { "USB device" }
        return "$name %04x:%04x%s".format(Locale.ROOT, d.vendorId, d.productId, if (mass) ", mass storage" else "")
    }

    fun checks(context: Context): List<ReaderCheck> {
        val out = mutableListOf<ReaderCheck>()
        val s = snapshot(context)

        out += when {
            s.charging -> ReaderCheck("Battery", "${s.percent} %, charging", false)
            s.percent in 0..29 -> ReaderCheck("Battery", "${s.percent} % and not charging. At low charge the phone may limit power to USB devices. Charge it above 30 % or connect a charger through a USB-C hub.", true)
            else -> ReaderCheck("Battery", "${s.percent} %", false)
        }
        out += if (s.powerSave) ReaderCheck("Power saving", "Power saving is on. It can switch off USB power and background work. Turn it off for importing (Settings → Battery).", true)
        else ReaderCheck("Power saving", "off", false)
        out += when {
            s.thermal >= PowerManager.THERMAL_STATUS_MODERATE || s.tempC >= 42f ->
                ReaderCheck("Temperature", "${"%.1f".format(Locale.ROOT, s.tempC)} °C, thermal state ${thermalName(s.thermal)}. A hot phone or reader drops the connection. Let it cool down.", true)
            else -> ReaderCheck("Temperature", "${"%.1f".format(Locale.ROOT, s.tempC)} °C, thermal state ${thermalName(s.thermal)}", false)
        }
        val pm = context.getSystemService(PowerManager::class.java)
        out += if (pm.isIgnoringBatteryOptimizations(context.packageName)) ReaderCheck("Battery optimisation", "App is exempt", false)
        else ReaderCheck("Battery optimisation", "App is optimised, so the system may restrict it in the background. Set it to Unrestricted (Settings → Apps → LR Import Assistant → Battery).", true)

        val usb = context.getSystemService(UsbManager::class.java)
        val devices = usb.deviceList.values.toList()
        out += if (devices.isEmpty()) ReaderCheck("USB devices", "None seen by Android. The reader is not connected or is not recognised.", false)
        else ReaderCheck("USB devices", devices.joinToString("\n") { d ->
            val link = UsbPing.link(context, d)
            "${describe(d)}, ${UsbLink.power(declaredMa(d), link)}, link ${link ?: "unknown (allow reader access)"}"
        }, devices.any { d -> d.configurationCount > 0 && d.getConfiguration(0).maxPower > 500 })

        // Napájení čtečky: bez nabíječky jede čtečka z baterie telefonu (viz řádky `pwr=batt` v logu níže).
        out += when {
            s.plugged != 0 -> ReaderCheck("USB power", "Phone is powered from ${UsbPower.source(s.plugged)} (${s.power}).", false)
            devices.isEmpty() -> ReaderCheck("USB power", "No reader attached. Phone is on battery (${s.power}).", false)
            else -> ReaderCheck(
                "USB power",
                "Phone is on battery (${s.power}), so the reader is powered by the phone. If it keeps dropping out, compare with a run " +
                    "while charging through a powered USB-C hub: log lines end with pwr=batt or pwr=AC.",
                true, background = true,
            )
        }

        val sm = context.getSystemService(StorageManager::class.java)
        val vols = sm.storageVolumes.filter { it.isRemovable }
        out += ReaderCheck(
            "Card volumes",
            if (vols.isEmpty()) "No removable volume mounted" else vols.joinToString("\n") { "${it.getDescription(context)}: ${it.state}" },
            false,
        )

        out += if (UsbPing.massStorage(usb).isEmpty()) ReaderCheck("USB access", "No reader attached.", false)
        else if (UsbPing.hasAccess(context)) ReaderCheck("USB access", "Granted. At a read failure the app asks the reader whether it still answers on USB (line “USB ping” in the log).", false)
        else ReaderCheck("USB access", "Not granted. Without it the app cannot test whether the reader still answers on USB. Open the gear menu below and tap “Allow reader access”.", false)
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        out += if (nm.isNotificationListenerAccessGranted(android.content.ComponentName(context, UsbNoticeListener::class.java)))
            ReaderCheck("Notification access", "On. System USB/storage notices (e.g. “USB storage is read-only”) are logged with their time.", false)
        else ReaderCheck("Notification access", "Off. Turn it on to log system USB notices with their exact time. If Android says the setting is restricted: App info → ⋮ → Allow restricted settings.", false)

        val recent = ReaderEvents.recentLines(context, 500)
        val bad = recent.count { "BAD_REMOVAL" in it || "USB device removed" in it || "card lost" in it }
        out += if (bad > 0) ReaderCheck("Recorded disconnects", "$bad disconnect events in the log below (see times, battery and temperature next to each).", true, background = true)
        else ReaderCheck("Recorded disconnects", "none recorded", false)
        ReaderTest.active(context)?.let { t -> out += ReaderCheck("Reader test", "${t.id} ${t.title}: ${ExposureTracker.progress(context, t).text()}", false) }
        out += ReaderCheck("Exposure", ExposureTracker.summary(context), false)
        return out
    }

    /**
     * Údaje o zařízení k porovnání dvou telefonů/tabletů (model, verze systému, jádro, napájení, USB, úspora energie).
     * Co systém nedovolí přečíst, se uvede jako „n/a“.
     */
    fun deviceInfo(context: Context): List<Pair<String, String>> {
        fun <T> safe(block: () -> T): String = runCatching { block()?.toString() ?: "n/a" }.getOrDefault("n/a")
        fun global(key: String) = safe { android.provider.Settings.Global.getString(context.contentResolver, key) }
        fun secure(key: String) = safe { android.provider.Settings.Secure.getString(context.contentResolver, key) }
        val pm = context.getSystemService(PowerManager::class.java)
        val oneUi = safe {
            val sem = android.os.Build.VERSION::class.java.getField("SEM_PLATFORM_INT").getInt(null)
            "One UI %d.%d".format(Locale.ROOT, (sem - 90000) / 10000, (sem % 10000) / 100)
        }
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = context.getSystemService(BatteryManager::class.java)
        val usbState = safe {
            val i = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
            i?.extras?.keySet()?.sorted()?.joinToString(" ") { "$it=${i.extras?.get(it)}" }
        }
        val standby = safe {
            val m = context.getSystemService(android.app.usage.UsageStatsManager::class.java).appStandbyBucket
            when (m) { 10 -> "active"; 20 -> "working set"; 30 -> "frequent"; 40 -> "rare"; 45 -> "restricted"; 50 -> "never"; else -> m.toString() }
        }
        return listOf(
            "Model" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (${android.os.Build.DEVICE})",
            "SoC" to safe { "${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}" },
            "Android" to "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), $oneUi",
            "Security patch" to android.os.Build.VERSION.SECURITY_PATCH,
            "Build" to android.os.Build.DISPLAY,
            "Kernel" to safe { System.getProperty("os.version") },
            "USB host" to context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_USB_HOST).toString(),
            "USB state" to usbState,
            "Battery" to "health=${battery?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)} plugged=${battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)} " +
                "voltage=${battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)} mV, " +
                "cycles=${safe { battery?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) }}, " +
                "capacity=${safe { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }} %",
            "Power now" to "${UsbPower.text(battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0, safe { UsbPower.currentOrNull(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)) }.toLongOrNull(), battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1)}, " +
                "avg current=${safe { UsbPower.currentOrNull(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE))?.let { "${it / 1000} mA" } }}",
            "Power saving / Doze" to "powersave=${pm.isPowerSaveMode} doze=${pm.isDeviceIdleMode} " +
                "interactive=${pm.isInteractive}",
            "App standby bucket" to standby,
            "Background restricted" to safe { context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted },
            "Adaptive battery" to "adaptive_battery_management_enabled=${global("adaptive_battery_management_enabled")}, " +
                "app_auto_restriction_enabled=${global("app_auto_restriction_enabled")}",
            "Low power mode" to "low_power=${global("low_power")}, automatic_power_save_mode=${global("automatic_power_save_mode")}",
            "Developer options" to "development_settings_enabled=${global("development_settings_enabled")}, " +
                "adb_enabled=${global("adb_enabled")}, stay_on_while_plugged_in=${global("stay_on_while_plugged_in")}",
            "USB settings" to "usb_mass_storage_enabled=${global("usb_mass_storage_enabled")}, " +
                "default_usb_function=${secure("default_usb_function")}",
            "Samsung" to "sem_usb_otg=${global("otg_enabled")}, sleeping_apps=${secure("sleeping_apps")}",
        )
    }

    /** Tipy na nastavení, která appka nepřečte; zobrazují se pod kontrolou. */
    val manualTips = listOf(
        "Samsung: Settings → Battery → Background usage limits → remove LR Import Assistant from 'Sleeping apps' and 'Deep sleeping apps', and turn off 'Put unused apps to sleep'.",
        "Settings → Battery → turn off Adaptive battery (it throttles background apps).",
        "Use the original reader/cable, plug it in firmly and keep the phone out of a thick case that tilts the connector.",
        "Do not move the phone or reader while copying; the USB-C connector often loses contact for a moment.",
        "Developer options → Default USB configuration: 'No data transfer' is the usual setting; it does not affect card readers.",
        "To capture the system USB log, enable Wireless debugging (the USB-C port is used by the reader) and run on the Mac: adb logcat -b all | grep -iE 'usb|vold|storage'",
    )
}
