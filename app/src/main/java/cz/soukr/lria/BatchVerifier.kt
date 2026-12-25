package cz.soukr.lria

import java.io.File
import java.io.InputStream
import java.util.zip.CRC32C

/** Záznam z logu o jednom souboru zkopírovaném v dávce. */
/** Nový název → původní název souboru na kartě (nebo v telefonu), podle logu. */
fun originalNames(entries: List<VerifyEntry>): Map<String, String> =
    entries.mapNotNull { e -> e.destName?.let { it to e.sourcePath.substringAfterLast('/') } }.toMap()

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
    /** Co se právě děje: [number]. soubor z [count], co se s ním dělá a kolik problémů už se našlo. */
    data class Step(val number: Int, val count: Int, val name: String, val action: String, val problems: Int)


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
        /** Čtení z karty, která dala jiný obsah, ale opakované čtení už se shodovalo se zálohou. */
        val badReads: List<String> = emptyList(),
        /** Kontrolovaly se jen soubory v telefonu (bez karty). */
        val phoneOnly: Boolean = false,
        /** Soubory, na které nedošlo, protože karta přestala odpovídat. */
        val notChecked: Int = 0,
    ) {
        private val problems get() = mismatch.isNotEmpty() || missingInBackup.isNotEmpty() || inboxMismatch.isNotEmpty() ||
            readErrors.isNotEmpty() || (phoneOnly && missingInInbox.isNotEmpty())

        val verdict get() = when {
            cancelled -> Verdict.STOPPED
            problems -> Verdict.PROBLEMS
            // Bez jediného porovnaného souboru (vyčištěná karta) se nesmí tvrdit „OK".
            checked == 0 || notChecked > 0 || missingOnCard.isNotEmpty() || missingInInbox.isNotEmpty() -> Verdict.INCOMPLETE
            else -> Verdict.OK
        }
        val clean get() = verdict == Verdict.OK
    }

    enum class Verdict { OK, INCOMPLETE, PROBLEMS, STOPPED }

    /** Po tolika nečitelných souborech za sebou se další nezkoušejí: čtečka vypadla a každý pokus by jen čekal. */
    private const val MAX_CARD_FAILURES = 3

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
        /** Volá se, když soubor nejde přečíst; počká na návrat karty a vrátí `true` (zkusit znovu), nebo `false`. */
        recover: () -> Boolean = { false },
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onStep: (Step) -> Unit = {},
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
        val badReads = mutableListOf<String>()
        var cardFailures = 0
        var visited = 0

        for (e in entries) {
            if (cancelled() || cardFailures >= MAX_CARD_FAILURES) break
            visited++
            fun step(action: String) = onStep(
                Step(visited, entries.size, e.sourcePath.substringAfterLast('/'), action,
                    readErrors.size + mismatch.size + missingInInbox.size + inboxMismatch.size),
            )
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
                    var recoveries = 0
                    var attempt = 0
                    while (attempt++ < 3) {
                        try {
                            var read = 0L
                            step("Reading from the card")
                            crc = crcOf(file.source.openStream(), cancelled) { n -> read += n; onProgress(base + read, total) }
                            err = null; break
                        } catch (ex: Exception) {
                            // Zmizelá karta se hlásí i jako IllegalArgumentException nebo SecurityException.
                            err = ex
                            if (attempt < 3) { retries++; Thread.sleep(1_000) }
                            else if (!cancelled() && recoveries++ < 2) {
                                step("Waiting for the card to come back")
                                if (recover()) { retries++; attempt = 0 }
                            }
                        }
                    }
                    if (cancelled()) break
                    val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1)
                    if (crc == null) {
                        cardFailures++
                        readErrors += "${e.sourcePath}: ${CardProbe.causeChain(err!!)}"
                    } else {
                        cardFailures = 0
                        cardBytes += e.size; cardMillis += ms
                        val speed = e.size / 1048576.0 / (ms / 1000.0)
                        if (e.size >= 1048576 && speed < slowest) { slowest = speed; slowestFile = e.sourcePath }
                        // Jiný obsah může být jen vadné čtení: než se řekne, že je záloha jiná, čte se znovu.
                        var again = 0
                        var rereadError: Exception? = null
                        var matches = crc == e.crc
                        while (!matches && again < 2 && !cancelled()) {
                            again++
                            step("Data differs, reading from the card again")
                            matches = try {
                                crcOf(file.source.openStream(), cancelled) == e.crc
                            } catch (ex: Exception) {
                                rereadError = ex
                                false
                            }
                        }
                        if (cancelled()) break
                        if (matches) {
                            ok++
                            if (again > 0) badReads += "${e.sourcePath} (matched on read ${again + 1})"
                        } else if (rereadError != null) {
                            // Rozdíl se nepodařilo potvrdit druhým čtením, takže to není důkaz vadné zálohy.
                            readErrors += "${e.sourcePath}: ${CardProbe.causeChain(rereadError)}"
                        } else {
                            mismatch += "${e.sourcePath} (content differs from the backed-up copy, read ${again + 1} times)"
                        }
                        val m = modelOf(e.destName); val x = e.sourcePath.substringAfterLast('.', "?").lowercase()
                        byModel[m] = (byModel[m]?.first ?: 0) + 1 to (byModel[m]?.second ?: 0) + e.size
                        byExt[x] = (byExt[x]?.first ?: 0) + 1 to (byExt[x]?.second ?: 0) + e.size
                    }
                }
            }
            if (inboxBatchDir != null && e.destName != null) {
                val f = File(inboxBatchDir, e.destName)
                step("Checking the copy on the phone")
                when {
                    !f.isFile -> missingInInbox += "${inboxBatchDir.name}/${e.destName}"
                    f.length() != e.size -> inboxMismatch += "${inboxBatchDir.name}/${e.destName} (size ${f.length()}, expected ${e.size})"
                    e.crc != null && phoneCrc(f, cancelled) != e.crc && !cancelled() ->
                        inboxMismatch += "${inboxBatchDir.name}/${e.destName} (content differs from the log or cannot be read)"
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
            badReads = badReads,
            notChecked = if (cancelled()) 0 else entries.size - visited,
            stats = Stats(
                cardBytes, cardMillis, System.currentTimeMillis() - startedAt, retries, byModel, byExt,
                if (slowestFile != null) slowest else 0.0, slowestFile,
            ),
        )
    }

    private fun phoneCrc(f: File, cancelled: () -> Boolean): Long? =
        try { crcOf(f.inputStream(), cancelled) } catch (_: java.io.IOException) { null }

    /**
     * Kontrola bez karty: soubory dávky v `lria-inbox` proti velikosti a CRC32C z logu. Ukáže, že se od importu
     * nezměnily, ale ne to, jestli na kartě něco nezůstalo nezkopírované.
     */
    fun verifyPhone(
        entries: List<VerifyEntry>,
        inboxBatchDir: File,
        cancelled: () -> Boolean = { false },
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onStep: (Step) -> Unit = {},
    ): Report {
        val total = entries.sumOf { it.size }
        var done = 0L
        var ok = 0; var noCrc = 0; var checked = 0
        val missing = mutableListOf<String>()
        val differs = mutableListOf<String>()
        for (e in entries) {
            if (cancelled()) break
            val name = e.destName ?: continue
            val f = File(inboxBatchDir, name)
            val shown = "${inboxBatchDir.name}/$name"
            checked++
            onStep(Step(checked, entries.size, name, "Checking the copy on the phone", missing.size + differs.size))
            val base = done
            if (!f.isFile) {
                missing += shown
            } else if (f.length() != e.size) {
                differs += "$shown (size ${f.length()}, expected ${e.size})"
            } else if (e.crc == null) {
                noCrc++; ok++
            } else {
                val crc = try {
                    crcOf(f.inputStream(), cancelled) { n -> done += n; onProgress(done, total) }
                } catch (_: java.io.IOException) {
                    null
                }
                if (cancelled()) { checked--; break }
                if (crc == e.crc) ok++ else differs += "$shown (content differs from the log)"
            }
            done = base + e.size
            onProgress(done, total)
        }
        return Report(
            checked, ok, emptyList(), emptyList(), emptyList(), missing.sorted(), differs, noCrc, cancelled(), phoneOnly = true,
        )
    }

    fun key(sourcePath: String, size: Long) = "$sourcePath|$size"
}
