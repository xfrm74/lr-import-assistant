package cz.soukr.lrrenamer

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Log importů v SQLite: UUID karty, zdroj → cíl, velikost, čas a stav. */
class SqliteImportLog(context: Context) : SQLiteOpenHelper(context, "import-log.db", null, 1), ImportLog {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE import_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                card_uuid TEXT NOT NULL,
                source_path TEXT NOT NULL,
                dest_path TEXT,
                size INTEGER NOT NULL,
                source_modified INTEGER NOT NULL,
                status TEXT NOT NULL,
                message TEXT,
                imported_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_lookup ON import_log(card_uuid, source_path)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    override fun isDone(cardUuid: String, sourcePath: String, size: Long, sourceModified: Long): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM import_log WHERE card_uuid=? AND source_path=? AND size=? AND source_modified=? " +
                "AND status != 'ERROR' LIMIT 1",
            arrayOf(cardUuid, sourcePath, size.toString(), sourceModified.toString()),
        ).use { it.moveToFirst() }

    @Synchronized
    override fun record(entry: ImportEntry) {
        writableDatabase.insert("import_log", null, ContentValues().apply {
            put("card_uuid", entry.cardUuid)
            put("source_path", entry.sourcePath)
            put("dest_path", entry.destPath)
            put("size", entry.size)
            put("source_modified", entry.sourceModified)
            put("status", entry.status.name)
            put("message", entry.message)
            put("imported_at", entry.importedAt)
        })
    }

    @Synchronized
    fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM import_log", null).use { it.moveToFirst(); it.getInt(0) }
}
