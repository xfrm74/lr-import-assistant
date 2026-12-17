package cz.soukr.lria

import android.os.ParcelFileDescriptor
import java.io.FileDescriptor

/** Vyhození souboru z mezipaměti systému, aby další čtení šlo z karty. */
object PageCache {
    init { System.loadLibrary("pagecache") }

    private external fun drop(fd: Int)

    fun drop(file: FileDescriptor) = ParcelFileDescriptor.dup(file).use { drop(it.fd) }
}
