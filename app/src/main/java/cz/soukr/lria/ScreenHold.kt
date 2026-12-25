package cz.soukr.lria

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock

/**
 * Po dobu čtení karty drží displej zapnutý i služba, nejen okno appky (to nepomůže, když appka není vpředu), a do osy
 * zapisuje, kdy displej zhasl a za jakých okolností, aby šlo poznat, proč se telefon zamkl. Tlačítku napájení
 * zabránit nejde.
 */
class ScreenHold(context: Context) : AutoCloseable {
    private val ctx = context.applicationContext

    // Jediný způsob, jak může služba držet displej; nahrazuje ho jen příznak okna, který platí pouze pro viditelnou appku.
    @Suppress("DEPRECATION")
    private val wake = ctx.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "lria:screen")

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val what = when (i.action) {
                Intent.ACTION_SCREEN_OFF -> "screen turned OFF while the card was being read"
                Intent.ACTION_SCREEN_ON -> "screen turned on"
                else -> "phone unlocked"
            }
            val touch = (SystemClock.elapsedRealtime() - ScreenSaver.touchedAt) / 1000
            ReaderEvents.log(ctx, "$what; app ${if (appVisible) "in front" else "NOT in front"}, last touch $touch s ago")
        }
    }

    init {
        ctx.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        wake.acquire(12 * 60 * 60_000L)
    }

    override fun close() {
        ctx.unregisterReceiver(receiver)
        if (wake.isHeld) wake.release()
    }

    companion object {
        /** Je okno appky vidět? Nastavuje `MainActivity`. */
        @Volatile var appVisible = false
    }
}
