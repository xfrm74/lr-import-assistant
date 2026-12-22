package cz.soukr.lria

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Zápis diagnostických souborů, který nikdy nevyhodí výjimku (plné úložiště nesmí shodit import) a nenechá po sobě
 * poškozený soubor.
 */
object SafeFiles {
    /**
     * Připojí text. Když se zápis nepovede celý, vrátí soubor na původní délku a vrací `false`. Po řádku utrženém
     * zabitím procesu začne na novém řádku.
     */
    fun append(f: File, text: String): Boolean = try {
        RandomAccessFile(f, "rw").use { r ->
            val start = r.length()
            try {
                val torn = start > 0 && run { r.seek(start - 1); r.read() != '\n'.code }
                r.seek(start)
                r.write((if (torn) "\n$text" else text).toByteArray())
                true
            } catch (_: Exception) {
                runCatching { r.setLength(start) }
                false
            }
        }
    } catch (_: Exception) {
        false
    }

    /** Nahradí obsah souboru najednou (dočasný soubor, fsync, přejmenování): vždy zůstane starý, nebo celý nový. */
    fun replace(f: File, text: String): Boolean {
        val tmp = File(f.path + ".tmp")
        return try {
            FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            tmp.renameTo(f).also { if (!it) tmp.delete() }
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    /** Text souboru, nebo prázdný řetězec, když neexistuje či nejde přečíst. */
    fun read(f: File): String = runCatching { if (f.exists()) f.readText() else "" }.getOrDefault("")

    /** Posledních [limit] řádků (nejstarší první); čte se od konce po blocích, ne celý soubor. */
    fun tail(f: File, limit: Int, block: Int = 64 * 1024): List<String> {
        if (limit <= 0 || !f.exists()) return emptyList()
        return runCatching {
            RandomAccessFile(f, "r").use { r ->
                var pos = r.length()
                var data = ByteArray(0)
                // O řádek víc: první řádek bloku může být uříznutý.
                while (pos > 0 && data.count { it == '\n'.code.toByte() } <= limit) {
                    val n = minOf(block.toLong(), pos).toInt()
                    pos -= n
                    val part = ByteArray(n)
                    r.seek(pos)
                    r.readFully(part)
                    data = part + data
                }
                val from = if (pos > 0) data.indexOf('\n'.code.toByte()) + 1 else 0
                String(data, from, data.size - from).removeSuffix("\n").split('\n').takeLast(limit).filter { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }
}
