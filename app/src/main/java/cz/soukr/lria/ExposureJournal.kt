package cz.soukr.lria

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.exp

/**
 * Podmínky měření: zdroj napájení (`batt`, `AC`, `USB`, `wireless`, …), čtečka (`VID:PID`, případně `@usb3`/`@usb2`),
 * zátěž (`idle`/`import`, případně `, airplane`) a zvolený pokus ([ReaderTest.id], jinak `-`).
 */
data class Conditions(val power: String, val reader: String, val load: String, val test: String = "-")

/** Čím měřený úsek skončil. DROPPED = čtečka zmizela ze sběrnice a hned se vrátila (viz [DropDetector]). */
enum class SegmentEnd { FAILED, DROPPED, REMOVED, POWER_CHANGE, OTHER_CHANGE, RESTART, OPEN }

/**
 * Úsek, kdy se karta četla za stejných podmínek. [okMs] = ověřený čas, [runMs] = čas od připojení čtečky do konce úseku
 * ([exact] = `false`: jen spodní mez, protože appka u připojení nebyla nebo měla výpadek), [sincePowerMs] = u chyby čas
 * od poslední změny zdroje napájení, když je známý.
 */
data class Segment(
    val start: Long, val okMs: Long, val cond: Conditions, val end: SegmentEnd,
    val runMs: Long, val exact: Boolean, val sincePowerMs: Long? = null,
) {
    /** Jeden řádek deníku; poslední pole `.` prozradí, že je řádek celý. */
    fun line() = listOf(start, okMs, cond.power, cond.reader, cond.load, cond.test, end, runMs, exact, sincePowerMs ?: "-", ".").joinToString("\t") + "\n"

    companion object {
        fun parse(line: String): Segment? {
            val p = line.split('\t')
            if (p.size != 11 || p[10] != ".") return null
            return runCatching {
                Segment(p[0].toLong(), p[1].toLong(), Conditions(p[2], p[3], p[4], p[5]), SegmentEnd.valueOf(p[6]), p[7].toLong(), p[8].toBooleanStrict(), p[9].toLongOrNull())
            }.getOrNull()
        }
    }
}

/**
 * Skládá úseky z výsledků zkušebního čtení. Čistá logika bez Androidu: `now` je monotónní čas (změna hodin telefonu
 * ho neovlivní), `wall` čas na hodinách. Každá metoda vrací uzavřené úseky k zapsání do deníku.
 */
class ExposureRecorder {
    private class Open(var start: Long, val cond: Conditions, var okMs: Long)

    private var open: Open? = null
    private var last = 0L
    private var runMs = 0L
    private var exact = false

    private fun close(o: Open, end: SegmentEnd, sincePower: Long? = null) = Segment(o.start, o.okMs, o.cond, end, runMs, exact, sincePower)

    /** Čtení se povedlo. [attachSeen] = appka viděla připojení čtečky; [powerChangedAt] = monotónní čas poslední změny zdroje. */
    fun ok(now: Long, wall: Long, cond: Conditions, attachSeen: Boolean, powerChangedAt: Long?): List<Segment> {
        val o = open
        if (o == null) {
            open = Open(wall, cond, 0); last = now; runMs = 0; exact = attachSeen
            return emptyList()
        }
        val gap = (now - last).coerceAtLeast(0)
        // Delší mezera = appka neběžela nebo telefon spal; co se v ní dělo, nevíme, takže se započte jen část.
        val elapsed = gap.coerceAtMost(MAX_GAP_MS)
        if (gap > MAX_GAP_MS) exact = false
        val from = last
        last = now
        if (o.cond == cond) { o.okMs += elapsed; runMs += elapsed; return emptyList() }
        val powerChanged = o.cond.power != cond.power
        val before = if (powerChanged && powerChangedAt != null) (powerChangedAt - from).coerceIn(0, elapsed) else elapsed
        o.okMs += before; runMs += before
        val closed = close(o, if (powerChanged) SegmentEnd.POWER_CHANGE else SegmentEnd.OTHER_CHANGE)
        open = Open(wall, cond, elapsed - before); runMs += elapsed - before
        return listOf(closed)
    }

    /**
     * První chyba čtení. Bez předchozího čtení a bez viděného připojení se nepočítá (appka se spustila až s nečitelnou
     * čtečkou; chyba už v deníku je, nebo přišla mimo měření). [end] je FAILED, nebo DROPPED.
     */
    fun failed(now: Long, wall: Long, cond: Conditions, attachSeen: Boolean, powerChangedAt: Long?, end: SegmentEnd = SegmentEnd.FAILED): List<Segment> {
        val since = powerChangedAt?.let { (now - it).coerceAtLeast(0) }
        val o = open
        open = null
        // Zmizení čtečky mohlo úsek uzavřít o chvíli dřív, než se poznalo, že se hned vrátila; čas od připojení ale platí.
        if (o == null && end == SegmentEnd.DROPPED && last > 0 && now - last < DROP_AFTER_READ_MS)
            return listOf(Segment(wall, 0, cond, end, runMs, exact, since))
        if (o == null) return if (attachSeen) listOf(Segment(wall, 0, cond, end, 0, true, since)) else emptyList()
        if (o.cond.power == cond.power) return listOf(close(o, end, since))
        return listOf(close(o, SegmentEnd.POWER_CHANGE), Segment(wall, 0, cond, end, runMs, exact, since))
    }

    /** Čtečka nebo karta je pryč. */
    fun removed(): List<Segment> = open?.let { open = null; listOf(close(it, SegmentEnd.REMOVED)) }.orEmpty()

    /** Rozběhnutý úsek (k průběžnému uložení a zobrazení). */
    fun current(): Segment? = open?.let { close(it, SegmentEnd.OPEN) }

    /** Vynulování statistiky: úsek začne znovu, čas od připojení čtečky běží dál. */
    fun restart(wall: Long) { open?.let { it.start = wall; it.okMs = 0 } }

    companion object {
        const val MAX_GAP_MS = 120_000L
        private const val DROP_AFTER_READ_MS = 40_000L
    }
}

/** Souhrn deníku. Nic si nepamatuje, počítá se vždy znovu z úseků. */
object ExposureReport {
    /** Chyba do této doby po změně zdroje se připisuje změně, ne baterii ani nabíječce (probe čte po 16 s). */
    const val SWITCH_MS = 30_000L

    fun parse(text: String): List<Segment> = text.lineSequence().mapNotNull { Segment.parse(it) }.distinctBy { it.start to it.end }.toList()

    fun group(power: String) = when (power) { "batt" -> "battery"; "?" -> "unknown"; else -> "charger" }

    private fun isFailure(s: Segment) = s.end == SegmentEnd.FAILED || s.end == SegmentEnd.DROPPED

    private fun afterSwitch(s: Segment) = isFailure(s) && s.sincePowerMs != null && s.sincePowerMs <= SWITCH_MS

    /** Chyba, která se počítá k podmínkám (ne k právě proběhlé změně zdroje napájení). */
    fun countsAsFailure(s: Segment) = isFailure(s) && !afterSwitch(s)

    fun summary(segments: List<Segment>, zone: ZoneId = ZoneId.systemDefault()): String {
        if (segments.isEmpty()) return "no data yet (the reader must be connected and the card readable)"
        val out = ArrayList<String>()
        for ((g, list) in segments.groupBy { group(it.cond.power) }) out += "$g: ${rate(list)}, longest stretch ${duration(longest(segments, g))}"
        val parts = segments.groupBy { it.cond }
        if (parts.size > 1) for ((c, list) in parts) out += "  · ${if (c.test == "-") "" else c.test + ": "}${c.power}, reader ${c.reader}, ${c.load}: ${rate(list)}"
        val switches = segments.count { it.end == SegmentEnd.POWER_CHANGE }
        val bySwitch = segments.count { afterSwitch(it) }
        if (switches > 0 || bySwitch > 0)
            out += "power source changes: $switches, failures within ${SWITCH_MS / 1000} s after a change: $bySwitch (not counted above)"
        val removed = segments.count { it.end == SegmentEnd.REMOVED }
        if (removed > 0) out += "reader or card removed: $removed× (by hand or by itself, not counted as failures)"
        segments.lastOrNull { it.end == SegmentEnd.OPEN }?.let { out += "now: ${it.cond.power}, readable ${atLeast(it)} since attach" }
        val drops = segments.count { it.end == SegmentEnd.DROPPED }
        if (drops > 0) out += "failures where the reader dropped off USB and came back within seconds: $drops"
        val fails = segments.filter { isFailure(it) }
        if (fails.isNotEmpty()) {
            val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT).withZone(zone)
            out += "last failures (time since attach):"
            // Konec úseku se počítá ze začátku a ověřeného času, může být o mezery v měření dřív.
            for (s in fails.takeLast(10).reversed()) out += "  · ${fmt.format(Instant.ofEpochMilli(s.start + s.okMs))} ${s.cond.power}, ${s.cond.load}, after ${atLeast(s)}" +
                (if (s.end == SegmentEnd.DROPPED) ", dropped off USB" else "") +
                if (afterSwitch(s)) ", ${s.sincePowerMs!! / 1000} s after a power change" else ""
        }
        return out.joinToString("\n")
    }

    private fun atLeast(s: Segment) = (if (s.exact) "" else "≥ ") + duration(s.runMs)

    /** Čas, počet chyb a 95% interval: malý počet chyb o skutečné četnosti říká málo a má to být vidět. */
    private fun rate(list: List<Segment>): String {
        val t = list.sumOf { it.okMs }
        val n = list.count { countsAsFailure(it) }
        if (n == 0) return "${duration(t)} monitored, 0 failures (95 %: less often than one per ${duration((t / 3.0).toLong())})"
        val (lo, hi) = poissonInterval(n)
        return "${duration(t)} monitored, $n failure${if (n == 1) "" else "s"}, one per ${duration(t / n)} (95 %: ${duration((t / hi).toLong())} to ${duration((t / lo).toLong())})"
    }

    /** Nejdelší souvislý čas ve skupině napájení; změna zátěže nebo druhu nabíječky ho nepřerušuje. */
    private fun longest(segments: List<Segment>, group: String): Long {
        var best = 0L
        var run = 0L
        for (s in segments) {
            if (group(s.cond.power) != group) { run = 0; continue }
            run += s.okMs
            best = maxOf(best, run)
            if (s.end != SegmentEnd.OTHER_CHANGE && s.end != SegmentEnd.POWER_CHANGE) run = 0
        }
        return best
    }

    /** Přesný oboustranný 95% interval střední hodnoty Poissonova rozdělení pro [n] ≥ 1 pozorování. */
    fun poissonInterval(n: Int): Pair<Double, Double> {
        fun cdf(k: Int, l: Double): Double { var term = exp(-l); var sum = term; for (i in 1..k) { term *= l / i; sum += term }; return sum }
        fun solve(k: Int, target: Double): Double {
            var a = 0.0
            var b = 10.0 + 3.0 * n
            repeat(60) { val m = (a + b) / 2; if (cdf(k, m) > target) a = m else b = m }
            return (a + b) / 2
        }
        return solve(n - 1, 0.975) to solve(n, 0.025)
    }

    fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min ${s % 60} s"
            else -> String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60)
        }
    }
}
