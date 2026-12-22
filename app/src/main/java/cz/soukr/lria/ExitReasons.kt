package cz.soukr.lria

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.core.content.edit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Do časové osy zapíše, kdy a proč appka naposledy skončila; Android si to pamatuje. Vysvětluje mezery v měření. */
object ExitReasons {
    private const val KEY = "last_exit_logged"

    fun log(ctx: Context) {
        try {
            val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val since = prefs.getLong(KEY, 0)
            val exits = ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
                .filter { it.timestamp > since }.sortedBy { it.timestamp }
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
            for (e in exits) ReaderEvents.log(ctx, "app ended at ${fmt.format(Date(e.timestamp))}: ${name(e.reason)}" + e.description?.let { " ($it)" }.orEmpty())
            exits.lastOrNull()?.let { prefs.edit { putLong(KEY, it.timestamp) } }
        } catch (_: Exception) {
            // jen informace navíc
        }
    }

    fun name(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "system was low on memory"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash"
        ApplicationExitInfo.REASON_ANR -> "app not responding"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource usage"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user profile stopped"
        ApplicationExitInfo.REASON_FREEZER -> "ended by the app freezer"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "app updated"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "app state changed"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        else -> "other reason ($reason)"
    }
}
