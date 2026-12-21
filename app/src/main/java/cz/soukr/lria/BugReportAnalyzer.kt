package cz.soukr.lria

import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Projde hlášení chyby z Vývojářských možností (zip, nebo rozbalená složka) a vybere řádky kolem výpadku čtečky:
 * reset USB portu, `Unit Attention`, odhození zařízení jádrem, I/O chyby disku, hlášení `vold`/`io_stats`
 * a z `dumpsys` stav USB a baterie. Čte se po řádcích jako proud, takže velikost souboru (stovky MB) nevadí.
 * Stejný řádek se počítá jednou (dmesg bývá v hlášení víckrát). Nic se nikam neukládá.
 */
object BugReportAnalyzer {
    class Kind(val label: String, val regex: Regex, val keepLast: Boolean = false)

    val kinds = listOf(
        Kind("USB reset / disconnect", Regex("""warm reset|usb \d+-[\d.]+: (USB disconnect|reset|device not accepting|device descriptor read)|xhci.*(error|died|halt)""", RegexOption.IGNORE_CASE)),
        Kind("SCSI Unit Attention / offline", Regex("""Unit Attention|offline or changed|Medium not present|ASC=0x28|sd \d+:\d+:\d+:\d+.*(error|fail|offline)""", RegexOption.IGNORE_CASE)),
        Kind("I/O error on disk", Regex("""I/O error, dev sd|Buffer I/O error|blk_update_request|\bEIO\b""")),
        Kind("vold / volume (read-only, fsck, bad removal)", Regex("""vold.*(read-only|ro mount|fsck|corrupt|bad removal|unmount|Failed)|StorageManager.*(read-only|BAD_REMOVAL)""", RegexOption.IGNORE_CASE)),
        Kind("io_stats of the reader disk (last ones)", Regex("""io_stats: !@ 8,\d+ r"""), keepLast = true),
    )

    /** Úseky `dumpsys`, z nichž se berou řádky s klíčovými slovy. */
    private class Section(val label: String, val header: String, val keep: Regex, val max: Int)
    private val sections = listOf(
        Section("dumpsys usb", "DUMP OF SERVICE usb:", Regex("""port|power|role|connected|current|supplied|contaminant|mode|status|sink|source""", RegexOption.IGNORE_CASE), 40),
        Section("dumpsys battery", "DUMP OF SERVICE battery:", Regex("""powered|status|health|level|voltage|current|charg|temperature|plugged""", RegexOption.IGNORE_CASE), 25),
    )

    class Result(
        val file: String, val lines: Int, val hits: Map<String, List<String>>, val counts: Map<String, Int>,
        val sections: Map<String, List<String>> = emptyMap(),
    ) {
        val total: Int get() = counts.values.sum()
        fun summary(): String = if (total == 0) "no matching lines" else counts.filter { it.value > 0 }.entries.joinToString(", ") { "${it.value}× ${it.key}" }
        fun text(): String = buildString {
            appendLine("Bug report: $file ($lines lines scanned)")
            appendLine(summary() + " (each distinct line counted once)")
            for (k in kinds) {
                val h = hits[k.label].orEmpty()
                if (h.isEmpty()) continue
                appendLine()
                appendLine("== ${k.label} (${counts[k.label]} lines${if (h.size < (counts[k.label] ?: 0)) ", showing ${if (k.keepLast) "last" else "first"} ${h.size}" else ""})")
                h.forEach { appendLine(it) }
            }
            for ((name, l) in sections) {
                if (l.isEmpty()) continue
                appendLine()
                appendLine("== $name")
                l.forEach { appendLine(it) }
            }
        }
    }

    private const val MAX_PER_KIND = 40
    private const val MAX_LINE = 240
    private const val IGNORE_LONGER = 600   // dlouhé řádky jsou data (base64, csv), ne hlášení jádra

    /** Hledání v řádcích; [file] je jen název do výpisu. */
    fun scan(file: String, lines: Sequence<String>): Result {
        val hits = kinds.associate { it.label to ArrayDeque<String>() }
        val seen = kinds.associate { it.label to HashSet<String>() }
        val counts = kinds.associate { it.label to 0 }.toMutableMap()
        val found = sections.associate { it.label to ArrayList<String>() }
        var active: Section? = null
        var captured = 0
        val done = HashSet<String>()
        var n = 0
        for (raw in lines) {
            n++
            if (raw.length > IGNORE_LONGER) continue
            val sec = active
            if (sec != null) {
                if (raw.startsWith("-------") || raw.startsWith("DUMP OF SERVICE") || captured++ > 400) active = null
                else if (sec.keep.containsMatchIn(raw) && found.getValue(sec.label).size < sec.max) found.getValue(sec.label).add(raw.trim().take(MAX_LINE))
            }
            for (s in sections) if (raw.contains(s.header) && done.add(s.label)) { active = s; captured = 0 }
            for (k in kinds) {
                if (!k.regex.containsMatchIn(raw)) continue
                val line = raw.trim().take(MAX_LINE)
                if (!seen.getValue(k.label).add(line)) break
                counts[k.label] = counts.getValue(k.label) + 1
                val q = hits.getValue(k.label)
                if (k.keepLast) { q.addLast(line); if (q.size > MAX_PER_KIND) q.removeFirst() }
                else if (q.size < MAX_PER_KIND) q.addLast(line)
                break
            }
        }
        return Result(file, n, hits.mapValues { it.value.toList() }, counts, found)
    }

    /** Zip se hlášením (všechny textové soubory v něm), nebo prostý text. */
    fun analyse(name: String, input: InputStream): Result {
        val buffered = input.buffered()
        buffered.mark(4)
        val magic = ByteArray(2).also { buffered.read(it) }
        buffered.reset()
        val isZip = magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()
        if (!isZip) return buffered.reader().useLines { scan(name, it) }
        val zip = ZipInputStream(buffered)
        val merged = sequence {
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !e.name.endsWith(".txt")) continue
                val r = zip.bufferedReader()
                while (true) yield(r.readLine() ?: break)
            }
        }
        return scan(name, merged)
    }

    /** Nalezené hlášení: zip, složka s rozbaleným hlášením, nebo samotný txt přímo v kořeni. */
    class Candidate(val file: File, val label: String, val modified: Long)

    private fun isReportName(f: File): Boolean {
        val n = f.name.lowercase(Locale.ROOT)
        return f.isFile && n.endsWith(".txt") && (n.startsWith("bugreport") || n.startsWith("dumpstate"))
    }

    private fun zipHasReport(f: File): Boolean = try {
        ZipFile(f).use { z -> z.entries().asSequence().any { e ->
            val n = e.name.substringAfterLast('/').lowercase(Locale.ROOT)
            !e.isDirectory && n.endsWith(".txt") && (n.startsWith("bugreport") || n.startsWith("dumpstate"))
        } }
    } catch (_: Exception) { false }

    /**
     * Hlášení chyby v [root] a podsložkách (nejnovější první). Pozná je podle obsahu, ne podle názvu složky: složka je
     * hlášení, když v ní leží `bugreport*.txt` nebo `dumpstate*.txt`; zip, když takový soubor obsahuje (název se může
     * po sdílení změnit, např. `DOC-20261221-WA0001`).
     */
    fun list(root: File, maxDepth: Int = 6): List<Candidate> {
        val out = ArrayList<Candidate>()
        fun visit(dir: File, depth: Int) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            if (dir != root && children.any { isReportName(it) }) {
                out += Candidate(dir, dir.relativeTo(root).path + "/", children.filter { isReportName(it) }.maxOf { it.lastModified() })
                return
            }
            for (c in children) when {
                c.isDirectory && depth < maxDepth -> visit(c, depth + 1)
                c.isFile && c.name.lowercase(Locale.ROOT).endsWith(".zip") && zipHasReport(c) -> out += Candidate(c, c.relativeTo(root).path, c.lastModified())
                dir == root && isReportName(c) -> out += Candidate(c, c.relativeTo(root).path, c.lastModified())
            }
        }
        visit(root, 0)
        return out.sortedByDescending { it.modified }
    }

    /** Projde vybrané hlášení: zip celý, složku se všemi `.txt` včetně podsložek, nebo jeden soubor. */
    fun analyse(c: Candidate): Result = when {
        c.file.isDirectory -> {
            val files = c.file.walkTopDown().maxDepth(8).filter { it.isFile && it.name.endsWith(".txt") }.sortedBy { it.path }.toList()
            val merged = sequence { for (t in files) t.bufferedReader().use { r -> while (true) yield(r.readLine() ?: break) } }
            scan("${c.label} (${files.size} files)", merged)
        }
        else -> c.file.inputStream().use { analyse(c.label, it) }
    }
}
