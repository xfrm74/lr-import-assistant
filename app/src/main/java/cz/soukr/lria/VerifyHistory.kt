package cz.soukr.lria

import android.content.Context
import java.io.File

/** Poslední výsledek Verify u každé dávky (soubor v úložišti appky), ať po zavření okna nezmizí. */
class VerifyHistory(context: Context) {
    class Row(val time: Long, val method: String, val tone: Tone, val headline: String, val saved: SavedCheck?)

    private val dir = File(context.applicationContext.filesDir, "verify")
    /** Výsledky z dřívější verze: jen jednou větou, bez celé zprávy. */
    private val old = context.applicationContext.getSharedPreferences("verify_history", Context.MODE_PRIVATE)

    private fun key(b: VerifyBatch) = "${b.cardUuid}/${b.batch}"
    private fun file(b: VerifyBatch) = File(dir, key(b).replace(Regex("[^A-Za-z0-9._-]"), "_"))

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
