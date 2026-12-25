package cz.soukr.lria

import java.io.File

/**
 * Soubory, které se při kontrole duplicit nepodařilo přečíst, se zkusí znovu, i když je jich jen pár (krátký výpadek
 * čtečky). [cardReady] ověří, že karta čte (a případně na ni počká); když vrátí `false`, zůstanou jako chyby.
 */
fun retryUnreadable(
    candidates: List<Candidate>,
    rounds: Int = 3,
    stop: () -> Boolean = { false },
    cardReady: (List<Candidate>) -> Boolean,
    again: (List<PlannedFile>) -> List<Candidate>,
): List<Candidate> {
    var result = candidates
    repeat(rounds) {
        val bad = result.filter { it.ioFailure }
        if (bad.isEmpty() || stop() || !cardReady(result)) return result
        val redone = again(bad.map { it.planned }).associateBy { it.planned }
        result = result.map { redone[it.planned] ?: it }
    }
    return result
}

/** Nedokončené kopie po importu, který systém ukončil uprostřed souboru. */
object PartFiles {
    private val BATCH = Regex("""\d{8}-\d{6}""")
    private val PART = Regex("""\d{8}_\d{6}_\d{4}_.+\.[A-Za-z0-9]+\.part""")

    /** Smaže jen soubory `.part` pojmenované appkou v jejích dávkách; volat, když žádný jiný import neběží. */
    fun clean(inbox: File): Int =
        inbox.listFiles { f -> f.isDirectory && BATCH.matches(f.name) }.orEmpty().sumOf { dir ->
            dir.listFiles { f -> f.isFile && PART.matches(f.name) }.orEmpty().count { it.delete() }
        }
}
