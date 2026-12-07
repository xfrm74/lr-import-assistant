package cz.soukr.lrrenamer

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File

/** Připojený výměnný svazek (USB čtečka s kartou). */
data class RemovableVolume(val uuid: String, val root: File)

object VolumeFinder {
    fun removable(context: Context): List<RemovableVolume> {
        val sm = context.getSystemService(StorageManager::class.java)
        return sm.storageVolumes.mapNotNull { v: StorageVolume ->
            val dir = v.directory
            val uuid = v.uuid
            if (v.isRemovable && v.state == Environment.MEDIA_MOUNTED && dir != null && uuid != null) {
                RemovableVolume(uuid, dir)
            } else null
        }
    }
}
