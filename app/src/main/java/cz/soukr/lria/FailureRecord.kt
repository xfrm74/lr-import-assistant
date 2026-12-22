package cz.soukr.lria

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Záznam okolností první chyby čtení karty (řádek chyby, `power trail`, USB ping, systémová oznámení z následujících
 * 90 s). Je v samostatném souboru, který „Clear“ nemaže, a přikládá se ke každému kopírování diagnostiky.
 */
object FailureRecord {
    private const val FILE = "last-failure.txt"
    private const val HEADER = "=== failure record"
    private const val MAX_CHARS = 64 * 1024
    private const val WINDOW_MS = 90_000L
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private var until = 0L

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE)

    /** Začne nový záznam na 90 s. Když už jeden běží (chybu ohlásí import i probe), pokračuje se v něm. */
    @Synchronized fun begin(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now < until) return
        until = now + WINDOW_MS
        appendTo(file(ctx), "$HEADER ${fmt.format(LocalDateTime.now())} ===\n")
    }

    /** Volá `ReaderEvents.log`; zapíše řádek jen v okně po chybě. */
    @Synchronized fun capture(ctx: Context, line: String) {
        if (SystemClock.elapsedRealtime() < until) appendTo(file(ctx), line)
    }

    @Synchronized fun load(ctx: Context): String? = SafeFiles.read(file(ctx)).ifBlank { null }

    /** Připojí text; nad limit se soubor (najednou) zkrátí na nejnovější celé záznamy. */
    fun appendTo(f: File, text: String, max: Int = MAX_CHARS) {
        SafeFiles.append(f, text)
        if (f.length() > max) SafeFiles.replace(f, trim(SafeFiles.read(f), max / 2))
    }

    internal fun trim(all: String, max: Int): String {
        val tail = all.takeLast(max)
        val i = tail.indexOf(HEADER)
        return if (i >= 0) tail.substring(i) else tail
    }
}
