package cz.soukr.lrrenamer

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume

/** Připojený výměnný svazek (USB čtečka s kartou). */
data class RemovableVolume(val uuid: String, val volume: StorageVolume) {
    /** Karta se zamčeným přepínačem (write-protect) se připojí jen pro čtení; pro nás je to v pořádku. */
    val readOnly: Boolean get() = volume.state == Environment.MEDIA_MOUNTED_READ_ONLY
    val state: String get() = volume.state
}

object VolumeFinder {
    fun removable(context: Context): List<RemovableVolume> {
        val sm = context.getSystemService(StorageManager::class.java)
        return sm.storageVolumes.mapNotNull { v ->
            val uuid = v.uuid
            // MOUNTED_READ_ONLY = zamčená karta; appka jen čte, takže se bere stejně jako běžná.
            val readable = v.state == Environment.MEDIA_MOUNTED || v.state == Environment.MEDIA_MOUNTED_READ_ONLY
            if (v.isRemovable && readable && uuid != null) {
                RemovableVolume(uuid, v)
            } else null
        }
    }
}
