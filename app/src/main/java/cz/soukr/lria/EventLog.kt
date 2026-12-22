package cz.soukr.lria

import java.io.File

/**
 * Soubor s časovou osou. Aktuální soubor se po [maxBytes] otočí do `.1` až `.3` (dohromady asi 8 MB); starší se zahodí.
 * „Clear“ vše připojí k záloze `.cleared`, ze které to [undoClear] vrátí. Řádky, které nejde zapsat (plné úložiště),
 * čekají v paměti a zapíšou se později; kolik se jich ztratilo, je pak v ose napsané. Nikdy nevyhazuje výjimku.
 * Bez Androidu, aby šel testovat.
 */
class EventLog(dir: File, private val maxBytes: Long = 2L * 1024 * 1024, private val maxPending: Int = 500) {
    private val cur = File(dir, NAME)
    private val generations = (1..3).map { File(dir, "$NAME.$it") }   // první = nejnovější
    private val cleared = File(dir, "$NAME.cleared")
    private val pending = ArrayDeque<String>()
    private var lost = 0

    init {
        // Záloha z verze 0.2.136.
        val old = File(dir, "$NAME.old")
        if (old.exists() && !cleared.exists()) old.renameTo(cleared)
    }

    /** Zapíše řádek (včetně konce řádku). `false` = zatím jen v paměti. */
    @Synchronized fun append(line: String): Boolean {
        pending.addLast(line)
        while (pending.size > maxPending) { pending.removeFirst(); lost++ }
        rotate()
        val note = if (lost > 0) "($lost older lines could not be written and are lost, storage was full)\n" else ""
        if (!SafeFiles.append(cur, note + pending.joinToString(""))) return false
        pending.clear(); lost = 0
        return true
    }

    private fun rotate() {
        if (cur.length() <= maxBytes) return
        generations.last().delete()
        for (i in generations.size - 1 downTo 1) if (generations[i - 1].exists()) generations[i - 1].renameTo(generations[i])
        cur.renameTo(generations[0])
    }

    /** Nejnovější řádky jako první. */
    @Synchronized fun recent(limit: Int): List<String> {
        var out = pending.map { it.trimEnd('\n') }.takeLast(limit)
        for (f in listOf(cur) + generations) {
            if (out.size >= limit) break
            out = SafeFiles.tail(f, limit - out.size) + out
        }
        return out.reversed()
    }

    @Synchronized fun clear(): Boolean {
        val files = (generations.reversed() + cur).filter { it.exists() }
        if (files.isEmpty()) return false
        // Nejdřív záloha, až potom mazání; když se zálohovat nepovede, osa zůstane, jak je.
        if (!SafeFiles.append(cleared, files.joinToString("") { SafeFiles.read(it) })) return false
        files.forEach { it.delete() }
        return true
    }

    @Synchronized fun canUndo() = cleared.exists()

    /** Vrátí vše, co „Clear“ odložil, před současné řádky. */
    @Synchronized fun undoClear(): Boolean {
        if (!cleared.exists()) return false
        val oldest = generations.lastOrNull { it.exists() }
        if (oldest == null) return cleared.renameTo(generations[0])
        return SafeFiles.replace(oldest, SafeFiles.read(cleared) + SafeFiles.read(oldest)) && cleared.delete()
    }

    companion object { private const val NAME = "reader-events.log" }
}
