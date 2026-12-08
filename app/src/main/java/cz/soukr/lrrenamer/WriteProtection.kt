package cz.soukr.lrrenamer

/**
 * Pozná kartu chráněnou proti zápisu (zamčený přepínač). Stav svazku `MOUNTED_READ_ONLY` tuhle čtečku nehlásí,
 * proto se ptáme poskytovatele souborů: kořen zamčené karty nepodporuje vytváření souborů.
 */
object WriteProtection {
    /** Hodnota `DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE`. */
    const val FLAG_DIR_SUPPORTS_CREATE = 1 shl 3

    /** [flags] `null` = nezjištěno; pak se věří jen stavu svazku. */
    fun isProtected(volumeReadOnly: Boolean, flags: Int?): Boolean =
        volumeReadOnly || (flags != null && flags and FLAG_DIR_SUPPORTS_CREATE == 0)

    /** Krátký popis pro diagnostiku (klepnutí na zámek). */
    fun describe(volumeState: String, flags: Int?): String =
        "volume state: $volumeState\nroot flags: ${flags?.let { "0x" + Integer.toHexString(it) } ?: "unknown"}" +
            "\ncreate files: ${flags?.let { if (it and FLAG_DIR_SUPPORTS_CREATE != 0) "yes" else "no" } ?: "unknown"}"
}
