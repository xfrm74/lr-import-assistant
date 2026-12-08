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

    private const val LOCKS = "card_locks"

    /** UUID karet, které uživatel označil jako zamčené (čtečka zámek často nehlásí). */
    fun loadLocks(context: Context): Set<String> =
        context.getSharedPreferences(LOCKS, Context.MODE_PRIVATE).all.filterValues { it == true }.keys

    fun setLocked(context: Context, uuid: String, locked: Boolean) {
        val e = context.getSharedPreferences(LOCKS, Context.MODE_PRIVATE).edit()
        if (locked) e.putBoolean(uuid, true) else e.remove(uuid)
        e.apply()
    }

    /** Prázdný název přezdívku odstraní. */
    fun set(context: Context, uuid: String, name: String) {
        val clean = name.trim().take(40)
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (clean.isEmpty()) e.remove(uuid) else e.putString(uuid, clean)
        e.apply()
    }
}
