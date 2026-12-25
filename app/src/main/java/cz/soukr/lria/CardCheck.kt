package cz.soukr.lria

import kotlin.random.Random

/**
 * Ověření, že karta opravdu čte. Začátek souboru, na kterém čtení spadlo, může telefon vracet z mezipaměti,
 * i když čtečka neodpovídá. Proto se čte z náhodných míst uprostřed několika souborů, které se ještě nečetly celé.
 */
object CardCheck {
    private const val BLOCK = 4096

    fun readable(files: List<Pair<FileSource, Long>>, random: Random = Random.Default, samples: Int = 3): Boolean {
        if (files.isEmpty()) return false
        val picked = files.shuffled(random).take(samples)
        return try {
            for (i in 0 until samples) {
                val (source, size) = picked[i % picked.size]
                // Prostřední polovina souboru: začátek a konec už četl otisk pro kontrolu duplicit.
                val from = size / 4
                val span = (size / 2 - BLOCK).coerceAtLeast(0)
                // Bez mezipaměti: jinak by mrtvá karta mohla vypadat, že čte.
                UncachedSource(source).openReader().use { r ->
                    r.seek(if (span > 0) from + random.nextLong(span) else 0)
                    r.readFully(ByteArray(minOf(BLOCK.toLong(), size).toInt()))
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
