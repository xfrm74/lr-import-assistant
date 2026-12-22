package cz.soukr.lria

import android.content.Context
import android.os.SystemClock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Časová osa událostí kolem USB a karty. Jediné místo, kam ostatní kód píše ([log]). Ukládá [EventLog], sleduje
 * [ReaderMonitor], okolnosti první chyby drží [FailureRecord] a měřený čas a chyby [ExposureTracker].
 */
object ReaderEvents {
    // DateTimeFormatter, ne SimpleDateFormat: píše se z více vláken.
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private var store: EventLog? = null

    @Synchronized private fun store(context: Context): EventLog =
        store ?: EventLog(context.applicationContext.filesDir).also { store = it }

    /** Kdy se čtečka naposledy objevila (`elapsedRealtime`; 0 = neznámo, např. už byla připojená při startu appky). */
    @Volatile var attachedAt = 0L

    /** Kdy se naposledy změnil zdroj napájení telefonu (`elapsedRealtime`), `null` = od startu appky ne. */
    @Volatile var powerChangedAt: Long? = null
        private set
    @Volatile private var powerChange = ""
    private var power: String? = null

    /** Kolikrát od startu appky čtečka zmizela ze sběrnice a hned se vrátila, a kdy naposledy (`elapsedRealtime`). */
    @Volatile var drops = 0
        private set
    @Volatile var lastDropAt = 0L
        private set

    @Synchronized fun noteDrop() { drops++; lastDropAt = SystemClock.elapsedRealtime() }

    /** Posledních 60 s stavu napájení; vypíše se při první chybě čtení karty. */
    val trail = PowerTrail()

    @Synchronized fun notePower(source: String) {
        val was = power
        power = source
        if (was != null && was != source) { powerChange = "$was→$source"; powerChangedAt = SystemClock.elapsedRealtime() }
    }

    /** Čas od připojení čtečky a od změny napájení pro řádek chyby, např. „since attach 3 min 29 s, since power change … “. */
    fun sinceAttach(now: Long = SystemClock.elapsedRealtime()): String =
        formatSince(if (attachedAt == 0L) null else now - attachedAt) +
            (powerChangedAt?.let { ", since power change ($powerChange) ${ExposureReport.duration(now - it)}" } ?: ", no power change seen")

    fun formatSince(ms: Long?): String {
        if (ms == null) return "since attach unknown"
        val s = ms / 1000
        return "since attach " + if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"
    }

    /** Zapíše řádek. Nikdy nevyhodí výjimku: volá se i z importu a ten kvůli logu spadnout nesmí. */
    fun log(context: Context, text: String) {
        try {
            val state = runCatching { ReaderDiagnostics.stateText(context) }.getOrDefault("state unknown")
            // Jeden záznam = jeden řádek, i když text výjimky obsahuje konec řádku.
            val line = "${fmt.format(LocalDateTime.now())}  ${text.replace('\n', ' ')}  [$state]\n"
            store(context).append(line)
            FailureRecord.capture(context, line)
        } catch (_: Exception) {
            // viz výše
        }
    }

    fun recentLines(context: Context, limit: Int): List<String> = store(context).recent(limit)

    /** „Clear“: osa se přesune do zálohy, vrátí ji [undoClear]. */
    fun clear(context: Context) = store(context).clear()
    fun canUndo(context: Context) = store(context).canUndo()
    fun undoClear(context: Context) = store(context).undoClear()
}
