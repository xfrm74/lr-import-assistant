package cz.soukr.lrrenamer

import java.io.File

/** Diagnostika: přečte metadata všech souborů na kartě a spočítá, co se nepodařilo a proč. */
object MetadataCheck {
    private val VIDEO = setOf("mov", "mp4", "avi")

    fun openFileDescriptors(): Int = File("/proc/self/fd").list()?.size ?: -1

    fun run(scan: CardScan, onProgress: (done: Int, total: Int) -> Unit): String {
        val start = System.nanoTime()
        var ok = 0
        var noExif = 0
        val errors = linkedMapOf<String, Pair<Int, String>>()   // zpráva -> (počet, první soubor)
        var firstFailAt = -1
        var maxFd = 0
        scan.files.forEachIndexed { i, f ->
            try {
                val got = if (f.extension.lowercase() in VIDEO) {
                    VideoReader.creationTime(f.source, f.extension) != null
                } else {
                    ExifReader.readOrThrow(f.source)?.dateTimeOriginal != null
                }
                if (got) ok++ else {
                    noExif++
                    if (firstFailAt < 0) firstFailAt = i
                }
            } catch (e: Throwable) {
                val msg = "${e.javaClass.simpleName}: ${e.message}"
                val prev = errors[msg]
                errors[msg] = ((prev?.first ?: 0) + 1) to (prev?.second ?: f.name)
                if (firstFailAt < 0) firstFailAt = i
            }
            maxFd = maxOf(maxFd, openFileDescriptors())
            if (i % 25 == 0) onProgress(i + 1, scan.files.size)
        }
        val sec = (System.nanoTime() - start) / 1_000_000_000.0
        val err = if (errors.isEmpty()) "žádné" else
            errors.entries.take(3).joinToString("\n") { (m, v) -> "    ${v.first}× $m (např. ${v.second})" }
        return "Kontrola všech ${scan.files.size} souborů za ${"%.1f".format(sec)} s\n" +
            "  s časem: $ok, bez času: $noExif\n" +
            "  první neúspěch na pozici: ${if (firstFailAt < 0) "-" else firstFailAt}\n" +
            "  max. otevřených deskriptorů: $maxFd\n" +
            "  chyby: $err"
    }
}
