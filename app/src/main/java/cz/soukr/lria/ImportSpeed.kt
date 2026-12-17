package cz.soukr.lria

/** Rychlost kopírování z karty a druhého (kontrolního) čtení. */
class ImportSpeed {
    var bytes = 0L
        private set
    private var copyMillis = 0L
    private var checkedBytes = 0L
    private var checkMillis = 0L

    fun add(size: Long, copy: Long, check: Long?) {
        bytes += size
        copyMillis += copy
        if (check != null) {
            checkedBytes += size
            checkMillis += check
        }
    }

    /**
     * Kontrola mnohem rychlejší než kopírování znamená, že data přišla z mezipaměti systému, ne z karty,
     * a druhé čtení tedy nic neověřilo.
     */
    val checkFromMemory: Boolean
        get() = checkedBytes > 0 && rate(checkedBytes, checkMillis) > maxOf(100.0, 3 * rate(bytes, copyMillis))

    fun describe(): String = "copy ${format(bytes, copyMillis)}" +
        (if (checkedBytes > 0) ", check ${format(checkedBytes, checkMillis)}" else "") +
        if (checkFromMemory) " (the check read from memory, not from the card)" else ""

    private fun rate(size: Long, millis: Long) = size / 1048.576 / millis.coerceAtLeast(1)

    private fun format(size: Long, millis: Long) = "%.1f MB/s".format(java.util.Locale.ROOT, rate(size, millis))
}
