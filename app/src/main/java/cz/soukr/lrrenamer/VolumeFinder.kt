package cz.soukr.lrrenamer

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume

/** Připojený výměnný svazek (USB čtečka s kartou). */
data class RemovableVolume(val uuid: String, val volume: StorageVolume)

object VolumeFinder {
    fun removable(context: Context): List<RemovableVolume> {
        val sm = context.getSystemService(StorageManager::class.java)
        return sm.storageVolumes.mapNotNull { v ->
            val uuid = v.uuid
            if (v.isRemovable && v.state == Environment.MEDIA_MOUNTED && uuid != null) {
                RemovableVolume(uuid, v)
            } else null
        }
    }
}
