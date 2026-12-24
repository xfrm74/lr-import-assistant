package cz.soukr.lria

/** Scénáře Test importu. [load] se zapisuje do deníku měření, aby šly výsledky porovnávat zvlášť. */
enum class TestScenario(val title: String, val about: String, val load: String, val minutes: List<Int>) {
    READ_ONLY("Read only",
        "Reads every file from the card twice and compares the reads. Writes nothing to the phone, so it does not wear its storage.",
        "read test", listOf(30, 60, 120, 240, 0)),
    WITH_BREAKS("Read only with breaks",
        "The same, but after every 10 GB the card rests for 2 minutes. Good for finding dropouts that come when the reader is idle or starts again.",
        "test with breaks", listOf(30, 60, 120, 240, 0)),
    FULL_COPY("Full copy",
        "Exactly like a real import: every file is also written to the phone and deleted. It writes about 160 GB per hour, so it is limited to short runs.",
        "import", listOf(15, 30)),
}

/** Kdy karta při testu vypadla. */
enum class LossTime { READING, IN_BREAK, AFTER_BREAK }

/** Kdy udělat pauzu a do které části testu patří výpadek; bez Androidu, aby šlo testovat. */
class BreakPlan(private val everyBytes: Long = 10_000_000_000L, val pauseMs: Long = 2 * 60_000L, private val afterMs: Long = 60_000L) {
    private var bytesAtBreak = 0L
    private var endedAt: Long? = null

    fun due(bytes: Long) = bytes - bytesAtBreak >= everyBytes

    fun ended(now: Long, bytes: Long) { bytesAtBreak = bytes; endedAt = now }

    /** [failedAt] = kdy začal soubor, na kterém čtení selhalo. */
    fun lossTime(failedAt: Long): LossTime =
        if (endedAt?.let { failedAt - it < afterMs } == true) LossTime.AFTER_BREAK else LossTime.READING
}
