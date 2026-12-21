package cz.soukr.lria

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri

/**
 * Vlastní zvuk upozornění. Zvuk kanálu oznámení jde po vytvoření změnit jen v nastavení systému, proto se kanál
 * pojmenuje podle zvolené hodnoty: změna zvuku = nový kanál a starý se smaže. Hodnoty v `settings`:
 * nezadáno = výchozí zvuk, prázdný řetězec = ticho, jinak adresa zvuku.
 */
@Suppress("UseKtx")   // core-ktx v appce není
object AlertSound {
    /** Který zvuk: klíč v nastavení, základ id kanálu, název kanálu, výchozí zvuk a typ použití. */
    class Slot(val key: String, val base: String, val channelName: String, val label: String, val alarm: Boolean)

    val DISCONNECT = Slot("sound_disconnect", "reader-lost", "Reader disconnected", "Reader disconnected", alarm = true)
    val READ_FAILURE = Slot("sound_read_failure", "card-read", "Card read failures", "Card stopped reading", alarm = false)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** `null` = výchozí, `Uri.EMPTY` = ticho, jinak zvolený zvuk. */
    fun get(ctx: Context, slot: Slot): Uri? = prefs(ctx).getString(slot.key, null)?.let { if (it.isEmpty()) Uri.EMPTY else Uri.parse(it) }

    fun set(ctx: Context, slot: Slot, uri: Uri?, silent: Boolean) {
        val e = prefs(ctx).edit()
        if (silent) e.putString(slot.key, "") else if (uri == null) e.remove(slot.key) else e.putString(slot.key, uri.toString())
        e.apply()
    }

    /** Název zvuku do nabídky. */
    fun title(ctx: Context, slot: Slot): String {
        val u = get(ctx, slot) ?: return "default"
        if (u == Uri.EMPTY) return "silent"
        return runCatching { RingtoneManager.getRingtone(ctx, u)?.getTitle(ctx) }.getOrNull() ?: "custom"
    }

    /** Krátká ukázka zvoleného zvuku (asi 2 s). */
    fun preview(ctx: Context, slot: Slot) {
        val u = get(ctx, slot) ?: RingtoneManager.getDefaultUri(if (slot.alarm) RingtoneManager.TYPE_ALARM else RingtoneManager.TYPE_NOTIFICATION)
        if (u == Uri.EMPTY || u == null) return
        val r = RingtoneManager.getRingtone(ctx, u) ?: return
        r.play()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ r.stop() }, 2_000)
    }

    /** Id kanálu pro aktuální volbu; kanál vytvoří a staré varianty smaže. */
    fun channelId(ctx: Context, slot: Slot): String {
        val stored = prefs(ctx).getString(slot.key, null)
        val id = slot.base + (stored?.let { "-" + it.hashCode().toUInt().toString(16) } ?: "")
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.notificationChannels.filter { it.id.startsWith(slot.base) && it.id != id }.forEach { nm.deleteNotificationChannel(it.id) }
        if (nm.getNotificationChannel(id) == null) {
            val ch = NotificationChannel(id, slot.channelName, NotificationManager.IMPORTANCE_HIGH)
            val attrs = AudioAttributes.Builder()
                .setUsage(if (slot.alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            when (val u = get(ctx, slot)) {
                null -> if (slot.alarm) {
                    ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), attrs)
                }   // jinak výchozí zvuk oznámení
                Uri.EMPTY -> ch.setSound(null, null)
                else -> ch.setSound(u, attrs)
            }
            if (slot.alarm) { ch.enableVibration(true); ch.vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500) }
            nm.createNotificationChannel(ch)
        }
        return id
    }
}
