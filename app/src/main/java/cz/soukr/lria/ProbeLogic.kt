package cz.soukr.lria

/** Výsledek jednoho čtení: SKIPPED = nebylo co číst (chybí přístup nebo soubor), GONE = čtečka při čtení zmizela. */
enum class ProbeResult { OK, FAILED, GONE, SKIPPED }

/** Co se čtením změnilo. */
enum class ProbeChange { FIRST_OK, RECOVERED, STILL_OK, FAILED, STILL_FAILED, NONE }

/** Výsledek celého kola (všechny karty) pro statistiku. */
enum class TickOutcome { OK, FAILED, IDLE }

/** Rozhodování zkušebního čtení bez Androidu, aby šlo testovat. */
class ProbeLogic {
    /** `null` = z karty se ještě nečetlo. */
    var ok: Boolean? = null
        private set

    fun step(r: ProbeResult): ProbeChange {
        val was = ok
        return when (r) {
            ProbeResult.OK -> { ok = true; when (was) { null -> ProbeChange.FIRST_OK; false -> ProbeChange.RECOVERED; true -> ProbeChange.STILL_OK } }
            ProbeResult.FAILED -> { ok = false; if (was == false) ProbeChange.STILL_FAILED else ProbeChange.FAILED }
            ProbeResult.GONE, ProbeResult.SKIPPED -> ProbeChange.NONE
        }
    }

    companion object {
        /** Jedna nová chyba převáží nad ostatními kartami; bez jediné čitelné karty se neměří. */
        fun outcome(changes: List<ProbeChange>): TickOutcome = when {
            ProbeChange.FAILED in changes -> TickOutcome.FAILED
            changes.any { it == ProbeChange.FIRST_OK || it == ProbeChange.RECOVERED || it == ProbeChange.STILL_OK } -> TickOutcome.OK
            else -> TickOutcome.IDLE
        }
    }
}

/**
 * Pozná čtečku, která zmizela ze sběrnice a hned se přihlásila znovu (nové jméno zařízení, stejné VID:PID). Seznam se čte
 * po 2 s a mezera se měří od posledního kola, kdy tam čtečka byla: skutečné 2 s tak vyjdou až jako 6 s, přepojení rukou
 * (naměřeno 5 s) jako 8 s.
 */
class DropDetector(private val maxGapMs: Long = 7_000) {
    private var last: Map<String, String>? = null
    private var lastAt = 0L

    /** [readers] = jméno zařízení → VID:PID. Vrací nejdelší možnou dobu, po kterou čtečka chyběla, nebo `null`. */
    fun tick(now: Long, readers: Map<String, String>): Long? {
        if (readers.isEmpty()) return null
        val prev = last
        val gap = now - lastAt
        last = readers
        lastAt = now
        if (prev == null || gap > maxGapMs) return null
        val gone = (prev - readers.keys).values
        return if ((readers - prev.keys).values.any { it in gone }) gap else null
    }
}

/**
 * Pozná, že sledování neběželo (telefon spal, systém appku zmrazil): vlákno se mělo ozvat po 2 s a ozvalo se mnohem
 * později. Hlásí nejvýš jednou za [everyMs], ať noční uspávání nezaplní osu. Časy jsou `elapsedRealtime` a `uptimeMillis`
 * (druhý ve spánku stojí, takže rozdíl je čas spánku).
 */
class PauseDetector(private val minGapMs: Long = 60_000, private val everyMs: Long = 10 * 60_000L) {
    private var lastElapsed: Long? = null
    private var lastUptime = 0L
    private var count = 0
    private var total = 0L
    private var asleep = 0L
    private var reported: Long? = null

    fun tick(elapsed: Long, uptime: Long): String? {
        lastElapsed?.let { prev ->
            val gap = elapsed - prev
            if (gap >= minGapMs) { count++; total += gap; asleep += (gap - (uptime - lastUptime)).coerceAtLeast(0) }
        }
        lastElapsed = elapsed
        lastUptime = uptime
        if (count == 0 || reported?.let { elapsed - it < everyMs } == true) return null
        val text = "monitor was paused $count×, ${total / 1000} s in total (phone asleep ${asleep / 1000} s); nothing was measured in that time"
        count = 0; total = 0; asleep = 0
        reported = elapsed
        return text
    }
}
