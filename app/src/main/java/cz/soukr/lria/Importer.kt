package cz.soukr.lria

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32C

sealed interface ImportOutcome {
    data object Copied : ImportOutcome
    /** Stejný název, velikost i otisk už jsou v logu → nekopíruje se. */
    data object Duplicate : ImportOutcome
    data class Failed(val reason: String) : ImportOutcome
}

/** Výsledek kontroly před kopírováním. */
data class Candidate(
    val planned: PlannedFile,
    val fingerprint: Long?,
    val duplicate: Boolean,
    /** Důvod, proč nejde importovat (nelze pojmenovat, nelze přečíst). */
    val error: String?,
    /** Soubor se nepodařilo přečíst z karty ani po opakování (typicky výpadek čtečky), ne chyba pojmenování. */
    val ioFailure: Boolean = false,
) {
    val copyable: Boolean get() = !duplicate && error == null
}

/**
 * Kopíruje soubory z karty do `lria-inbox/<dávka>/` pod novým jménem. Nikdy nepřepisuje a na kartě
 * nic nemění. Kopíruje se do `*.part` a po ověření velikosti se přejmenuje.
 *
 * Duplicitu určuje název + velikost + otisk (ne existence souboru), takže soubory, které jste
 * z inboxu už smazali, se znovu kopírovat nebudou. Falešná shoda by znamenala ztracenou fotku,
 * proto se přeskakuje jen při shodě všech tří.
 */
private const val HEAD_CHECK = 4096

class Importer(
    private val inbox: File,
    private val log: ImportLog,
    /** Pauza mezi opakovanými pokusy o přečtení souboru z karty. */
    private val retryDelayMs: Long = 150,
    /** Pauzy mezi rychlými opakováními kopírování jednoho souboru po chybě čtení z karty. */
    private val copyRetryDelaysMs: List<Long> = listOf(2_000L, 5_000L),
    /** Kolikrát se po rychlých pokusech ještě čeká na návrat karty (viz `recover` v [copy]). */
    private val waitRounds: Int = 2,
    /** Hlášení o čtení z karty, které se neshodovalo (viz [CardVerify]). */
    private val onMismatch: (String) -> Unit = {},
    /** Po zkopírovaném souboru: velikost, doba kopírování a doba druhého čtení (`null` = neověřovalo se). */
    private val onTiming: (bytes: Long, copyMillis: Long, checkMillis: Long?) -> Unit = { _, _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    /** Zahodí mezipaměť souboru, aby se hotová kopie četla pokud možno z úložiště (viz [PageCache]). */
    private val dropCache: (java.io.FileDescriptor) -> Unit = {},
) {
    /** Při [ignoreLog] se duplicity neberou v úvahu, takže se zkopíruje všechno znovu (nový úplný backup). */
    fun analyze(planned: PlannedFile, ignoreLog: Boolean = false): Candidate {
        val name = planned.destName
            ?: return Candidate(planned, null, false, planned.problem ?: "file cannot be named")
        return try {
            val fp = retrying { Fingerprint.compute(planned.source.source) }
            val dup = !ignoreLog && fp in log.knownFingerprints(name, planned.source.size)
            Candidate(planned, fp, dup, null)
        } catch (e: Exception) {
            Candidate(planned, null, false, "reading from the card failed: ${describe(e)}", ioFailure = true)
        }
    }

    /** Systémové hlášky o zmizelé kartě jsou kryptické; převede je na srozumitelné. */
    private fun describe(e: Exception): String {
        val msg = e.message.orEmpty()
        return if ("No root for" in msg) "the card is no longer available (removed, or the reader lost contact)"
        else CardProbe.causeChain(e)
    }

    /** USB čtečka občas na chvíli vypadne; čtení se zopakuje, než se soubor prohlásí za nečitelný. */
    private fun <T> retrying(attempts: Int = 3, block: () -> T): T {
        var last: Exception? = null
        repeat(attempts) { i ->
            try {
                return block()
            } catch (e: Exception) {
                last = e
                if (i < attempts - 1 && retryDelayMs > 0) Thread.sleep(retryDelayMs)
            }
        }
        throw last!!
    }

    /** Kontrola duplicit ve více vláknech (čte se jen hlava a konec každého souboru). */
    fun analyzeAll(
        planned: List<PlannedFile>,
        threads: Int = 6,
        ignoreLog: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Candidate> {
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val done = AtomicInteger()
            return planned.map { p ->
                pool.submit(Callable { analyze(p, ignoreLog).also { onProgress(done.incrementAndGet(), planned.size) } })
            }.map { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    /** Zapíše do logu soubor, který nešel ani začít kopírovat. */
    fun recordFailure(cardUuid: String, c: Candidate) {
        val p = c.planned
        if (log.isErrorLogged(cardUuid, p.source.relativePath, p.source.size, c.error)) return
        record(cardUuid, c.planned, c.planned.destName, null, null, c.fingerprint, ImportStatus.ERROR, c.error)
    }

    fun copy(
        cardUuid: String,
        batch: String,
        c: Candidate,
        cancelled: () -> Boolean = { false },
        /**
         * Volá se po vyčerpání rychlých opakování při chybě čtení z karty; má počkat, až bude karta zase čitelná,
         * a vrátit `true` (zkusit znovu), nebo `false` (vzdát to). Parametr je pořadí čekání od 0.
         */
        recover: (round: Int) -> Boolean = { false },
        onBytes: (Long) -> Unit = {},
    ): ImportOutcome {
        if (c.duplicate) return ImportOutcome.Duplicate
        val p = c.planned
        val name = p.destName
        if (name == null || c.error != null) {
            val reason = c.error ?: "file cannot be named"
            recordFailure(cardUuid, c)
            return ImportOutcome.Failed(reason)
        }
        val dir = File(inbox, batch)
        val dest = File(dir, name)
        if (dest.exists()) {
            return fail(cardUuid, c, batch, "target already exists (name collision in this batch), not overwriting")
        }
        val part = File(dir, "$name.part")
        var failures = 0
        while (true) {
            var written = 0L
            try {
                dir.mkdirs()
                part.delete()
                val copyFrom = System.nanoTime()
                var crc = p.source.source.openStream().use {
                    copyWithCrc(it, part, cancelled) { n -> written += n; onBytes(n) }
                }
                if (part.length() != p.source.size) {
                    part.delete()
                    return fail(cardUuid, c, batch, "size mismatch after copy (${part.length()} != ${p.source.size})")
                }
                val copyMillis = (System.nanoTime() - copyFrom) / 1_000_000
                var checkMillis: Long? = null
                if (p.source.source is RereadSource) {
                    val checkFrom = System.nanoTime()
                    var suspect = false
                    crc = CardVerify.verify(p.source.source, part, cancelled) { suspect = true; onMismatch("${p.source.relativePath}: $it") }
                    // Rychlost se uvádí na jedno kontrolní čtení.
                    checkMillis = (System.nanoTime() - checkFrom) / 1_000_000 / (if (suspect) CardVerify.SUSPECT_PASSES else 1)
                }
                // Čtečka karty občas vrátí na začátku souboru samé nuly (soubor pak nemá platnou hlavičku a nejde otevřít).
                // Žádný foto/video formát tak nezačíná; bere se to jako chyba čtení, takže se zkusí znovu.
                if (hasZeroedHead(part)) {
                    throw IOException("file starts with zero bytes (read error from the card?)")
                }
                // Co je na disku, musí odpovídat tomu, co se přečetlo z karty (jinak by log tvrdil „zkopírováno" u vadné kopie).
                if (crcOfFile(part) != crc) {
                    part.delete()
                    return fail(cardUuid, c, batch, "verification failed: the copy on the phone differs from the data read from the card")
                }
                // Do logu jde otisk ověřené kopie; ten z kontroly duplicit pochází z jediného čtení karty.
                val fingerprint = Fingerprint.compute(LocalFileSource(part))
                if (c.fingerprint != null && fingerprint != c.fingerprint) {
                    onMismatch("${p.source.relativePath}: the first read for the duplicate check differed from the verified copy")
                }
                // Přesun bez přepsání: když cíl mezitím vznikl, selže místo tichého přepsání.
                try {
                    Files.move(part.toPath(), dest.toPath())
                } catch (e: FileAlreadyExistsException) {
                    part.delete()
                    return fail(cardUuid, c, batch, "target appeared during the copy, not overwriting")
                }
                record(cardUuid, p, name, batch, crc, fingerprint, ImportStatus.COPIED, null)
                onTiming(p.source.size, copyMillis, checkMillis)
                return ImportOutcome.Copied
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: Exception) {
                part.delete()
                // Zmizelý svazek karty hlásí Android různě: IOException (EIO), ale i IllegalArgumentException
                // („No root for …") nebo SecurityException. Všechno se bere jako výpadek karty a čeká se na návrat.
                if (!isCardError(e)) return fail(cardUuid, c, batch, "${e.javaClass.simpleName}: ${e.message}")
                onBytes(-written)       // nedokončený pokus se nezapočítává do průběhu
                val retriable = !isNoSpace(e)
                if (retriable && failures < copyRetryDelaysMs.size) {
                    val d = copyRetryDelaysMs[failures]
                    if (d > 0) Thread.sleep(d)
                } else if (retriable && failures < copyRetryDelaysMs.size + waitRounds &&
                    recover(failures - copyRetryDelaysMs.size)
                ) {
                    // karta se vrátila, zkusí se znovu
                } else {
                    val attempts = failures + 1
                    return fail(cardUuid, c, batch, describe(e) + if (attempts > 1) " (after $attempts attempts)" else "")
                }
                failures++
            }
        }
    }

    private fun isCardError(e: Exception): Boolean =
        e is IOException || e is IllegalArgumentException || e is SecurityException

    private fun isNoSpace(e: Exception): Boolean {
        val m = e.message.orEmpty()
        return "ENOSPC" in m || "No space left" in m
    }

    private fun copyWithCrc(input: InputStream, out: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit): Long {
        val crc = CRC32C()
        val buf = ByteArray(1 shl 20)
        FileOutputStream(out).use { o ->
            while (true) {
                if (cancelled()) throw CancellationException("cancelled")
                val n = input.read(buf)
                if (n < 0) break
                o.write(buf, 0, n)
                crc.update(buf, 0, n)
                onBytes(n.toLong())
            }
            // Data musí být na disku dřív, než se soubor přejmenuje a zapíše do logu jako hotový
            // (jinak by po výpadku napájení mohl existovat prázdný soubor, který log vede jako zkopírovaný).
            o.flush()
            o.fd.sync()
        }
        return crc.value
    }

    private fun hasZeroedHead(file: File): Boolean {
        val n = minOf(file.length(), HEAD_CHECK.toLong()).toInt()
        if (n < 16) return false
        val head = ByteArray(n)
        file.inputStream().use { it.readNBytes(head, 0, n) }
        return head.all { it == 0.toByte() }
    }

    private fun crcOfFile(file: File): Long {
        val crc = CRC32C()
        val buf = ByteArray(1 shl 20)
        file.inputStream().use { i ->
            runCatching { dropCache(i.fd) }
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    private fun fail(uuid: String, c: Candidate, batch: String?, reason: String): ImportOutcome {
        record(uuid, c.planned, c.planned.destName, batch, null, c.fingerprint, ImportStatus.ERROR, reason)
        return ImportOutcome.Failed(reason)
    }

    private fun record(
        uuid: String, p: PlannedFile, name: String?, batch: String?, crc: Long?, fp: Long?,
        status: ImportStatus, msg: String?,
    ) {
        log.record(
            ImportEntry(
                uuid, p.source.relativePath, name, batch, p.source.size, p.source.lastModified,
                crc, fp, status, msg, now(),
            )
        )
    }
}
