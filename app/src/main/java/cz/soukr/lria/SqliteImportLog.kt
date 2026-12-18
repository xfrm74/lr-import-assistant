package cz.soukr.lria

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Log importů v SQLite: UUID karty, zdroj → cíl (dávka/název), velikost, kontrolní součty a stav. */
class SqliteImportLog(context: Context) : SQLiteOpenHelper(context, "import-log.db", null, 3), ImportLog {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE import_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                card_uuid TEXT NOT NULL,
                source_path TEXT NOT NULL,
                dest_name TEXT,
                batch TEXT,
                size INTEGER NOT NULL,
                source_modified INTEGER NOT NULL,
                crc INTEGER,
                fingerprint INTEGER,
                status TEXT NOT NULL,
                message TEXT,
                imported_at INTEGER NOT NULL,
                hidden INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE INDEX idx_dedup ON import_log(dest_name, size)")
    }

    // Verze 1 se nikde nepoužívala (log nebyl napojený na import), takže ji lze zahodit; verze 2 se jen rozšíří.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 2) {
            db.execSQL("ALTER TABLE import_log ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
            return
        }
        db.execSQL("DROP TABLE IF EXISTS import_log")
        onCreate(db)
    }

    companion object {
        @Volatile private var instance: SqliteImportLog? = null

        /** Jedna instance pro UI i službu, aby se souběžné zápisy a čtení řadily. */
        fun get(context: Context): SqliteImportLog =
            instance ?: synchronized(this) {
                instance ?: SqliteImportLog(context.applicationContext).also { instance = it }
            }
    }

    @Synchronized
    override fun knownFingerprints(destName: String, size: Long): Set<Long> =
        readableDatabase.rawQuery(
            "SELECT fingerprint FROM import_log WHERE dest_name=? AND size=? AND status='COPIED' " +
                "AND fingerprint IS NOT NULL",
            arrayOf(destName, size.toString()),
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    @Synchronized
    override fun record(entry: ImportEntry) {
        writableDatabase.insert("import_log", null, ContentValues().apply {
            put("card_uuid", entry.cardUuid)
            put("source_path", entry.sourcePath)
            put("dest_name", entry.destName)
            put("batch", entry.batch)
            put("size", entry.size)
            put("source_modified", entry.sourceModified)
            put("crc", entry.crc)
            put("fingerprint", entry.fingerprint)
            put("status", entry.status.name)
            put("message", entry.message)
            put("imported_at", entry.importedAt)
        })
    }

    @Synchronized
    override fun deleteCard(cardUuid: String): Int =
        writableDatabase.delete("import_log", "card_uuid=?", arrayOf(cardUuid))

    @Synchronized
    override fun countCard(cardUuid: String): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM import_log WHERE card_uuid=?", arrayOf(cardUuid))
            .use { it.moveToFirst(); it.getInt(0) }

    @Synchronized
    override fun isErrorLogged(cardUuid: String, sourcePath: String, size: Long, message: String?): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM import_log WHERE card_uuid=? AND source_path=? AND size=? AND status='ERROR' " +
                "AND IFNULL(message,'')=? LIMIT 1",
            arrayOf(cardUuid, sourcePath, size.toString(), message.orEmpty()),
        ).use { it.moveToFirst() }

    /** Posledních [limit] záznamů jako data (nejnovější první), pro přehledné zobrazení. */
    @Synchronized
    fun rows(limit: Int, errorsOnly: Boolean = false): List<LogRow> {
        val where = if (errorsOnly) "WHERE hidden=0 AND status='ERROR' " else "WHERE hidden=0 "
        return readableDatabase.rawQuery(
            "SELECT imported_at, card_uuid, source_path, batch, dest_name, status, message " +
                "FROM import_log ${where}ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(LogRow(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6)))
                }
            }
        }
    }

    /** Posledních [limit] záznamů jako čitelný text (nejnovější první). */
    @Synchronized
    fun recent(limit: Int, errorsOnly: Boolean = false): List<String> {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val where = if (errorsOnly) "WHERE hidden=0 AND status='ERROR' " else "WHERE hidden=0 "
        return readableDatabase.rawQuery(
            "SELECT imported_at, card_uuid, source_path, batch, dest_name, status, message " +
                "FROM import_log ${where}ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    // Názvy souborů z karty mohou obsahovat zalomení řádku; v textu k zkopírování by padělaly řádky logu.
                    fun one(s: String?) = s?.replace(Regex("[\\r\\n]+"), " ")
                    val dest = if (c.isNull(4)) "-" else "${one(c.getString(3)) ?: "?"}/${one(c.getString(4))}"
                    val msg = one(c.getString(6))?.let { " ($it)" } ?: ""
                    add("${fmt.format(Date(c.getLong(0)))} ${c.getString(5)} [${c.getString(1)}] ${one(c.getString(2))} → $dest$msg")
                }
            }
        }
    }

    /** Poslední aktivita v logu: čas, zdroj a souhrn dávky (nebo chyb, když se nic nezkopírovalo). */
    data class Activity(
        val time: Long, val cardUuid: String, val batch: String?,
        val copied: Int, val errors: Int, val bytes: Long,
        /** Smazání dávky z lria-inbox (místo importu); [note] je popis „5 files · 78 MB". */
        val deleted: Boolean = false, val note: String? = null,
    )

    @Synchronized
    fun lastActivity(): Activity? {
        val db = readableDatabase
        val (uuid, batch, time) = db.rawQuery(
            "SELECT card_uuid, batch, imported_at, status, message, size FROM import_log WHERE hidden=0 ORDER BY id DESC LIMIT 1", null,
        ).use { c ->
            if (!c.moveToFirst()) return null
            if (c.getString(3) == ImportStatus.DELETED.name) {
                return Activity(c.getLong(2), c.getString(0), c.getString(1), 0, 0, c.getLong(5), deleted = true, note = c.getString(4))
            }
            Triple(c.getString(0), c.getString(1), c.getLong(2))
        }
        // Dávka sdružuje záznamy jednoho importu; bez dávky (nic se nezkopírovalo) se berou chyby z posledních 10 minut.
        val (where, args) = if (batch != null) "card_uuid=? AND batch=?" to arrayOf(uuid, batch)
        else "card_uuid=? AND imported_at>=?" to arrayOf(uuid, (time - 10 * 60_000L).toString())
        return db.rawQuery(
            "SELECT IFNULL(SUM(status='COPIED'),0), IFNULL(SUM(status='ERROR'),0), " +
                "IFNULL(SUM(CASE WHEN status='COPIED' THEN size ELSE 0 END),0) FROM import_log WHERE $where",
            args,
        ).use { c -> c.moveToFirst(); Activity(time, uuid, batch, c.getInt(0), c.getInt(1), c.getLong(2)) }
    }

    /** Dávky z logu (nejnovější první) pro kontrolu zálohy; jen úspěšně zkopírované soubory z karet. */
    @Synchronized
    fun verifyBatches(cardUuid: String): List<VerifyBatch> =
        readableDatabase.rawQuery(
            "SELECT batch, COUNT(*), IFNULL(SUM(size),0) FROM import_log " +
                "WHERE card_uuid=? AND status='COPIED' AND batch IS NOT NULL GROUP BY batch ORDER BY batch DESC",
            arrayOf(cardUuid),
        ).use { c -> buildList { while (c.moveToNext()) add(VerifyBatch(c.getString(0), cardUuid, c.getInt(1), c.getLong(2))) } }

    @Synchronized
    fun verifyEntries(cardUuid: String, batch: String): List<VerifyEntry> =
        readableDatabase.rawQuery(
            "SELECT source_path, dest_name, size, source_modified, crc FROM import_log " +
                "WHERE card_uuid=? AND batch=? AND status='COPIED' ORDER BY id",
            arrayOf(cardUuid, batch),
        ).use { c ->
            buildList { while (c.moveToNext()) add(VerifyEntry(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4))) }
        }

    /** Klíče ([BatchVerifier.key]) všech souborů karty, které log vede jako zkopírované. */
    @Synchronized
    fun copiedKeys(cardUuid: String): Set<String> =
        readableDatabase.rawQuery(
            "SELECT source_path, size FROM import_log WHERE card_uuid=? AND status='COPIED'", arrayOf(cardUuid),
        ).use { c -> buildSet { while (c.moveToNext()) add(BatchVerifier.key(c.getString(0), c.getLong(1))) } }

    /** Smaže záznamy o chybách (na deduplikaci ani kontrolu zálohy nemají vliv). */
    @Synchronized
    fun clearErrors(): Int = writableDatabase.delete("import_log", "status='ERROR'", null)

    /**
     * Vyprázdní Activity log: chyby se smažou, ostatní záznamy se jen skryjí, protože podle nich se pozná
     * už zkopírovaný soubor (deduplikace) a kontroluje záloha.
     */
    @Synchronized
    fun clearActivity(): Int {
        val db = writableDatabase
        val n = db.delete("import_log", "status='ERROR'", null)
        return n + db.update("import_log", ContentValues().apply { put("hidden", 1) }, "hidden=0", null)
    }

    @Synchronized
    fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM import_log", null).use { it.moveToFirst(); it.getInt(0) }
}
