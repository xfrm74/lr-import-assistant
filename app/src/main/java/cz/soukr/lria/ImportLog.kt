package cz.soukr.lria

/** DELETED = ruční smazání dávky z lria-inbox (záznam jen pro přehled aktivity, na dedup nemá vliv). */
enum class ImportStatus { COPIED, ERROR, DELETED }

data class ImportEntry(
    val cardUuid: String,
    val sourcePath: String,
    /** Název nového souboru (bez složky). */
    val destName: String?,
    /** Složka dávky v lria-inbox. */
    val batch: String?,
    val size: Long,
    val sourceModified: Long,
    /** CRC32C celého souboru, počítaný při kopírování. */
    val crc: Long?,
    /** Otisk pro deduplikaci, viz [Fingerprint]. */
    val fingerprint: Long?,
    val status: ImportStatus,
    val message: String?,
    val importedAt: Long,
)

/** Jeden řádek logu pro zobrazení. */
data class LogRow(
    val time: Long,
    val cardUuid: String,
    val sourcePath: String,
    val batch: String?,
    val destName: String?,
    val status: String,
    val message: String?,
)

interface ImportLog {
    /** Otisky už dříve zkopírovaných souborů se stejným novým názvem a velikostí (nezávisle na kartě). */
    fun knownFingerprints(destName: String, size: Long): Set<Long>
    fun record(entry: ImportEntry)
    /** Smaže všechny záznamy dané karty; vrací jejich počet. Další import je pak bere jako nové. */
    fun deleteCard(cardUuid: String): Int
    fun countCard(cardUuid: String): Int
    /** Je už stejná chyba pro tenhle soubor v logu? (aby se neopakovala při každém importu) */
    fun isErrorLogged(cardUuid: String, sourcePath: String, size: Long, message: String?): Boolean
}

class MemoryImportLog : ImportLog {
    val entries = mutableListOf<ImportEntry>()
    override fun knownFingerprints(destName: String, size: Long): Set<Long> =
        entries.filter { it.status == ImportStatus.COPIED && it.destName == destName && it.size == size }
            .mapNotNull { it.fingerprint }.toSet()
    override fun record(entry: ImportEntry) { entries += entry }
    override fun deleteCard(cardUuid: String): Int {
        val n = entries.count { it.cardUuid == cardUuid }
        entries.removeAll { it.cardUuid == cardUuid }
        return n
    }
    override fun countCard(cardUuid: String) = entries.count { it.cardUuid == cardUuid }
    override fun isErrorLogged(cardUuid: String, sourcePath: String, size: Long, message: String?) =
        entries.any {
            it.status == ImportStatus.ERROR && it.cardUuid == cardUuid && it.sourcePath == sourcePath &&
                it.size == size && it.message == message
        }
}
