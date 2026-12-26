package cz.soukr.lria

import android.content.Context

/** Poslední výsledek Verify u každé dávky, ať po zavření okna nezmizí. */
class VerifyHistory(context: Context) {
    class Entry(val time: Long, val method: String, val tone: Tone, val headline: String)

    private val prefs = context.applicationContext.getSharedPreferences("verify_history", Context.MODE_PRIVATE)

    private fun key(b: VerifyBatch) = "${b.cardUuid}/${b.batch}"

    fun put(b: VerifyBatch, method: String, summary: VerifySummary) {
        prefs.edit().putString(key(b), "${System.currentTimeMillis()}\t$method\t${summary.tone.name}\t${summary.headline}").apply()
    }

    fun get(b: VerifyBatch): Entry? {
        val p = prefs.getString(key(b), null)?.split('\t', limit = 4)?.takeIf { it.size == 4 } ?: return null
        val tone = Tone.entries.firstOrNull { it.name == p[2] } ?: return null
        return Entry(p[0].toLongOrNull() ?: return null, p[1], tone, p[3])
    }
}
