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

    /** Podezřelý soubor s náhledy; [title] má i původní název z karty. */
    class Suspect(
        val title: String, val lines: List<String>, val overview: DamagePicture?, val detail: DamagePicture?,
        val file: File, val findings: List<DamageCheck.Finding> = emptyList(),
        /** Soubor nejde otevřít vůbec (chybí hlavička). */
        val unreadable: Boolean = false,
        /** EXIF Orientation, ať snímek na výšku neleží na boku. */
        val orientation: Int = 1,
    )

    class CheckResult(val text: String, val suspects: List<Suspect>, val clean: Int = 0, val skipped: Int = 0)

    /** Kolik podezřelých souborů dostane obrázek (kvůli paměti). */
    private const val PICTURES = 30

    fun check(
        files: List<File>, progress: (Int) -> Unit = {}, tick: () -> Unit = {},
        /** Nový název → původní název z karty, aby šlo snímek dohledat. */
        originals: Map<String, String> = emptyMap(),
    ): CheckResult {
        val suspects = mutableListOf<Suspect>()
        val unchecked = StringBuilder()
        var clean = 0
        var skipped = 0
        files.forEachIndexed { i, file ->
            tick()
            progress(i)
            val title = file.name + originals[file.name]?.let { " (was $it)" }.orEmpty()
            val raw: DamageCheck.Raw
            try {
                raw = DamageCheck.load(file)
            } catch (e: DamageCheck.Damaged) {
                suspects += Suspect(title, listOf(e.message.orEmpty()), null, null, file, unreadable = true)
                return@forEachIndexed
            } catch (e: Exception) {
                val why = if (e is DamageCheck.Unsupported) e.message else "cannot be read (${e.javaClass.simpleName})"
                skipped++
                unchecked.appendLine("${file.name}: $why")
                return@forEachIndexed
            }
            val found = DamageCheck.analyse(raw, tick = tick).findings
            if (found.isEmpty()) clean++ else {
                val lines = found.take(SHOWN).map { it.describe(raw.width) } +
                    listOfNotNull(if (found.size > SHOWN) "… ${found.size - SHOWN} more" else null)
                val draw = suspects.count { it.overview != null } < PICTURES
                suspects += Suspect(
                    title, lines,
                    if (draw) DamagePicture.overview(raw, found) else null,
                    if (draw) DamagePicture.detail(raw, found) else null,
                    file, found, orientation = ExifReader.thumbnail(LocalFileSource(file))?.orientation ?: 1,
                )
            }
        }
        val text = buildString {
            appendLine("Suspicious: ${suspects.size} · No damage found: $clean · Cannot check: $skipped")
            appendLine("“No damage found” does not prove a file is good: damage in smooth areas cannot be seen.")
            if (suspects.isNotEmpty()) {
                appendLine(); appendLine("Suspicious:")
                suspects.forEach { s -> appendLine(s.title); s.lines.forEach { appendLine("  $it") } }
            }
            if (skipped > 0) { appendLine(); appendLine("Cannot check:"); append(unchecked) }
        }
        return CheckResult(text, suspects, clean, skipped)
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
