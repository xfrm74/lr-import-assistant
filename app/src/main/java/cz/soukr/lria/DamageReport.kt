package cz.soukr.lria

import java.io.File
import java.util.Locale
import kotlin.random.Random

/** Text výsledků kontroly poškození nad soubory dávky. Nikdy netvrdí, že je soubor v pořádku. */
object DamageReport {
    /** Kolik souborů se nanejvýš použije na zkoušku kontroly a kolikrát se každý druh poškození zkusí. */
    const val TEST_FILES = 10
    private const val TRIALS = 20
    private const val SHOWN = 5

    fun candidates(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.extension.equals("arw", ignoreCase = true) && !f.name.startsWith(".") }
            .orEmpty().sortedBy { it.name }

    /** Soubory rovnoměrně z celé dávky, ať zkouška neběží jen na sérii stejných záběrů. */
    fun sample(files: List<File>, count: Int = TEST_FILES): List<File> =
        if (files.size <= count) files else List(count) { files[it * files.size / count] }

    private fun load(file: File): Pair<DamageCheck.Raw?, String> = try {
        DamageCheck.load(file) to ""
    } catch (e: DamageCheck.Unsupported) {
        null to e.message.orEmpty()
    } catch (e: OutOfMemoryError) {
        null to "not enough memory"
    } catch (e: Exception) {
        null to CardProbe.causeChain(e)
    }

    fun check(files: List<File>, progress: (Int) -> Unit = {}, tick: () -> Unit = {}): String {
        val suspicious = StringBuilder()
        val unchecked = StringBuilder()
        var bad = 0
        var clean = 0
        var skipped = 0
        files.forEachIndexed { i, file ->
            tick()
            progress(i)
            val (raw, why) = load(file)
            if (raw == null) {
                skipped++
                unchecked.appendLine("${file.name}: $why")
                return@forEachIndexed
            }
            val found = DamageCheck.analyse(raw, tick = tick).findings
            if (found.isEmpty()) clean++ else {
                bad++
                suspicious.appendLine(file.name)
                found.take(SHOWN).forEach { suspicious.appendLine("  " + it.describe(raw.width)) }
                if (found.size > SHOWN) suspicious.appendLine("  … ${found.size - SHOWN} more")
            }
        }
        return buildString {
            appendLine("Suspicious: $bad · No damage found: $clean · Cannot check: $skipped")
            appendLine("“No damage found” does not prove a file is good: damage in smooth areas cannot be seen.")
            if (bad > 0) { appendLine(); appendLine("Suspicious:"); append(suspicious) }
            if (skipped > 0) { appendLine(); appendLine("Cannot check:"); append(unchecked) }
        }
    }

    /** Zkouška kontroly: kolik zdravých souborů hlásí a kolik umělých poškození (jen v paměti) zachytí. */
    fun test(files: List<File>, progress: (Int) -> Unit = {}, tick: () -> Unit = {}): String {
        val random = Random(1)
        val hits = IntArray(DamageCheck.Damage.entries.size)
        var trials = 0
        var tested = 0
        val alarms = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val from = System.currentTimeMillis()
        var checkMillis = 0L
        files.forEachIndexed { i, file ->
            tick()
            progress(i)
            val (raw, why) = load(file)
            if (raw == null || raw.pixels.size < 100_000) {
                skipped += "${file.name}: ${why.ifEmpty { "image too small" }}"
                return@forEachIndexed
            }
            val start = System.currentTimeMillis()
            val whole = DamageCheck.analyse(raw, tick = tick)
            checkMillis += System.currentTimeMillis() - start
            tested++
            whole.findings.firstOrNull()?.let { alarms += "${file.name}: ${it.describe(raw.width)}" }
            repeat(TRIALS) {
                tick()
                for (kind in DamageCheck.Damage.entries) {
                    if (DamageCheck.caught(DamageCheck.damage(raw, kind, random), whole.noise)) hits[kind.ordinal]++
                }
                trials++
            }
        }
        return buildString {
            if (tested == 0) appendLine("No uncompressed Sony ARW to test on.") else {
                appendLine("Test of the check on $tested files (damaged copies exist only in memory)")
                appendLine("Files reported as they are: ${alarms.size} of $tested (false alarms if the files are good)")
                appendLine("Artificial damage caught:")
                DamageCheck.Damage.entries.forEach {
                    appendLine(String.format(Locale.ROOT, "  %s: %.1f %%", it.label, 100.0 * hits[it.ordinal] / trials))
                }
                appendLine(String.format(Locale.ROOT, "Time per file: %.1f s (whole test %d s)", checkMillis / 1000.0 / tested, (System.currentTimeMillis() - from) / 1000))
                alarms.forEach { appendLine(it) }
            }
            skipped.forEach { appendLine("Skipped $it") }
        }
    }
}
