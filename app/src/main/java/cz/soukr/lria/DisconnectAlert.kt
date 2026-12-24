package cz.soukr.lria

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Hlasité upozornění (vlastní kanál, zvuk budíku a vibrace), když čtečka nebo karta zmizí při běžícím importu nebo
 * zkoušce Test import. Úmyslné vytažení čtečky mimo import neupozorňuje. Zvuk se volí v Reader diagnostics
 * (ozubené kolo → Alert sound), viz [AlertSound].
 */
object DisconnectAlert {
    private const val NOTIF_ID = 1101
    private const val MIN_GAP_MS = 30_000L
    @Volatile private var last = 0L

    /** Čistá podmínka: upozorňuje se jen při běžící činnosti (import nebo test, který neskončil). */
    fun shouldAlert(progress: ImportProgress?): Boolean = progress != null && !progress.finished

    fun maybe(ctx: Context, what: String) {
        if (!shouldAlert(ImportState.progress)) return
        val now = System.currentTimeMillis()
        if (now - last < MIN_GAP_MS) return   // čtečka i svazek zmizí skoro naráz: jedno upozornění stačí
        last = now
        ReaderEvents.log(ctx, "ALERT: $what disappeared during import")
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val channel = AlertSound.channelId(ctx, AlertSound.DISCONNECT)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = "$what disappeared while an import was running. The import waits for the card to return; unplug and replug the reader."
        nm.notify(NOTIF_ID, Notification.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Reader disconnected")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .build())
    }

    /** Karta se vrátila: upozornění už neplatí. */
    fun clear(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
}
