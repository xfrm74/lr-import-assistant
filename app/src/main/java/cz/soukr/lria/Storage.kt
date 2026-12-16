package cz.soukr.lria

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Náhodný přístup ke čtení souboru; nezáleží na tom, jestli je to `File` nebo SAF. */
interface RandomReader : Closeable {
    val length: Long
    fun seek(pos: Long)
    fun read(buf: ByteArray): Int
    fun readFully(buf: ByteArray)
    fun readUnsignedByte(): Int
    fun readUnsignedShort(): Int
    fun readInt(): Int
    fun readLong(): Long
    fun skipBytes(n: Int)
}

/** Big-endian čtečka s malou cache (čtení po jednotlivých bajtech je jinak pomalé). */
abstract class CachedReader : RandomReader {
    /** Přečte od [position] nejvýš [length] bajtů do [dst] od [offset]; vrací počet, na konci -1. */
    protected abstract fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int

    private val block = ByteArray(BLOCK)
    private var blockStart = -1L
    private var blockLen = 0
    private var pos = 0L

    override fun seek(pos: Long) { this.pos = pos }
    override fun skipBytes(n: Int) { pos += n }

    private fun ensure(): Boolean {
        if (pos >= blockStart && pos < blockStart + blockLen) return true
        blockStart = pos - pos % BLOCK
        var total = 0
        while (total < BLOCK) {
            val n = readAt(blockStart + total, block, total, BLOCK - total)
            if (n < 0) break
            total += n
        }
        blockLen = total
        return pos < blockStart + blockLen
    }

    override fun read(buf: ByteArray): Int {
        var done = 0
        while (done < buf.size) {
            if (!ensure()) break
            val off = (pos - blockStart).toInt()
            val n = minOf(buf.size - done, blockLen - off)
            System.arraycopy(block, off, buf, done, n)
            done += n
            pos += n
        }
        return if (done == 0 && buf.isNotEmpty()) -1 else done
    }

    override fun readFully(buf: ByteArray) {
        if (read(buf) < buf.size) throw EOFException()
    }

    override fun readUnsignedByte(): Int {
        if (!ensure()) throw EOFException()
        val b = block[(pos - blockStart).toInt()].toInt() and 0xFF
        pos++
        return b
    }

    override fun readUnsignedShort(): Int = (readUnsignedByte() shl 8) or readUnsignedByte()
    override fun readInt(): Int = (readUnsignedShort() shl 16) or readUnsignedShort()
    override fun readLong(): Long =
        ((readInt().toLong() and 0xFFFFFFFFL) shl 32) or (readInt().toLong() and 0xFFFFFFFFL)

    override fun close() {}

    private companion object { const val BLOCK = 8192 }
}

/** [CachedReader] nad [FileChannel]. */
class ChannelReader(
    private val channel: FileChannel,
    private val onClose: Closeable? = null,
) : CachedReader() {
    override val length: Long get() = channel.size()

    override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int =
        channel.read(ByteBuffer.wrap(dst, offset, length), position)

    override fun close() {
        runCatching { channel.close() }
        runCatching { onClose?.close() }
    }
}

/** Něco, z čeho jde soubor přečíst (metadata) nebo zkopírovat (stream). */
interface FileSource {
    fun openReader(): RandomReader
    fun openStream(): InputStream
}

class LocalFileSource(val file: File) : FileSource {
    override fun openReader(): RandomReader {
        val raf = RandomAccessFile(file, "r")
        return ChannelReader(raf.channel, raf)
    }
    override fun openStream(): InputStream = file.inputStream()
}

/** Uzel stromu složek (karta). Implementace: [FileNode] a SAF `DocumentNode`. */
interface FsNode {
    val name: String
    val isDirectory: Boolean
    val size: Long
    val lastModified: Long
    fun children(): List<FsNode>
    fun source(): FileSource
}

class FileNode(val file: File) : FsNode {
    override val name: String get() = file.name
    override val isDirectory: Boolean get() = file.isDirectory
    override val size: Long get() = file.length()
    override val lastModified: Long get() = file.lastModified()
    override fun children(): List<FsNode> = file.listFiles().orEmpty().map(::FileNode)
    override fun source(): FileSource = LocalFileSource(file)
}

fun FsNode.child(name: String): FsNode? =
    children().firstOrNull { it.name.equals(name, ignoreCase = true) }
