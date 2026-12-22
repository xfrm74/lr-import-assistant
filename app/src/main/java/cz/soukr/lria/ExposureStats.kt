package cz.soukr.lria

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * Statistika „expozice“: kolik času byla čtečka připojená a karta čitelná (měřeno probe čtením) podle zdroje napájení,
 * kolik chyb v té době přišlo a jak dlouhé byly úseky bez chyby. Samotné „2 hodiny bez chyby“ nic neříká, dokud
 * není jasné, kolik hodin bylo na baterii a kolik na nabíječce. Čistá logika bez Androidu; ukládá [ExposureTracker].
 */
class ExposureStats {
    val ms = LinkedHashMap<String, Long>()
    val failures = LinkedHashMap<String, Int>()
    val longest = LinkedHashMap<String, Long>()
    /** Délky úseků bez chyby před posledními chybami (od připojení čtečky nebo změny zdroje), nejstarší první. */
    val failureRuns = ArrayList<Pair<String, Long>>()
    var runGroup: String? = null
        private set
    var runMs = 0L
        private set

    /** Přičte uplynulý čas ke skupině; dlouhá mezera (appka neběžela, telefon spal) se počítá jen do [MAX_GAP_MS]. */
    fun tick(group: String, elapsedMs: Long) {
        val e = elapsedMs.coerceIn(0, MAX_GAP_MS)
        ms[group] = (ms[group] ?: 0) + e
        if (runGroup == group) runMs += e else { runGroup = group; runMs = e }
        if (runMs > (longest[group] ?: 0)) longest[group] = runMs
    }

    fun failure(group: String) {
        failures[group] = (failures[group] ?: 0) + 1
        failureRuns += group to (if (runGroup == group) runMs else 0L)
        while (failureRuns.size > MAX_RUNS) failureRuns.removeAt(0)
        interrupt()
    }

    /** Přerušení měření (čtečka odpojená, čtení nejde): rozběhnutý úsek se nepočítá dál. */
    fun interrupt() { runGroup = null; runMs = 0 }

    fun serialize(): String = buildString {
        ms.forEach { (g, v) -> append("ms.$g=$v\n") }
        failures.forEach { (g, v) -> append("failures.$g=$v\n") }
        longest.forEach { (g, v) -> append("longest.$g=$v\n") }
        failureRuns.forEach { (g, v) -> append("run.$g=$v\n") }
    }

    fun summary(): String {
        val groups = (ms.keys + failures.keys).distinct()
        if (groups.isEmpty()) return "no data yet (the reader must be connected and the card readable)"
        return buildList {
            for (g in groups) {
                val t = ms[g] ?: 0
                val n = failures[g] ?: 0
                val rate = if (n > 0) "$n failure${if (n == 1) "" else "s"} (one per ${duration(t / n)})" else "0 failures"
                add("$g: ${duration(t)} monitored, $rate, longest run without failure ${duration(longest[g] ?: 0)}")
            }
            runGroup?.let { add("current run: $it ${duration(runMs)}") }
            if (failureRuns.isNotEmpty())
                add("runs before the last failures (since attach or power change): " + failureRuns.takeLast(10).joinToString(", ") { "${it.first} ${duration(it.second)}" })
        }.joinToString("\n")
    }

    companion object {
        const val MAX_GAP_MS = 120_000L
        private const val MAX_RUNS = 50

        /** Skupina napájení: `batt` → battery, nabíječka (AC, USB, wireless, dock) → charger, jinak unknown. */
        fun group(source: String) = when (source) { "batt" -> "battery"; "?" -> "unknown"; else -> "charger" }

        fun parse(text: String): ExposureStats {
            val s = ExposureStats()
            for (line in text.lines()) {
                val key = line.substringBefore('=', "")
                val v = line.substringAfter('=', "").toLongOrNull() ?: continue
                val g = key.substringAfter('.', "")
                if (g.isEmpty()) continue
                when (key.substringBefore('.')) {
                    "ms" -> s.ms[g] = v
                    "failures" -> s.failures[g] = v.toInt()
                    "longest" -> s.longest[g] = v
                    "run" -> s.failureRuns += g to v
                }
            }
            return s
        }

        fun duration(ms: Long): String {
            val s = ms / 1000
            return when {
                s < 60 -> "$s s"
                s < 3600 -> "${s / 60} min"
                else -> String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60)
            }
        }
    }
}

/** Drží statistiku v paměti a ukládá ji do `exposure.txt` (mimo „Clear“ časové osy; maže ji jen „Reset exposure statistics“). */
object ExposureTracker {
    private const val FILE = "exposure.txt"
    private const val SAVE_EVERY_MS = 60_000L
    private val lock = Any()
    private var stats: ExposureStats? = null
    private var lastTick = 0L
    private var lastSave = 0L

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE)
    private fun load(ctx: Context): ExposureStats = stats ?: ExposureStats.parse(file(ctx).takeIf { it.exists() }?.readText().orEmpty()).also { stats = it }
    private fun group(ctx: Context) = ExposureStats.group(UsbPower.source(ReaderDiagnostics.snapshot(ctx).plugged))
    private fun save(ctx: Context, now: Long) { file(ctx).writeText(load(ctx).serialize()); lastSave = now }

    /** Čtečka je připojená a probe čtení se povedlo. */
    fun ok(ctx: Context, now: Long) = synchronized(lock) {
        val s = load(ctx)
        s.tick(group(ctx), if (lastTick > 0) now - lastTick else 0)
        lastTick = now
        if (now - lastSave >= SAVE_EVERY_MS) save(ctx, now)
    }

    /** První chyba čtení po období, kdy se četlo. */
    fun failed(ctx: Context, now: Long) = synchronized(lock) {
        load(ctx).failure(group(ctx))
        lastTick = 0
        save(ctx, now)
    }

    /** Čtečka zmizela nebo čtení nejde (už po chybě): měření se přeruší, čas se nepočítá. */
    fun idle(ctx: Context) = synchronized(lock) {
        if (lastTick > 0 || load(ctx).runGroup != null) { load(ctx).interrupt(); lastTick = 0; save(ctx, System.currentTimeMillis()) }
    }

    fun summary(ctx: Context): String = synchronized(lock) { load(ctx).summary() }

    fun reset(ctx: Context) = synchronized(lock) { stats = ExposureStats(); lastTick = 0; file(ctx).delete(); Unit }
}
