package cz.soukr.lria

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Časová osa událostí kolem USB a karty (připojení, odpojení, stav karty, baterie, teplota, úspora energie).
 * Ukládání řeší [EventLog], sledování [ReaderMonitor], okolnosti první chyby [FailureRecord], čas a chyby podle
 * zdroje napájení [ExposureTracker]. Tenhle objekt je jen jednotné místo, kam ostatní kód píše (`ReaderEvents.log`).
 */
object ReaderEvents {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private var store: EventLog? = null

    private fun store(context: Context): EventLog = synchronized(this) {
        store ?: EventLog(context.applicationContext.filesDir).also { store = it }
    }

    /** Kdy se čtečka naposledy objevila (0 = neznámo, např. už byla připojená při startu appky). */
    @Volatile var attachedAt = 0L

    /** Posledních 60 s stavu napájení; vypíše se při první chybě čtení karty. */
    val trail = PowerTrail()

    /** Čas od připojení čtečky pro řádek chyby, např. „since attach 3 min 29 s“. */
    fun sinceAttach(now: Long = System.currentTimeMillis()): String = formatSince(if (attachedAt == 0L) null else now - attachedAt)

    fun formatSince(ms: Long?): String {
        if (ms == null) return "since attach unknown"
        val s = ms / 1000
        return "since attach " + if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"
    }

    fun log(context: Context, text: String) {
        val line = "${fmt.format(Date())}  $text  [${ReaderDiagnostics.stateText(context)}]\n"
        store(context).append(line)
        FailureRecord.capture(context, line)
    }

    fun recentLines(context: Context, limit: Int): List<String> = store(context).recent(limit)

    /** „Clear“ log nemaže, jen ho přesune do zálohy `reader-events.log.cleared` (přepíše starší zálohu). */
    fun clear(context: Context) { store(context).clear() }

    /** Spustí sledování (jednou za život procesu). */
    fun start(appContext: Context) = ReaderMonitor.start(appContext)
}
