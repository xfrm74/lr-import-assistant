package cz.soukr.lria

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Zapisuje do časové osy systémová oznámení o USB/úložišti (např. „Do úložiště USB nelze zapisovat“, když Android
 * po chybách svazek přepne do režimu jen pro čtení). Dostaneme tak přesný čas, bez adb. Zapisuje se jen text takových
 * oznámení, ostatní se zahodí. Zapíná se v Nastavení → Oznámení → Přístup k oznámením.
 */
class UsbNoticeListener : NotificationListenerService() {
    /** Systém službu připojí i po restartu telefonu nebo ukončení appky; sledování čtečky tak běží bez otevření appky. */
    override fun onListenerConnected() = ReaderMonitor.start(applicationContext)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val e = sbn.notification.extras
            val title = e.getCharSequence("android.title")?.toString().orEmpty()
            val text = e.getCharSequence("android.text")?.toString().orEmpty()
            if (!relevant(sbn.packageName, title, text)) return
            ReaderEvents.log(applicationContext, "system notice (${sbn.packageName}): $title — ${text.take(160)}")
        } catch (_: Exception) {
            // sledování nesmí shodit appku
        }
    }

    companion object {
        private val words = listOf("usb", "storage", "úložiš", "uložiš", "sd card", "sd karta", "karta", "disk")
        private val packages = setOf("com.android.systemui", "android", "com.android.providers.media.module", "com.google.android.documentsui", "com.android.documentsui")

        /** Jen oznámení systému, jejichž text se týká USB nebo úložiště. */
        fun relevant(pkg: String, title: String, text: String): Boolean {
            if (pkg !in packages) return false
            val t = "$title $text".lowercase(java.util.Locale.ROOT)
            return words.any { it in t }
        }
    }
}
