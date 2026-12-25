package cz.soukr.lria

import android.content.Context
import android.media.MediaScannerConnection
import androidx.core.content.edit
import java.io.File

/**
 * Skrytí `lria-inbox` před Samsung Galerií souborem `.nomedia`. Skryje ji i před ostatními appkami, které berou fotky
 * ze seznamu médií telefonu, proto se dá v menu zase zobrazit. Soubory zůstávají, kde jsou.
 */
object InboxVisibility {
    private const val KEY = "hide_inbox"
    const val MARKER = ".nomedia"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun hidden(ctx: Context) = prefs(ctx).getBoolean(KEY, true)

    fun setHidden(ctx: Context, on: Boolean) {
        prefs(ctx).edit { putBoolean(KEY, on) }
        apply(ctx)
    }

    /** Srovná značku s nastavením a dá systému vědět. Složku nevytváří (to by překazilo přesun staré `lr-inbox`). */
    fun apply(ctx: Context) {
        val inbox = InboxLocation.dir()
        if (!mark(inbox, hidden(ctx))) return
        val paths = listOf(inbox.path, File(inbox, MARKER).path)
        MediaScannerConnection.scanFile(ctx.applicationContext, paths.toTypedArray(), null, null)
    }

    /** Vytvoří nebo smaže značku; vrací `true`, když se něco změnilo. */
    fun mark(inbox: File, hidden: Boolean): Boolean {
        if (!inbox.isDirectory) return false
        val marker = File(inbox, MARKER)
        if (marker.exists() == hidden) return false
        return runCatching { if (hidden) marker.createNewFile() else marker.delete() }.getOrDefault(false)
    }
}
