package cz.soukr.lria

import java.io.File
import java.io.InputStream
import java.util.zip.CRC32C

/** Záznam z logu o jednom souboru zkopírovaném v dávce. */
data class VerifyEntry(
    val sourcePath: String,
    val destName: String?,
    val size: Long,
    val sourceModified: Long,
    /** CRC32C celého souboru z doby kopírování; `null` u záznamů bez kontrolního součtu. */
    val crc: Long?,
)

/** Dávka z logu pro výběr při kontrole zálohy. */
data class VerifyBatch(val batch: String, val cardUuid: String, val files: Int, val bytes: Long)

/**
 * Kontrola hotové zálohy: soubory jedné dávky se znovu přečtou z karty a porovná se jejich CRC32C
 * s hodnotou zapsanou v logu při kopírování. Na kartu se nic nezapisuje.
 */
object BatchVerifier {

    class Report(
        val checked: Int,
        val ok: Int,
        /** Na kartě je soubor s jiným obsahem, než se zkopíroval (např. poškozená záloha). */
        val mismatch: List<String>,
        /** Soubor z dávky už na kartě není (informativní, karta mohla být po výběru snímků smazaná). */
        val missingOnCard: List<String>,
        /** Soubor na kartě ve stejném časovém rozsahu jako dávka, který nikde v logu nemá zkopírovaný záznam. */
        val missingInBackup: List<String>,
        /** Soubor, který log vede jako zkopírovaný, ale v `lria-inbox` na telefonu není. */
        val missingInInbox: List<String>,
        /** Soubor v `lria-inbox` má jiný obsah, než zapsal log. */
        val inboxMismatch: List<String>,
        /** Záznamy bez CRC, u kterých šla porovnat jen velikost. */
        val noChecksum: Int,
        val cancelled: Boolean = false,
    ) {
        val clean get() = !cancelled && mismatch.isEmpty() && missingInBackup.isEmpty() && inboxMismatch.isEmpty()
    }

    fun crcOf(input: InputStream, cancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}): Long {
        val crc = CRC32C()
        val buf = ByteArray(1 shl 20)
        input.use { i ->
            while (true) {
                if (cancelled()) break
                val n = i.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
                onBytes(n.toLong())
            }
        }
        return crc.value
    }

    /**
     * @param entries záznamy dávky z logu
     * @param cardFiles soubory aktuálně na kartě
     * @param copiedKeys klíče ([key]) všech souborů, které má log této karty jako zkopírované (v jakékoli dávce)
     * @param inboxBatchDir složka dávky v `lria-inbox` (`null` = nekontrolovat)
     */
    fun verify(
        entries: List<VerifyEntry>,
        cardFiles: List<SourceFile>,
        copiedKeys: Set<String>,
        inboxBatchDir: File?,
        cancelled: () -> Boolean = { false },
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Report {
        val onCard = cardFiles.associateBy { it.relativePath }
        val total = entries.sumOf { it.size }
        var done = 0L
        var ok = 0; var noCrc = 0; var checked = 0
        val mismatch = mutableListOf<String>()
        val missingOnCard = mutableListOf<String>()
        val missingInInbox = mutableListOf<String>()
        val inboxMismatch = mutableListOf<String>()

        for (e in entries) {
            if (cancelled()) break
            val file = onCard[e.sourcePath]
            if (file == null || file.size != e.size) {
                if (file == null) missingOnCard += e.sourcePath
                else mismatch += "${e.sourcePath} (size on card ${file.size}, backed up ${e.size})"
            } else {
                checked++
                if (e.crc == null) {
                    noCrc++; ok++
                } else {
                    val base = done
                    val crc = crcOf(file.source.openStream(), cancelled) { onProgress(base + it, total) }
                    if (cancelled()) break
                    if (crc == e.crc) ok++ else mismatch += "${e.sourcePath} (content differs from the backed-up copy)"
                }
            }
            if (inboxBatchDir != null && e.destName != null) {
                val f = File(inboxBatchDir, e.destName)
                when {
                    !f.isFile -> missingInInbox += "${inboxBatchDir.name}/${e.destName}"
                    f.length() != e.size -> inboxMismatch += "${inboxBatchDir.name}/${e.destName} (size ${f.length()}, expected ${e.size})"
                    e.crc != null && crcOf(f.inputStream(), cancelled) != e.crc && !cancelled() ->
                        inboxMismatch += "${inboxBatchDir.name}/${e.destName} (content differs from the log)"
                }
            }
            done += e.size
            onProgress(done, total)
        }

        // Soubory na kartě v časovém rozsahu dávky, které nemají zkopírovaný záznam nikde v logu.
        val missingInBackup = if (entries.isEmpty()) emptyList() else {
            val lo = entries.minOf { it.sourceModified }
            val hi = entries.maxOf { it.sourceModified }
            cardFiles.filter { it.lastModified in lo..hi && key(it.relativePath, it.size) !in copiedKeys }
                .map { it.relativePath }.sorted()
        }
        return Report(
            checked, ok, mismatch, missingOnCard.sorted(), missingInBackup, missingInInbox.sorted(), inboxMismatch,
            noCrc, cancelled(),
        )
    }

    fun key(sourcePath: String, size: Long) = "$sourcePath|$size"
}
