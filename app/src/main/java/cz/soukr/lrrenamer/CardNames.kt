package cz.soukr.lrrenamer

import android.content.Context

/**
 * Přezdívky karet podle UUID. Název svazku na kartě se nemění (appka na kartu nikdy nezapisuje a Android
 * k tomu běžným aplikacím nedává API), přezdívka se ukládá jen v appce.
 */
object CardNames {
    private const val PREFS = "card_names"

    fun loadAll(context: Context): Map<String, String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    /** Prázdný název přezdívku odstraní. */
    fun set(context: Context, uuid: String, name: String) {
        val clean = name.trim().take(40)
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (clean.isEmpty()) e.remove(uuid) else e.putString(uuid, clean)
        e.apply()
    }
}
