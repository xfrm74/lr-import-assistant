package cz.soukr.lrrenamer

import java.io.File

/** Složka `lr-inbox` v kořeni interního úložiště. */
class InboxFolder(private val dir: File) {

    sealed interface Status {
        val dir: File
        data class Existed(override val dir: File) : Status
        data class Created(override val dir: File) : Status
        data class Failed(override val dir: File, val reason: String) : Status
    }

    /** Ověří, že složka existuje; pokud ne, vytvoří ji. Bezpečné volat opakovaně. */
    fun ensure(): Status = when {
        dir.isDirectory -> Status.Existed(dir)
        dir.exists() -> Status.Failed(dir, "Existuje soubor stejného jména")
        dir.mkdirs() || dir.isDirectory -> Status.Created(dir)
        else -> Status.Failed(dir, "Složku se nepodařilo vytvořit")
    }

    companion object {
        const val NAME = "lr-inbox"
    }
}
