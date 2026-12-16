package cz.soukr.lria

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Zařízení čtené po blocích (USB čtečka, v testech obraz disku). Jen čtení. */
interface BlockDevice {
    val blockSize: Int
    val blockCount: Long

    /** Přečte [count] bloků od [lba] do [dst] od pozice [offset]. */
    fun read(lba: Long, count: Int, dst: ByteArray, offset: Int)
}

/** Čte libovolný úsek v bajtech; celé bloky jdou rovnou do cíle, okraje přes pomocný buffer. */
fun BlockDevice.readBytes(position: Long, dst: ByteArray, offset: Int = 0, length: Int = dst.size - offset) {
    var pos = position
    var off = offset
    var left = length
    var edge: ByteArray? = null
    while (left > 0) {
        val lba = pos / blockSize
        val inBlock = (pos % blockSize).toInt()
        if (inBlock == 0 && left >= blockSize) {
            val count = minOf(left, MAX_TRANSFER) / blockSize
            read(lba, count, dst, off)
            val n = count * blockSize
            pos += n; off += n; left -= n
        } else {
            val block = edge ?: ByteArray(blockSize).also { edge = it }
            read(lba, 1, block, 0)
            val n = minOf(blockSize - inBlock, left)
            System.arraycopy(block, inBlock, dst, off, n)
            pos += n; off += n; left -= n
        }
    }
}

private const val MAX_TRANSFER = 64 * 1024

private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u8(at: Int) = get(at).toInt() and 0xFF
private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF
private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xFFFFFFFFL
private fun ByteArray.ascii(at: Int, length: Int) = String(this, at, length, Charsets.US_ASCII)

class CardEntry(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    internal val firstCluster: Long,
    /** exFAT: soubor leží souvisle a FAT se pro něj nepoužívá. */
    internal val contiguous: Boolean = false,
    /** exFAT: za touto délkou nejsou data zapsaná a čtou se jako nuly. */
    internal val validSize: Long = size,
)

/** Souborový systém karty, jen pro čtení. FAT32 a exFAT se liší hlavně zápisem složek. */
abstract class CardFs internal constructor(
    private val device: BlockDevice,
    private val fatStart: Long,
    private val dataStart: Long,
    val clusterSize: Int,
    private val clusterCount: Long,
) {
    abstract val type: String

    /** Sériové číslo svazku; Android ho ukazuje jako `XXXX-XXXX`. */
    abstract val serial: String
    abstract val root: CardEntry

    abstract fun list(directory: CardEntry): List<CardEntry>

    // Poslední přečtený kus FAT; data souborů se necachují, ta se vždy čtou z karty.
    private val fatCache = ByteArray(4096)
    private var fatCacheAt = -1L

    /** Následující cluster v řetězu, nebo `null` na konci. */
    private fun next(cluster: Long): Long? {
        val at = fatStart + cluster * 4
        val block = at - at % fatCache.size
        if (block != fatCacheAt) {
            fatCacheAt = -1
            device.readBytes(block, fatCache)
            fatCacheAt = block
        }
        val value = le(fatCache).u32((at - block).toInt()) and entryMask
        return value.takeIf { it >= 2 && it < clusterCount + 2 }
    }

    protected open val entryMask: Long get() = 0xFFFFFFFFL

    private fun offsetOf(cluster: Long): Long {
        if (cluster < 2 || cluster >= clusterCount + 2) throw IOException("bad cluster $cluster")
        return dataStart + (cluster - 2) * clusterSize
    }

    // Kde se v posledním řetězu skončilo, aby se u velkého souboru neprocházela FAT pokaždé od začátku.
    private var walkFirst = -1L
    private var walkIndex = 0
    private var walkCluster = 0L

    private fun seekChain(first: Long, index: Int): Long {
        var i = 0
        var cluster = first
        if (walkFirst == first && walkIndex <= index) { i = walkIndex; cluster = walkCluster }
        while (i < index) {
            cluster = next(cluster) ?: throw IOException("cluster chain ends early")
            i++
        }
        walkFirst = first; walkIndex = index; walkCluster = cluster
        return cluster
    }

    /** Čte souvislé úseky najednou; [from] je pozice v řetězu clusterů začínajícím na [first]. */
    private fun readChain(first: Long, contiguous: Boolean, from: Long, dst: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        if (contiguous) {
            device.readBytes(offsetOf(first) + from, dst, offset, length)
            return
        }
        var cluster = seekChain(first, (from / clusterSize).toInt())
        var within = (from % clusterSize).toInt()
        var off = offset
        var left = length
        while (left > 0) {
            var last = cluster
            var run = clusterSize - within
            var following: Long? = null
            while (run < left) {
                following = next(last) ?: throw IOException("cluster chain ends early")
                if (following != last + 1) break
                last = following
                run += clusterSize
            }
            val n = minOf(run, left)
            device.readBytes(offsetOf(cluster) + within, dst, off, n)
            off += n; left -= n; within = 0
            if (left > 0) cluster = following!!
        }
    }

    /** Přečte nejvýš [length] bajtů souboru od [position]; vrací počet (-1 na konci). */
    fun read(file: CardEntry, position: Long, dst: ByteArray, offset: Int = 0, length: Int = dst.size - offset): Int {
        if (position >= file.size) return -1
        val n = minOf(length.toLong(), file.size - position).toInt()
        val valid = (file.validSize - position).coerceIn(0, n.toLong()).toInt()
        readChain(file.firstCluster, file.contiguous, position, dst, offset, valid)
        dst.fill(0, offset + valid, offset + n)
        return n
    }

    /** Celý obsah složky jako bajty (záznamy po 32 B). Kořen nemá známou velikost, čte se po konec řetězu. */
    protected fun directoryBytes(directory: CardEntry): ByteArray {
        if (directory.firstCluster < 2) return ByteArray(0)
        var size = directory.size
        if (size <= 0) {
            var cluster: Long? = directory.firstCluster
            var clusters = 0
            while (cluster != null) {
                if (++clusters > MAX_DIR_BYTES / clusterSize) throw IOException("directory too large or looping")
                cluster = next(cluster)
            }
            size = clusters.toLong() * clusterSize
        }
        if (size > MAX_DIR_BYTES) throw IOException("directory too large")
        val bytes = ByteArray(size.toInt())
        readChain(directory.firstCluster, directory.contiguous, 0, bytes, 0, bytes.size)
        return bytes
    }

    companion object {
        private const val MAX_DIR_BYTES = 32 * 1024 * 1024

        /** Najde oddíl (bez tabulky, MBR nebo GPT) a podle zaváděcího sektoru otevře exFAT nebo FAT32. */
        fun open(device: BlockDevice): CardFs {
            val first = sector(device, 0)
            probe(device, 0, first)?.let { return it }
            if (le(first).u16(510) != 0xAA55) throw IOException("no partition table or known file system")
            val starts = mutableListOf<Long>()
            for (i in 0 until 4) {
                val at = 446 + i * 16
                val type = le(first).u8(at + 4)
                if (type == 0xEE) starts += gptStarts(device) else if (type != 0) starts += le(first).u32(at + 8)
            }
            for (lba in starts) {
                if (lba <= 0 || lba >= device.blockCount) continue
                probe(device, lba * device.blockSize, sector(device, lba * device.blockSize))?.let { return it }
            }
            throw IOException("no exFAT or FAT32 partition found")
        }

        private fun sector(device: BlockDevice, position: Long) = ByteArray(512).also { device.readBytes(position, it) }

        private fun gptStarts(device: BlockDevice): List<Long> {
            val header = sector(device, device.blockSize.toLong())
            if (header.ascii(0, 8) != "EFI PART") return emptyList()
            val table = le(header).getLong(72) * device.blockSize
            val count = minOf(le(header).u32(80), 128L).toInt()
            val entrySize = le(header).u32(84).toInt()
            if (count <= 0 || entrySize !in 128..4096) return emptyList()
            val entries = ByteArray(count * entrySize).also { device.readBytes(table, it) }
            return (0 until count).map { le(entries).getLong(it * entrySize + 32) }.filter { it > 0 }
        }

        private fun probe(device: BlockDevice, start: Long, boot: ByteArray): CardFs? = when {
            boot.ascii(3, 8) == "EXFAT   " -> ExFatFs.open(device, start, le(boot))
            boot.ascii(82, 8) == "FAT32   " -> Fat32Fs.open(device, start, le(boot))
            else -> null
        }

        internal fun serialText(value: Long) = "%04X-%04X".format(value ushr 16, value and 0xFFFF)
    }
}

private class Fat32Fs(
    device: BlockDevice, fatStart: Long, dataStart: Long, clusterSize: Int, clusterCount: Long,
    rootCluster: Long, override val serial: String,
) : CardFs(device, fatStart, dataStart, clusterSize, clusterCount) {
    override val type = "FAT32"
    override val entryMask = 0x0FFFFFFFL
    override val root = CardEntry("", true, 0, rootCluster)

    override fun list(directory: CardEntry): List<CardEntry> {
        val bytes = directoryBytes(directory)
        val b = le(bytes)
        val out = mutableListOf<CardEntry>()
        val longName = sortedMapOf<Int, String>()
        var checksum = -1
        for (at in 0 until bytes.size - 31 step 32) {
            val first = b.u8(at)
            if (first == 0) break
            val attributes = b.u8(at + 11)
            if (first == 0xE5) { longName.clear(); continue }
            if (attributes and 0x3F == 0x0F) {
                if (first and 0x40 != 0) { longName.clear(); checksum = b.u8(at + 13) }
                longName[first and 0x1F] = buildString {
                    for (i in LONG_NAME_OFFSETS) {
                        val c = b.u16(at + i)
                        if (c == 0 || c == 0xFFFF) break
                        append(c.toChar())
                    }
                }
                continue
            }
            val long = if (longName.isNotEmpty() && checksum == shortChecksum(bytes, at)) longName.values.joinToString("") else null
            longName.clear()
            if (attributes and 0x08 != 0) continue   // jmenovka svazku
            val name = long ?: shortName(bytes, at)
            if (name == "." || name == "..") continue
            val cluster = (b.u16(at + 20).toLong() shl 16) or b.u16(at + 26).toLong()
            val isDirectory = attributes and 0x10 != 0
            out += CardEntry(name, isDirectory, if (isDirectory) 0 else b.u32(at + 28), cluster)
        }
        return out
    }

    private fun shortChecksum(bytes: ByteArray, at: Int): Int {
        var sum = 0
        for (i in 0 until 11) sum = (((sum and 1) shl 7) + (sum ushr 1) + (bytes[at + i].toInt() and 0xFF)) and 0xFF
        return sum
    }

    private fun shortName(bytes: ByteArray, at: Int): String {
        val raw = bytes.copyOfRange(at, at + 11)
        if (raw[0] == 0x05.toByte()) raw[0] = 0xE5.toByte()
        val case = bytes[at + 12].toInt()
        var base = String(raw, 0, 8, Charsets.ISO_8859_1).trimEnd()
        var ext = String(raw, 8, 3, Charsets.ISO_8859_1).trimEnd()
        if (case and 0x08 != 0) base = base.lowercase()
        if (case and 0x10 != 0) ext = ext.lowercase()
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    companion object {
        private val LONG_NAME_OFFSETS = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)

        fun open(device: BlockDevice, start: Long, boot: ByteBuffer): Fat32Fs {
            val sector = boot.u16(11)
            val perCluster = boot.u8(13)
            if (sector !in listOf(512, 1024, 2048, 4096) || perCluster == 0) throw IOException("damaged FAT32 boot sector")
            val reserved = boot.u16(14).toLong()
            val fats = boot.u8(16)
            val fatSectors = boot.u32(36)
            val total = boot.u32(32)
            val dataSector = reserved + fats * fatSectors
            return Fat32Fs(
                device, start + reserved * sector, start + dataSector * sector, sector * perCluster,
                (total - dataSector) / perCluster, boot.u32(44), serialText(boot.u32(67)),
            )
        }
    }
}

private class ExFatFs(
    device: BlockDevice, fatStart: Long, dataStart: Long, clusterSize: Int, clusterCount: Long,
    rootCluster: Long, override val serial: String,
) : CardFs(device, fatStart, dataStart, clusterSize, clusterCount) {
    override val type = "exFAT"
    override val root = CardEntry("", true, 0, rootCluster)

    override fun list(directory: CardEntry): List<CardEntry> {
        val bytes = directoryBytes(directory)
        val b = le(bytes)
        val out = mutableListOf<CardEntry>()
        var at = 0
        while (at + 32 <= bytes.size) {
            val kind = b.u8(at)
            if (kind == 0) break
            // Sada záznamů souboru: 0x85 soubor, 0xC0 umístění a délka, 0xC1… jméno po 15 znacích.
            val secondary = if (kind == 0x85) b.u8(at + 1) else 0
            if (kind != 0x85 || secondary < 2 || at + (secondary + 1) * 32 > bytes.size || b.u8(at + 32) != 0xC0) {
                at += 32
                continue
            }
            val stream = at + 32
            val nameLength = b.u8(stream + 3)
            val name = StringBuilder()
            for (i in 2..secondary) {
                val part = at + i * 32
                if (b.u8(part) != 0xC1) break
                for (c in 0 until 15) if (name.length < nameLength) name.append(b.u16(part + 2 + c * 2).toChar())
            }
            val length = b.getLong(stream + 24)
            out += CardEntry(
                name.toString(), b.u16(at + 4) and 0x10 != 0, length, b.u32(stream + 20),
                contiguous = b.u8(stream + 1) and 0x02 != 0, validSize = b.getLong(stream + 8),
            )
            at += (secondary + 1) * 32
        }
        return out
    }

    companion object {
        fun open(device: BlockDevice, start: Long, boot: ByteBuffer): ExFatFs {
            val sectorShift = boot.u8(108)
            val clusterShift = boot.u8(109)
            if (sectorShift !in 9..12 || sectorShift + clusterShift > 25) throw IOException("damaged exFAT boot sector")
            val sector = 1 shl sectorShift
            return ExFatFs(
                device, start + boot.u32(80) * sector, start + boot.u32(88) * sector, sector shl clusterShift,
                boot.u32(92), boot.u32(96), serialText(boot.u32(100)),
            )
        }
    }
}
