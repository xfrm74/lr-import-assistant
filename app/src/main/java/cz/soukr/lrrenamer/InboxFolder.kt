package cz.soukr.lrrenamer

import java.io.File

/** Složka `lria-inbox` (dříve `lr-inbox`). */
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
        dir.exists() -> Status.Failed(dir, "A file with the same name already exists")
        dir.mkdirs() || dir.isDirectory -> Status.Created(dir)
        else -> Status.Failed(dir, "Could not create the folder")
    }

    companion object {
        const val NAME = "lria-inbox"

        /** Dřívější název složky (do 8. 12. 2026); stará data se z něj přesunou. */
        const val LEGACY_NAME = "lr-inbox"
    }
}
