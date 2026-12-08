package cz.soukr.lrrenamer

import android.os.Environment
import java.io.File
import java.util.Locale

/** Kde leží inbox: `Pictures/lria-inbox` (dříve `Pictures/lr-inbox`, ještě dříve `lr-inbox` v kořeni úložiště). */
object InboxLocation {

    sealed interface Migration {
        data object NotNeeded : Migration
        data class Moved(val from: File, val to: File) : Migration
        /** Stará i nová složka existují; nic se nepřesouvá, aby se nic nesmíchalo. */
        data class BothExist(val legacy: File) : Migration
        data class Failed(val reason: String) : Migration
    }

    @Suppress("DEPRECATION")
    fun dir(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), InboxFolder.NAME)

    /** Dřívější umístění od nejnovějšího: `Pictures/lr-inbox`, pak `lr-inbox` v kořeni úložiště. */
    @Suppress("DEPRECATION")
    fun legacyDirs(): List<File> = listOf(
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), InboxFolder.LEGACY_NAME),
        File(Environment.getExternalStorageDirectory(), InboxFolder.LEGACY_NAME),
    )

    fun migrateLegacy(): Migration {
        val legacy = legacyDirs().firstOrNull { it.isDirectory } ?: return Migration.NotNeeded
        return migrate(legacy, dir())
    }

    /** Jednorázový přesun staré složky do nové (přejmenování na stejném svazku je okamžité a bez kopírování). */
    internal fun migrate(legacy: File, target: File): Migration = when {
        !legacy.isDirectory -> Migration.NotNeeded
        target.exists() -> Migration.BothExist(legacy)
        else -> try {
            target.parentFile?.mkdirs()
            if (legacy.renameTo(target)) Migration.Moved(legacy, target)
            else Migration.Failed("Could not move ${legacy.path} to ${target.path}")
        } catch (e: Exception) {
            Migration.Failed("${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

/** Velikosti pro zobrazení: `1.4 GB`, `512 MB`. */
object Bytes {
    fun format(bytes: Long): String {
        val gb = 1024.0 * 1024 * 1024
        val mb = 1024.0 * 1024
        return when {
            bytes >= gb -> String.format(Locale.ROOT, "%.1f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.ROOT, "%d MB", (bytes / mb).toLong())
            bytes >= 1024 -> String.format(Locale.ROOT, "%d KB", bytes / 1024)
            else -> "$bytes B"
        }
    }
}

/** Stupeň zaplněnosti: do 80 % běžný, od 80 % oranžový, od 90 % červený. */
enum class StorageLevel {
    NORMAL, WARNING, CRITICAL;

    companion object {
        const val WARNING_AT = 0.80
        const val CRITICAL_AT = 0.90

        fun of(fraction: Double): StorageLevel = when {
            fraction >= CRITICAL_AT -> CRITICAL
            fraction >= WARNING_AT -> WARNING
            else -> NORMAL
        }
    }
}

/** Volné a celkové místo svazku, na kterém leží [dir] (nejbližší existující nadřazená složka). */
data class StorageSpace(val free: Long, val total: Long) {
    val used: Long get() = (total - free).coerceAtLeast(0)

    /** Podíl obsazeného místa (0–1) po přidání [adding] bajtů. */
    fun usedFraction(adding: Long = 0): Double =
        if (total <= 0) 0.0 else ((used + adding.coerceAtLeast(0)).toDouble() / total).coerceIn(0.0, 1.0)

    companion object {
        fun of(dir: File): StorageSpace {
            var d: File? = dir
            while (d != null && !d.exists()) d = d.parentFile
            val target = d ?: dir
            return StorageSpace(target.usableSpace, target.totalSpace)
        }
    }
}
