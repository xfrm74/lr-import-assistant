package cz.soukr.lria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDumpTest {
    private val entries = listOf(
        SettingsDump.Entry("global", "usb_mass_storage_enabled", "1"),
        SettingsDump.Entry("global", "adb_enabled", "1"),
        SettingsDump.Entry("secure", "bluetooth_name", "Moje sluchátka"),
        SettingsDump.Entry("secure", "android_id", "abcd"),
        SettingsDump.Entry("system", "screen_brightness", "120"),
        SettingsDump.Entry("global", "device_name", "Martinův telefon"),
        SettingsDump.Entry("system", "sem_usb_note", "a\nb"),
        SettingsDump.Entry("secure", "auto_blocker_enabled", "1"),
    )

    @Test fun sensitiveKeysNeverShown() {
        val all = SettingsDump.format("hdr", entries, onlyRelevant = false)
        assertFalse(all.contains("Moje sluchátka"))
        assertFalse(all.contains("abcd"))
        assertFalse(all.contains("Martinův"))
        assertTrue(all.contains("[global] usb_mass_storage_enabled=1"))
        assertTrue(all.contains("auto_blocker_enabled=1"))
    }

    @Test fun relevantFilterKeepsUsbAndPower() {
        val rel = SettingsDump.format("hdr", entries, onlyRelevant = true)
        assertTrue(rel.contains("adb_enabled=1"))
        assertFalse(rel.contains("screen_brightness"))
        assertTrue(rel.contains("sem_usb_note=a b"))
    }

    @Test fun sortedAndCounted() {
        val out = SettingsDump.format("hdr", entries, onlyRelevant = false)
        assertTrue(out.indexOf("[global] adb_enabled") < out.indexOf("[global] usb_mass"))
        assertTrue(out.contains("of 8 readable keys"))
        assertTrue(out.startsWith("hdr\n"))
    }

    @Test fun longValuesTruncated() {
        val long = SettingsDump.format("h", listOf(SettingsDump.Entry("global", "usb_x", "x".repeat(500))), false)
        assertTrue(long.lines().last().length < 160)
    }
}
