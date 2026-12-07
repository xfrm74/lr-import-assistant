package cz.soukr.lrrenamer

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File

/** Připojený výměnný svazek (USB čtečka s kartou). */
data class RemovableVolume(val uuid: String, val root: File, val reported: File)

object VolumeFinder {
    /**
     * Samsung vrací z `StorageVolume.directory` surový přípojný bod `/mnt/media_rw/UUID`,
     * ke kterému aplikace nemá přístup. Čitelná je cesta `/storage/UUID`.
     */
    internal fun pickRoot(uuid: String, reported: File): File =
        listOf(File("/storage", uuid), reported).firstOrNull { it.canRead() } ?: reported

    fun removable(context: Context): List<RemovableVolume> {
        val sm = context.getSystemService(StorageManager::class.java)
        return sm.storageVolumes.mapNotNull { v: StorageVolume ->
            val dir = v.directory
            val uuid = v.uuid
            if (v.isRemovable && v.state == Environment.MEDIA_MOUNTED && dir != null && uuid != null) {
                RemovableVolume(uuid, pickRoot(uuid, dir), dir)
            } else null
        }
    }
}
