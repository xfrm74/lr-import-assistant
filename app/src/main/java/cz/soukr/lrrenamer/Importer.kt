package cz.soukr.lrrenamer

import java.io.File
import java.io.InputStream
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
) {
    val copyable: Boolean get() = !duplicate && error == null
}

/**
 * Kopíruje soubory z karty do `lr-inbox/<dávka>/` pod novým jménem. Nikdy nepřepisuje a na kartě
 * nic nemění. Kopíruje se do `*.part` a po ověření velikosti se přejmenuje.
 *
 * Duplicitu určuje název + velikost + otisk (ne existence souboru), takže soubory, které jste
 * z inboxu už smazali, se znovu kopírovat nebudou. Falešná shoda by znamenala ztracenou fotku,
 * proto se přeskakuje jen při shodě všech tří.
 */
class Importer(
    private val inbox: File,
    private val log: ImportLog,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Při [ignoreLog] se duplicity neberou v úvahu, takže se zkopíruje všechno znovu (nový úplný backup). */
    fun analyze(planned: PlannedFile, ignoreLog: Boolean = false): Candidate {
        val name = planned.destName
            ?: return Candidate(planned, null, false, planned.problem ?: "file cannot be named")
        return try {
            val fp = Fingerprint.compute(planned.source.source)
            val dup = !ignoreLog && fp in log.knownFingerprints(name, planned.source.size)
            Candidate(planned, fp, dup, null)
        } catch (e: Exception) {
            Candidate(planned, null, false, "fingerprint failed: ${e.javaClass.simpleName}: ${e.message}")
        }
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
        try {
            dir.mkdirs()
            part.delete()
            val crc = p.source.source.openStream().use { copyWithCrc(it, part, cancelled, onBytes) }
            if (part.length() != p.source.size) {
                part.delete()
                return fail(cardUuid, c, batch, "size mismatch after copy (${part.length()} != ${p.source.size})")
            }
            if (!part.renameTo(dest)) {
                part.delete()
                return fail(cardUuid, c, batch, "could not rename the temporary file")
            }
            record(cardUuid, p, name, batch, crc, c.fingerprint, ImportStatus.COPIED, null)
            return ImportOutcome.Copied
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            return fail(cardUuid, c, batch, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun copyWithCrc(input: InputStream, out: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit): Long {
        val crc = CRC32C()
        val buf = ByteArray(1 shl 20)
        out.outputStream().use { o ->
            while (true) {
                if (cancelled()) throw CancellationException("cancelled")
                val n = input.read(buf)
                if (n < 0) break
                o.write(buf, 0, n)
                crc.update(buf, 0, n)
                onBytes(n.toLong())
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
