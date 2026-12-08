package cz.soukr.lrrenamer

enum class ImportStatus { COPIED, SKIPPED_EXISTS, ERROR }

data class ImportEntry(
    val cardUuid: String,
    val sourcePath: String,
    val destPath: String?,
    val size: Long,
    val sourceModified: Long,
    val status: ImportStatus,
    val message: String?,
    val importedAt: Long,
)

interface ImportLog {
    /** Už je tenhle soubor z téhle karty úspěšně importovaný (nebo už v cíli byl)? */
    fun isDone(cardUuid: String, sourcePath: String, size: Long, sourceModified: Long): Boolean
    fun record(entry: ImportEntry)
}

class MemoryImportLog : ImportLog {
    val entries = mutableListOf<ImportEntry>()
    override fun isDone(cardUuid: String, sourcePath: String, size: Long, sourceModified: Long) =
        entries.any {
            it.cardUuid == cardUuid && it.sourcePath == sourcePath && it.size == size &&
                it.sourceModified == sourceModified && it.status != ImportStatus.ERROR
        }
    override fun record(entry: ImportEntry) { entries += entry }
}
