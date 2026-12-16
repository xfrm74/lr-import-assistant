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
        /** Soubory, které se z karty nepodařilo přečíst ani po opakování (výpadek čtečky). */
        val readErrors: List<String> = emptyList(),
        val stats: Stats = Stats(),
    ) {
        val clean get() = !cancelled && mismatch.isEmpty() && missingInBackup.isEmpty() && inboxMismatch.isEmpty() && readErrors.isEmpty()
    }

    /** Statistika běhu: kolik se přečetlo z karty, jak dlouho a jak rychle, rozpad podle modelu a přípony. */
    class Stats(
        val cardBytes: Long = 0,
        val cardMillis: Long = 0,
        val totalMillis: Long = 0,
        val retries: Int = 0,
        val byModel: Map<String, Pair<Int, Long>> = emptyMap(),
        val byExtension: Map<String, Pair<Int, Long>> = emptyMap(),
        val slowestMBps: Double = 0.0,
        val slowestFile: String? = null,
    ) {
        val avgMBps get() = if (cardMillis > 0) cardBytes / 1048576.0 / (cardMillis / 1000.0) else 0.0
    }

    /** Slug modelu z názvu `YYYYMMDD_HHMMSS_NNNN_slug.ext`; jinak `?`. */
    fun modelOf(destName: String?): String =
        destName?.substringBeforeLast('.')?.split('_')?.takeIf { it.size >= 4 }?.drop(3)?.joinToString("_") ?: "?"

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
        val startedAt = System.currentTimeMillis()
        var cardBytes = 0L; var cardMillis = 0L; var retries = 0
        var slowest = Double.MAX_VALUE; var slowestFile: String? = null
        val byModel = sortedMapOf<String, Pair<Int, Long>>()
        val byExt = sortedMapOf<String, Pair<Int, Long>>()
        val readErrors = mutableListOf<String>()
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
                    val t0 = System.currentTimeMillis()
                    var crc: Long? = null
                    var err: Exception? = null
                    for (attempt in 1..3) {
                        try {
                            crc = crcOf(file.source.openStream(), cancelled) { onProgress(base + it, total) }
                            err = null; break
                        } catch (ex: java.io.IOException) {
                            err = ex
                            if (attempt < 3) { retries++; Thread.sleep(1_000) }
                        }
                    }
                    if (cancelled()) break
                    val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1)
                    if (crc == null) {
                        readErrors += "${e.sourcePath}: ${CardProbe.causeChain(err!!)}"
                    } else {
                        cardBytes += e.size; cardMillis += ms
                        val speed = e.size / 1048576.0 / (ms / 1000.0)
                        if (e.size >= 1048576 && speed < slowest) { slowest = speed; slowestFile = e.sourcePath }
                        if (crc == e.crc) ok++ else mismatch += "${e.sourcePath} (content differs from the backed-up copy)"
                        val m = modelOf(e.destName); val x = e.sourcePath.substringAfterLast('.', "?").lowercase()
                        byModel[m] = (byModel[m]?.first ?: 0) + 1 to (byModel[m]?.second ?: 0) + e.size
                        byExt[x] = (byExt[x]?.first ?: 0) + 1 to (byExt[x]?.second ?: 0) + e.size
                    }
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
            noCrc, cancelled(), readErrors,
            Stats(
                cardBytes, cardMillis, System.currentTimeMillis() - startedAt, retries, byModel, byExt,
                if (slowestFile != null) slowest else 0.0, slowestFile,
            ),
        )
    }

    fun key(sourcePath: String, size: Long) = "$sourcePath|$size"
}
