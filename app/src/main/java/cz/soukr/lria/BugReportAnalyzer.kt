package cz.soukr.lria

import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Projde hlášení chyby z Vývojářských možností (zip, nebo rozbalený .txt) a vybere řádky kolem výpadku čtečky:
 * reset USB portu, `Unit Attention`, odhození zařízení jádrem, I/O chyby disku a hlášení `vold`/`io_stats`.
 * Čte se po řádcích jako proud, takže velikost souboru (stovky MB) nevadí. Nic se nikam neukládá.
 */
object BugReportAnalyzer {
    class Kind(val label: String, val regex: Regex, val keepLast: Boolean = false)

    val kinds = listOf(
        Kind("USB reset / disconnect", Regex("""warm reset|usb \d+-[\d.]+: (USB disconnect|reset|device not accepting|device descriptor read)|xhci.*(error|died|halt)""", RegexOption.IGNORE_CASE)),
        Kind("SCSI Unit Attention / offline", Regex("""Unit Attention|offline or changed|Medium not present|ASC=0x28|sd \d+:\d+:\d+:\d+.*(error|fail|offline)""", RegexOption.IGNORE_CASE)),
        Kind("I/O error on disk", Regex("""I/O error, dev sd|Buffer I/O error|blk_update_request|EIO""", RegexOption.IGNORE_CASE)),
        Kind("vold / volume (read-only, fsck, bad removal)", Regex("""vold.*(read-only|ro mount|fsck|corrupt|bad removal|unmount|Failed)|StorageManager.*(ro|read-only)""", RegexOption.IGNORE_CASE)),
        Kind("io_stats of the reader disk (last ones)", Regex("""io_stats: !@ 8,\d+ r"""), keepLast = true),
    )

    class Result(val file: String, val lines: Int, val hits: Map<String, List<String>>, val counts: Map<String, Int>) {
        val total: Int get() = counts.values.sum()
        fun summary(): String = if (total == 0) "no matching lines" else counts.filter { it.value > 0 }.entries.joinToString(", ") { "${it.value}× ${it.key}" }
        fun text(): String = buildString {
            appendLine("Bug report: $file ($lines lines scanned)")
            appendLine(summary())
            for (k in kinds) {
                val h = hits[k.label].orEmpty()
                if (h.isEmpty()) continue
                appendLine()
                appendLine("== ${k.label} (${counts[k.label]} lines${if (h.size < (counts[k.label] ?: 0)) ", showing ${if (k.keepLast) "last" else "first"} ${h.size}" else ""})")
                h.forEach { appendLine(it) }
            }
        }
    }

    private const val MAX_PER_KIND = 40
    private const val MAX_LINE = 240

    /** Hledání v řádcích; [file] je jen název do výpisu. */
    fun scan(file: String, lines: Sequence<String>): Result {
        val hits = kinds.associate { it.label to ArrayDeque<String>() }
        val counts = kinds.associate { it.label to 0 }.toMutableMap()
        var n = 0
        for (raw in lines) {
            n++
            for (k in kinds) {
                if (!k.regex.containsMatchIn(raw)) continue
                counts[k.label] = counts.getValue(k.label) + 1
                val q = hits.getValue(k.label)
                val line = raw.trim().take(MAX_LINE)
                if (k.keepLast) { q.addLast(line); if (q.size > MAX_PER_KIND) q.removeFirst() }
                else if (q.size < MAX_PER_KIND) q.addLast(line)
                break
            }
        }
        return Result(file, n, hits.mapValues { it.value.toList() }, counts)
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

    private fun looksLikeReport(f: java.io.File): Boolean {
        val n = f.name.lowercase(java.util.Locale.ROOT)
        return f.isFile && (n.startsWith("bugreport") || n.startsWith("dumpstate")) && (n.endsWith(".zip") || n.endsWith(".txt"))
    }

    /** Nejnovější hlášení chyby (zip nebo txt s názvem bugreport… nebo dumpstate…) v [root] a jeho podsložkách. */
    fun latest(root: java.io.File): java.io.File? =
        root.walkTopDown().maxDepth(6).filter { looksLikeReport(it) }.maxByOrNull { it.lastModified() }

    /**
     * Analýza nejnovějšího hlášení z [root] (např. Downloads). Zip se projde celý. U rozbaleného hlášení se projdou
     * všechny `.txt` ve složce nalezeného souboru včetně podsložek; leží-li přímo v [root], jen ten jeden soubor.
     */
    fun analyseLatest(root: java.io.File): Result? {
        val f = latest(root) ?: return null
        if (f.name.lowercase(java.util.Locale.ROOT).endsWith(".zip")) return f.inputStream().use { analyse(f.relativeTo(root).path, it) }
        // Rozbalené hlášení = celá složka nejvyšší úrovně pod root, v níž soubor leží (i když je nejnovější soubor v podsložce).
        val top = f.relativeTo(root).path.substringBefore(java.io.File.separatorChar).takeIf { it != f.name }
        val dir = top?.let { java.io.File(root, it) }
        val files = if (dir == null) listOf(f)
        else dir.walkTopDown().maxDepth(6).filter { it.isFile && it.name.endsWith(".txt") }.sortedBy { it.path }.toList()
        val merged = sequence {
            for (t in files) t.bufferedReader().use { r -> while (true) yield(r.readLine() ?: break) }
        }
        val label = (if (dir != null && files.size > 1) dir.relativeTo(root).path + "/ (${files.size} files)" else f.relativeTo(root).path)
        return scan(label, merged)
    }
}
