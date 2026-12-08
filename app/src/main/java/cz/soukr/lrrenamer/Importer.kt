package cz.soukr.lrrenamer

import java.io.File

sealed interface ImportOutcome {
    data object Copied : ImportOutcome
    /** Už bylo importované dřív (podle logu). */
    data object AlreadyLogged : ImportOutcome
    /** Cíl existuje se stejnou velikostí. */
    data object AlreadyThere : ImportOutcome
    data class Failed(val reason: String) : ImportOutcome
}

/**
 * Zkopíruje soubor z karty do `lr-inbox` pod novým jménem. Nikdy nepřepisuje a na kartě nic nemění.
 * Kopíruje se do `*.part` a po ověření velikosti se přejmenuje, takže přerušený import nenechá napůl
 * zapsaný soubor pod správným jménem.
 */
class Importer(
    private val inbox: File,
    private val log: ImportLog,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun importFile(cardUuid: String, planned: PlannedFile): ImportOutcome {
        val src = planned.source
        val rel = planned.destRelative
            ?: return fail(cardUuid, planned, null, planned.problem ?: "soubor nelze pojmenovat")

        if (log.isDone(cardUuid, src.relativePath, src.size, src.lastModified)) return ImportOutcome.AlreadyLogged

        val dest = File(inbox, rel)
        if (dest.exists()) {
            if (dest.length() == src.size) {
                record(cardUuid, planned, rel, ImportStatus.SKIPPED_EXISTS, null)
                return ImportOutcome.AlreadyThere
            }
            return fail(cardUuid, planned, rel, "cíl už existuje s jinou velikostí, nepřepisuji")
        }

        val part = File(dest.parentFile, dest.name + ".part")
        try {
            dest.parentFile.mkdirs()
            part.delete()
            src.source.openStream().use { input -> part.outputStream().use { input.copyTo(it, 1 shl 20) } }
            if (part.length() != src.size) {
                part.delete()
                return fail(cardUuid, planned, rel, "velikost po kopii nesedí (${part.length()} ≠ ${src.size})")
            }
            if (!part.renameTo(dest)) {
                part.delete()
                return fail(cardUuid, planned, rel, "nepodařilo se přejmenovat dočasný soubor")
            }
        } catch (e: Exception) {
            part.delete()
            return fail(cardUuid, planned, rel, "${e.javaClass.simpleName}: ${e.message}")
        }
        record(cardUuid, planned, rel, ImportStatus.COPIED, null)
        return ImportOutcome.Copied
    }

    private fun fail(uuid: String, p: PlannedFile, rel: String?, reason: String): ImportOutcome {
        record(uuid, p, rel, ImportStatus.ERROR, reason)
        return ImportOutcome.Failed(reason)
    }

    private fun record(uuid: String, p: PlannedFile, rel: String?, status: ImportStatus, msg: String?) {
        log.record(
            ImportEntry(uuid, p.source.relativePath, rel, p.source.size, p.source.lastModified, status, msg, now())
        )
    }
}
