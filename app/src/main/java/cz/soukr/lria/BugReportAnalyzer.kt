package cz.soukr.lria

import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Projde hlášení chyby sdílené do appky (zip, nebo prostý text) a vypíše jen to, co k výpadku čtečky stačí:
 * závěr v několika řádcích, pár prvních a posledních řádků od každého druhu události a stav USB a baterie z `dumpsys`.
 * Čte se po řádcích jako proud (soubory mají stovky MB). Stejný řádek se počítá jednou (dmesg bývá v hlášení víckrát).
 */
object BugReportAnalyzer {
    class Kind(val label: String, val regex: Regex, val head: Int = 3, val tail: Int = 2) {
        /** Druh, u něhož je důležitý konec záznamu (jen poslední řádky). */
        val keepLast: Boolean get() = head == 0
    }

    private val kinds = listOf(
        Kind("USB link reset / disconnect", Regex("""warm reset|usb \d+-[\d.]+: (USB disconnect|reset|device not accepting|device descriptor read)|xhci.*(error|died|halt)""", RegexOption.IGNORE_CASE)),
        Kind("Disk offline (Unit Attention)", Regex("""Unit Attention|offline or changed|Medium not present|ASC=0x28""", RegexOption.IGNORE_CASE)),
        Kind("I/O error on disk", Regex("""I/O error, dev sd|Buffer I/O error""")),
        Kind("Volume (read-only, bad removal)", Regex("""Filesystem has been set read-only|Mounted as Read-Only|BAD_REMOVAL|exFAT-fs.*(error|fail)""", RegexOption.IGNORE_CASE)),
        Kind("USB device connected", Regex("""usb \d+-[\d.]+: new \S+ USB device number""", RegexOption.IGNORE_CASE)),
        Kind("io_stats of the reader disk", Regex("""io_stats: !@ 8,\d+ r"""), head = 0, tail = 4),
    )

    /** Úseky `dumpsys`, z nichž se berou řádky s klíčovými slovy. */
    private class Section(val label: String, val header: String, val keep: Regex, val max: Int)
    private val sections = listOf(
        Section("dumpsys usb", "DUMP OF SERVICE usb:", Regex("""port|power|role|connected|current|supplied|mode|sink|source""", RegexOption.IGNORE_CASE), 20),
        Section("dumpsys battery", "DUMP OF SERVICE battery:", Regex("""powered|status|health|level|voltage|current|charg|plugged""", RegexOption.IGNORE_CASE), 12),
    )

    private val kernelTime = Regex("""\[\s*(\d+\.\d+)\]""")
    /** Kernelový řádek ve dvou podobách (`[t] [3: vlákno: pid] zpráva` a `<3>[t][ Tpid] zpráva`): shodný čas a zpráva = jeden řádek. */
    private val kernelLine = Regex("""^(?:<\d>)?\[\s*(\d+\.\d+)\](?:\s*\[[^\]]*\])?\s*(.*)$""")
    private fun dedupeKey(line: String): String = kernelLine.matchEntire(line.trim())?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: line.trim()
    const val MAX_ALL = 500
    private const val MAX_LINE = 200
    private const val IGNORE_LONGER = 600   // dlouhé řádky jsou data (base64, csv), ne hlášení jádra

    class Result(
        val lines: Int,
        private val counts: Map<String, Int>,
        private val shown: Map<String, List<String>>,
        private val firstLast: Map<String, Pair<String, String>>,
        private val sections: Map<String, List<String>>,
        private val all: Map<String, List<String>> = emptyMap(),
        private val chain: String? = null,
    ) {
        val total: Int get() = counts.values.sum()

        private fun time(line: String) = kernelTime.find(line)?.groupValues?.get(1)?.let { "[$it]" } ?: "?"

        /** Jednořádkový souhrn pro časovou osu. */
        fun summary(): String = if (total == 0) "no matching lines"
        else counts.filter { it.value > 0 }.entries.joinToString(", ") { "${it.value}× ${it.key}" }

        /** Závěr: co se stalo a kdy (kernel čas v sekundách od startu systému). */
        private fun findings(): List<String> = buildList {
            chain?.let { add(it) }
            fun n(label: String) = counts[label] ?: 0
            fun span(label: String) = firstLast[label]?.let { (f, l) -> if (f == l) "at ${time(f)}" else "from ${time(f)} to ${time(l)}" }.orEmpty()
            val usb = kinds[0].label; val off = kinds[1].label; val io = kinds[2].label; val vol = kinds[3].label
            add(if (n(usb) > 0) "USB link: ${n(usb)} reset/disconnect lines ${span(usb)}" else "USB link: no reset or disconnect in the log")
            add(if (n(off) > 0) "Disk went offline: ${n(off)} lines ${span(off)}" else "Disk offline: not seen")
            add(if (n(io) > 0) "I/O errors on the disk: ${n(io)} ${span(io)}" else "I/O errors on the disk: none")
            add(if (n(vol) > 0) "Volume events: ${n(vol)} (bad removal, read-only, fsck)" else "Volume events: none")
        }

        /** Všechny nalezené řádky (každý jednou; nejvýš [MAX_ALL] od každého druhu) a použité sekce `dumpsys`, k pozdějšímu rozboru. */
        fun fullText(): String = buildString {
            appendLine("Bug report, full extract ($lines lines scanned; each distinct line once, at most $MAX_ALL per kind; times are kernel seconds since boot)")
            findings().forEach { appendLine("• $it") }
            for (k in kinds) {
                val l = all[k.label].orEmpty()
                if (l.isEmpty()) continue
                val total = counts[k.label] ?: 0
                appendLine()
                appendLine("== ${k.label} ($total lines${if (l.size < total) ", showing ${if (k.keepLast) "last" else "first"} ${l.size}" else ""})")
                l.forEach { appendLine(it) }
            }
            for ((name, l) in sections) {
                if (l.isEmpty()) continue
                appendLine()
                appendLine("== $name")
                l.forEach { appendLine(it) }
            }
        }

        fun text(): String = buildString {
            appendLine("Bug report ($lines lines scanned; each distinct line counted once; times are kernel seconds since boot)")
            findings().forEach { appendLine("• $it") }
            for (k in kinds) {
                val h = shown[k.label].orEmpty()
                if (h.isEmpty()) continue
                val omitted = (counts[k.label] ?: 0) - h.size
                appendLine()
                appendLine("== ${k.label}")
                val headN = minOf(k.head, h.size)
                h.take(headN).forEach { appendLine(it) }
                if (omitted > 0) appendLine("… $omitted more …")
                h.drop(headN).forEach { appendLine(it) }
            }
            for ((name, l) in sections) {
                if (l.isEmpty()) continue
                appendLine()
                appendLine("== $name")
                l.forEach { appendLine(it) }
            }
        }
    }

    /** Hledání v řádcích. */
    fun scan(lines: Sequence<String>): Result {
        val head = kinds.associate { it.label to ArrayList<String>() }
        val tail = kinds.associate { it.label to ArrayDeque<String>() }
        val seen = kinds.associate { it.label to HashSet<String>() }
        val counts = kinds.associate { it.label to 0 }.toMutableMap()
        val first = HashMap<String, String>(); val last = HashMap<String, String>()
        val all = kinds.associate { it.label to ArrayDeque<String>() }
        val found = sections.associate { it.label to ArrayList<String>() }
        var active: Section? = null
        var captured = 0
        val done = HashSet<String>()
        var warmT: Double? = null; var offT: Double? = null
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
                if (!seen.getValue(k.label).add(dedupeKey(raw))) break
                val kt = kernelLine.matchEntire(raw.trim())?.groupValues?.get(1)?.toDoubleOrNull()
                if (kt != null) {
                    if (warmT == null && raw.contains("do warm reset")) warmT = kt
                    if (offT == null && (raw.contains("ASC=0x28") || raw.contains("offline or changed"))) offT = kt
                }
                counts[k.label] = counts.getValue(k.label) + 1
                first.putIfAbsent(k.label, line); last[k.label] = line
                val a = all.getValue(k.label)
                if (k.keepLast) { a.addLast(line); if (a.size > MAX_ALL) a.removeFirst() }   // io_stats: poslední
                else if (a.size < MAX_ALL) a.addLast(line)
                val h = head.getValue(k.label)
                if (h.size < k.head) h.add(line)
                else { val t = tail.getValue(k.label); t.addLast(line); if (t.size > k.tail) t.removeFirst() }
                break
            }
        }
        val shown = kinds.associate { it.label to head.getValue(it.label) + tail.getValue(it.label) }
        return Result(n, counts, shown, kinds.mapNotNull { k -> first[k.label]?.let { k.label to (it to last.getValue(k.label)) } }.toMap(), found, all.mapValues { it.value.toList() },
            if (warmT != null && offT != null && offT >= warmT) "Chain: USB link warm reset [$warmT] → disk offline [$offT] (+${"%.1f".format(Locale.ROOT, offT - warmT)} s)" else null)
    }

    /** Zip se hlášením (všechny textové soubory v něm), nebo prostý text. */
    fun analyse(input: InputStream): Result {
        val buffered = input.buffered()
        buffered.mark(4)
        val magic = ByteArray(2).also { buffered.read(it) }
        buffered.reset()
        val isZip = magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()
        if (!isZip) return buffered.reader().useLines { scan(it) }
        val zip = ZipInputStream(buffered)
        val merged = sequence {
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !e.name.endsWith(".txt")) continue
                val r = zip.bufferedReader()
                while (true) yield(r.readLine() ?: break)
            }
        }
        return scan(merged)
    }
}
