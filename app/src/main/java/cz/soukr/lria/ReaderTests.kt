package cz.soukr.lria

import android.content.Context
import androidx.core.content.edit

/**
 * Sada pokusů, které mají odlišit příčiny výpadků čtečky (návod a vyhodnocení: `docs/reader-tests.md`). Zvolený pokus
 * se zapisuje ke každému úseku deníku; do postupu se počítají jen úseky, které jeho podmínkám opravdu odpovídají.
 */
enum class ReaderTest(val id: String, val title: String, val steps: String, val matches: (Conditions) -> Boolean) {
    IDLE_BATTERY("T1", "Idle on battery (baseline)",
        "Phone on battery, reader plugged in directly, nothing else running.",
        { it.power == "batt" && it.load == "idle" && !it.reader.endsWith("@usb2") }),
    IMPORT_BATTERY("T2", "Test import on battery",
        "Phone on battery (start above 80 %), reader plugged in directly. Start menu → Diagnostics & tools → Test import → Read only (not with breaks) and leave it running.",
        { it.power == "batt" && (it.load.startsWith("import") || it.load.startsWith("read test")) && !it.reader.endsWith("@usb2") }),
    AIRPLANE("T3", "Idle on battery, airplane mode",
        "Same as T1, but with airplane mode on and Wi-Fi and Bluetooth off.",
        { it.power == "batt" && it.load == "idle, airplane" && !it.reader.endsWith("@usb2") }),
    USB2("T4", "Idle on battery, USB 2.0",
        "Same as T1, but with the USB 2.0 reader (or the Lexar through a USB 2.0-only adapter). Tap “Allow reader access” so the app can check the link speed.",
        { it.power == "batt" && it.load == "idle" && it.reader.endsWith("@usb2") }),
    HUB("T5", "Idle with a powered hub",
        "Reader plugged into a USB-C hub with its own charger connected.",
        { it.power != "batt" && it.power != "?" && it.power != "wireless" && it.load == "idle" });

    /** Postup pokusu z deníku. */
    fun progress(segments: List<Segment>): Progress {
        val mine = segments.filter { it.cond.test == id && matches(it.cond) }
        return Progress(mine.sumOf { it.okMs }, mine.count { ExposureReport.countsAsFailure(it) },
            segments.filter { it.cond.test == id && !matches(it.cond) }.sumOf { it.okMs })
    }

    class Progress(val okMs: Long, val failures: Int, val otherMs: Long) {
        /** Hotovo po [GOAL_MS] měření, nebo po [GOAL_FAILURES] chybách (dál by se jen potvrzovalo totéž). */
        val done get() = okMs >= GOAL_MS || failures >= GOAL_FAILURES
        fun text() = "${ExposureReport.duration(okMs)} of ${ExposureReport.duration(GOAL_MS)}, $failures failure${if (failures == 1) "" else "s"}" +
            (if (done) ", done" else "") +
            (if (otherMs >= 60_000) " (${ExposureReport.duration(otherMs)} not counted: conditions did not match)" else "")
    }

    companion object {
        /** Při jedné chybě za půl hodiny by 2 hodiny bez chyby vyšly náhodou jen asi ve 2 % případů. */
        const val GOAL_MS = 2 * 3_600_000L
        const val GOAL_FAILURES = 3
        private const val KEY = "reader_test"
        @Volatile private var active: ReaderTest? = null
        @Volatile private var loaded = false

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

        fun active(ctx: Context): ReaderTest? {
            if (!loaded) { active = entries.firstOrNull { it.id == prefs(ctx).getString(KEY, null) }; loaded = true }
            return active
        }

        fun select(ctx: Context, t: ReaderTest?) {
            if (t == active(ctx)) return
            active = t
            prefs(ctx).edit { putString(KEY, t?.id) }
            ReaderEvents.log(ctx, if (t == null) "reader test: none selected" else "reader test ${t.id} selected: ${t.title}")
        }
    }
}
