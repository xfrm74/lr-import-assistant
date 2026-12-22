package cz.soukr.lria

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Záznam okolností první chyby čtení karty (řádek chyby, `power trail`, USB ping, systémová oznámení z následujících
 * 90 s). Je v samostatném souboru, který „Clear“ časové osy nemaže, a přikládá se ke každému kopírování diagnostiky.
 */
object FailureRecord {
    private const val FILE = "last-failure.txt"
    private const val MAX_CHARS = 64 * 1024
    private const val WINDOW_MS = 90_000L
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private val lock = Any()
    @Volatile private var until = 0L

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE)

    /** Začne nový záznam; následujících 90 s se do něj kopírují řádky časové osy. */
    fun begin(ctx: Context, now: Long = System.currentTimeMillis()) {
        until = now + WINDOW_MS
        synchronized(lock) { appendTo(file(ctx), "=== failure record ${fmt.format(Date(now))} ===\n") }
    }

    /** Volá `ReaderEvents.log`; zapíše řádek jen v okně po chybě. */
    fun capture(ctx: Context, line: String, now: Long = System.currentTimeMillis()) {
        if (now > until) return
        synchronized(lock) { appendTo(file(ctx), line) }
    }

    fun load(ctx: Context): String? = synchronized(lock) { file(ctx).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() } }

    /** Připojí text; při překročení limitu zůstane konec souboru, oříznutý na začátek celého záznamu. */
    fun appendTo(f: File, text: String) {
        val all = (if (f.exists()) f.readText() else "") + text
        f.writeText(if (all.length <= MAX_CHARS) all else trim(all))
    }

    internal fun trim(all: String, max: Int = MAX_CHARS): String {
        val tail = all.takeLast(max)
        val i = tail.indexOf("=== failure record")
        return if (i >= 0) tail.substring(i) else tail
    }
}
