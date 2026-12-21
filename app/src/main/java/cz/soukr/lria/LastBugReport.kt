package cz.soukr.lria

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Poslední rozbor hlášení chyby, aby šel znovu zobrazit a zkopírovat i po zavření okna (v datech appky, jen jeden). */
object LastBugReport {
    private const val FILE = "last-bugreport.txt"
    class Saved(val title: String, val text: String)

    fun save(ctx: Context, name: String, text: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        File(ctx.applicationContext.filesDir, FILE).writeText("$name (analysed $stamp)\n$text")
    }

    fun load(ctx: Context): Saved? {
        val f = File(ctx.applicationContext.filesDir, FILE)
        if (!f.exists()) return null
        val t = f.readText()
        return Saved(t.substringBefore('\n'), t.substringAfter('\n'))
    }
}
