package cz.soukr.lria

import java.io.File

/**
 * Soubor s časovou osou: přidávání řádků, otáčení při dosažení limitu a záloha při „Clear“. Drží dva soubory
 * (aktuální a otočený, dohromady asi 4 MB, tedy desítky hodin); při dalším otočení se nejstarší část zahodí.
 * „Clear“ obojí slije do `reader-events.log.cleared`. Bez Androidu, aby šel testovat.
 */
class EventLog(dir: File, private val maxBytes: Long = 2L * 1024 * 1024) {
    private val cur = File(dir, "reader-events.log")
    private val rotated = File(dir, "reader-events.log.1")
    private val cleared = File(dir, "reader-events.log.cleared")
    private val lock = Any()

    fun append(line: String) = synchronized(lock) {
        if (cur.length() > maxBytes) { rotated.delete(); cur.renameTo(rotated) }
        cur.appendText(line)
    }

    /** Nejnovější řádky jako první; když je v aktuálním souboru málo, doplní se z otočeného. */
    fun recent(limit: Int): List<String> = synchronized(lock) {
        val now = if (cur.exists()) cur.readLines() else emptyList()
        val all = if (now.size >= limit || !rotated.exists()) now else rotated.readLines().takeLast(limit - now.size) + now
        all.takeLast(limit).reversed()
    }

    /** Přesune celou osu do zálohy (starší záloha se přepíše). Vrací, zda bylo co přesouvat. */
    fun clear(): Boolean = synchronized(lock) {
        val text = (if (rotated.exists()) rotated.readText() else "") + (if (cur.exists()) cur.readText() else "")
        if (text.isEmpty()) return false
        cleared.writeText(text)
        cur.delete(); rotated.delete()
        true
    }
}
