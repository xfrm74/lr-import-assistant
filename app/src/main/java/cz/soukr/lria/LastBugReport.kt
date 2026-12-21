package cz.soukr.lria

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Poslední rozbor hlášení chyby, aby šel znovu zobrazit a zkopírovat i po zavření okna (v datech appky, jen jeden). */
object LastBugReport {
    private const val FILE = "last-bugreport.txt"
    private const val FULL = "last-bugreport-full.txt"
    class Saved(val title: String, val text: String, val full: String)

    private fun dir(ctx: Context) = ctx.applicationContext.filesDir

    fun save(ctx: Context, name: String, text: String, full: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        File(dir(ctx), FILE).writeText("$name (analysed $stamp)\n$text")
        File(dir(ctx), FULL).writeText(full)
    }

    /** Smaže uložený rozbor (spolu s „Clear“ časové osy). */
    fun clear(ctx: Context) { File(dir(ctx), FILE).delete(); File(dir(ctx), FULL).delete() }

    fun load(ctx: Context): Saved? {
        val f = File(dir(ctx), FILE)
        if (!f.exists()) return null
        val t = f.readText()
        val full = File(dir(ctx), FULL).takeIf { it.exists() }?.readText() ?: t.substringAfter('\n')
        return Saved(t.substringBefore('\n'), t.substringAfter('\n'), full)
    }
}
