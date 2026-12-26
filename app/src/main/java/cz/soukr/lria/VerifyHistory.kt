package cz.soukr.lria

import android.content.Context
import java.io.File

/** Poslední výsledek Verify u každé dávky (soubor v úložišti appky), ať po zavření okna nezmizí. */
class VerifyHistory(context: Context) {
    class Row(val time: Long, val method: String, val tone: Tone, val headline: String, val saved: SavedCheck?)

    private val dir = File(context.applicationContext.filesDir, "verify")
    /** Výsledky z dřívější verze: jen jednou větou, bez celé zprávy. */
    private val old = context.applicationContext.getSharedPreferences("verify_history", Context.MODE_PRIVATE)

    private companion object { const val CLEARED = "cleared_batches" }

    private fun key(b: VerifyBatch) = "${b.cardUuid}/${b.batch}"
    private fun file(b: VerifyBatch) = File(dir, key(b).replace(Regex("[^A-Za-z0-9._-]"), "_"))

    /**
     * Dávky, které uživatel uklidil ze seznamu Verify. Záznamy importu v databázi zůstávají (kvůli duplicitám);
     * skrytá je jen dávka, která v telefonu opravdu není.
     */
    fun cleared(): Set<String> = old.getStringSet(CLEARED, emptySet()).orEmpty()

    fun clear(batches: List<VerifyBatch>) {
        // Uložené výsledky kontrol se smažou nadobro.
        val edit = old.edit()
        batches.forEach { file(it).delete(); edit.remove(key(it)) }
        edit.putStringSet(CLEARED, cleared() + batches.map(::key)).apply()
    }

    fun isCleared(b: VerifyBatch, cleared: Set<String>) = key(b) in cleared

    fun put(b: VerifyBatch, check: SavedCheck) {
        runCatching { VerifyStore.write(file(b), check) }
    }

    fun get(b: VerifyBatch): Row? {
        VerifyStore.read(file(b))?.let { return Row(it.time, it.method, it.summary.tone, it.summary.headline, it) }
        val p = old.getString(key(b), null)?.split('\t', limit = 4)?.takeIf { it.size == 4 } ?: return null
        val tone = Tone.entries.firstOrNull { it.name == p[2] } ?: return null
        return Row(p[0].toLongOrNull() ?: return null, p[1], tone, p[3], null)
    }
}
