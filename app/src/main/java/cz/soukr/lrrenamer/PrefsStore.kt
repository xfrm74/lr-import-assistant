package cz.soukr.lrrenamer

import android.content.Context

/** [KeyValueStore] nad SharedPreferences (slugy k modelům). */
class PrefsStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("slugs", Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    override fun keys(): Set<String> = prefs.all.keys
}
