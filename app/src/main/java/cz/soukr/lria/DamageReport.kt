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

    /** Všechny fotky a videa dávky. */
    fun candidates(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.extension.lowercase() in FileCheck.MEDIA && !f.name.startsWith(".") }
            .orEmpty().sortedBy { it.name }

    /** Zkouška přesnosti umí jen ARW. */
    fun arwCandidates(dir: File): List<File> = candidates(dir).filter { it.extension.equals("arw", ignoreCase = true) }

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

    /** [clean] = prošla se obrazová data, [structure] = jen stavba souboru, [skipped] = zkontrolovat nešlo. */
    class CheckResult(
        val text: String, val suspects: List<Suspect>, val clean: Int = 0, val skipped: Int = 0, val structure: Int = 0,
    )

    /** Kolik podezřelých souborů dostane obrázek (kvůli paměti). */
    private const val PICTURES = 30

    fun check(
        files: List<File>, progress: (Int) -> Unit = {}, tick: () -> Unit = {},
        /** Nový název → původní název z karty, aby šlo snímek dohledat. */
        originals: Map<String, String> = emptyMap(),
        /** `false` = obrázky se nekreslí hned (nakreslí je až [redraw] při zobrazení). */
        pictures: Boolean = true,
    ): CheckResult {
        val suspects = mutableListOf<Suspect>()
        val unchecked = StringBuilder()
        var clean = 0
        var skipped = 0
        var structure = 0
        files.forEachIndexed { i, file ->
            tick()
            progress(i)
            val title = file.name + originals[file.name]?.let { " (was $it)" }.orEmpty()
            var raw: DamageCheck.Raw? = null
            if (file.extension.equals("arw", ignoreCase = true)) try {
                raw = DamageCheck.load(file)
            } catch (e: DamageCheck.Damaged) {
                suspects += Suspect(title, listOf(e.message.orEmpty()), null, null, file, unreadable = true)
                return@forEachIndexed
            } catch (_: Exception) {
                // Komprimovaný nebo neúplný ARW: ověří se aspoň stavba souboru níž.
            }
            if (raw == null) {
                val r = try {
                    FileCheck.check(file)
                } catch (e: OutOfMemoryError) {
                    FileCheck.Result(FileCheck.Depth.NONE, "not enough memory")
                } catch (e: Exception) {
                    FileCheck.Result(FileCheck.Depth.NONE, "cannot be read (${e.javaClass.simpleName})")
                }
                when {
                    r.depth == FileCheck.Depth.NONE -> { skipped++; unchecked.appendLine("${file.name}: ${r.problem}") }
                    r.problem != null -> suspects += Suspect(title, listOf(r.problem), null, null, file, unreadable = r.unreadable)
                    r.depth == FileCheck.Depth.FULL -> clean++
                    else -> structure++
                }
                return@forEachIndexed
            }
            val found = DamageCheck.analyse(raw, tick = tick).findings
            if (found.isEmpty()) clean++ else {
                val lines = found.take(SHOWN).map { it.describe(raw.width) } +
                    listOfNotNull(if (found.size > SHOWN) "… ${found.size - SHOWN} more" else null)
                val draw = pictures && suspects.count { it.overview != null } < PICTURES
                suspects += Suspect(
                    title, lines,
                    if (draw) DamagePicture.overview(raw, found) else null,
                    if (draw) DamagePicture.detail(raw, found) else null,
                    file, found, orientation = ExifReader.thumbnail(LocalFileSource(file))?.orientation ?: 1,
                )
            }
        }
        val text = buildString {
            appendLine("Suspicious: ${suspects.size} · No damage found: $clean · Cannot check: $skipped · Structure only: $structure")
            appendLine("“No damage found” does not prove a file is good: damage in smooth areas cannot be seen.")
            if (suspects.isNotEmpty()) {
                appendLine(); appendLine("Suspicious:")
                suspects.forEach { s -> appendLine(s.title); s.lines.forEach { appendLine("  $it") } }
            }
            if (skipped > 0) { appendLine(); appendLine("Cannot check:"); append(unchecked) }
        }
        return CheckResult(text, suspects, clean, skipped, structure)
    }

    /** Obrázky k uloženému výsledku (neukládají se): nakreslí se znovu ze souborů, které v telefonu ještě jsou. */
    fun redraw(result: CheckResult): CheckResult {
        var drawn = 0
        val suspects = result.suspects.map { s ->
            if (s.findings.isEmpty() || drawn >= PICTURES) return@map s
            val raw = try { DamageCheck.load(s.file) } catch (e: Exception) { return@map s } catch (e: OutOfMemoryError) { return@map s }
            drawn++
            Suspect(
                s.title, s.lines, DamagePicture.overview(raw, s.findings), DamagePicture.detail(raw, s.findings),
                s.file, s.findings, s.unreadable, s.orientation,
            )
        }
        return CheckResult(result.text, suspects, result.clean, result.skipped, result.structure)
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
