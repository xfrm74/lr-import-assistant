package cz.soukr.lria

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Kontrola obsahu jednoho souboru podle typu (nekomprimovaný ARW má vlastní, [DamageCheck]): JPG se projde celý,
 * u ostatních RAW a videí se ověří jen stavba souboru a že data neobsahují dlouhé bloky nul. Soubory jen čte.
 */
object FileCheck {
    val MEDIA = setOf("jpg", "jpeg", "raf", "nef", "arw", "cr2", "dng", "mov", "mp4", "avi")

    private const val HEAD = 4096
    private const val ZERO_BLOCK = 8192
    private val VIDEO = setOf("mp4", "mov", "avi")
    private const val MAX_JPEG = 200_000_000L

    enum class Depth { FULL, STRUCTURE, NONE }

    /** [problem] `null` = nic nenalezeno; [unreadable] = soubor nepůjde otevřít. */
    class Result(val depth: Depth, val problem: String? = null, val unreadable: Boolean = false)

    fun check(file: File): Result {
        val size = file.length()
        if (size < 16) return Result(Depth.STRUCTURE, "only $size B long", unreadable = true)
        val ext = file.extension.lowercase()
        return RandomAccessFile(file, "r").use { f ->
            // Videa bývají větší než 2 GB, proto se čtou po hlavičkách, bez mapování do paměti.
            if (ext in VIDEO) {
                val head = ByteArray(minOf(size, HEAD.toLong()).toInt()).also { f.readFully(it) }
                if (size >= HEAD && head.all { it == 0.toByte() }) return Result(Depth.STRUCTURE, "starts with zero bytes", unreadable = true)
                return if (ext == "avi") riff(f, size) else boxes(f, size)
            }
            if (size > Int.MAX_VALUE) return Result(Depth.NONE, "too large to check")
            val data = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, size)
            if (size >= HEAD && (0 until HEAD).all { data.get(it) == 0.toByte() }) {
                return Result(Depth.STRUCTURE, "starts with zero bytes", unreadable = true)
            }
            when (ext) {
                "jpg", "jpeg" -> jpeg(data)
                "nef", "arw", "cr2", "dng" -> tiff(data)
                "raf" -> raf(data)
                else -> Result(Depth.NONE, "unknown type")
            }
        }
    }

    private fun jpeg(data: ByteBuffer): Result {
        if (data.limit() > MAX_JPEG) return Result(Depth.NONE, "too large to check")
        val bytes = ByteArray(data.limit()).also { data.duplicate().get(it) }
        val r = JpegCheck.check(bytes)
        val header = r.problem == "no JPEG header"
        return Result(if (r.full) Depth.FULL else Depth.STRUCTURE, r.problem, unreadable = header)
    }

    private fun u32(data: ByteBuffer, at: Int) = data.getInt(at).toLong() and 0xFFFFFFFFL

    /** Je v úseku blok nul? Stačí projít po osmicích bajtů zarovnaně. */
    private fun zeroBlock(data: ByteBuffer, from: Long, length: Long): Long? {
        var zeros = 0
        var i = from.toInt()
        val end = (from + length).toInt()
        while (i + 8 <= end) {
            if (data.getLong(i) == 0L) {
                zeros += 8
                if (zeros >= ZERO_BLOCK) return (i + 8 - zeros).toLong()
            } else zeros = 0
            i += 8
        }
        return null
    }

    private fun tiff(source: ByteBuffer): Result {
        val data = source.duplicate()
        data.order(
            when {
                data.get(0) == 'I'.code.toByte() && data.get(1) == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
                data.get(0) == 'M'.code.toByte() && data.get(1) == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
                else -> return Result(Depth.STRUCTURE, "no RAW header", unreadable = true)
            },
        )
        val size = data.limit().toLong()
        if (data.getShort(2).toInt() != 42) return Result(Depth.STRUCTURE, "no RAW header", unreadable = true)
        val queue = ArrayDeque(listOf(u32(data, 4)))
        val seen = HashSet<Long>()
        val blocks = mutableListOf<Pair<Long, Long>>()
        while (queue.isNotEmpty() && seen.size < 64) {
            val at = queue.removeFirst()
            if (at == 0L || !seen.add(at)) continue
            if (at > size - 2) return Result(Depth.STRUCTURE, "the file is shorter than its structure says (truncated)")
            val count = data.getShort(at.toInt()).toInt() and 0xFFFF
            if (at + 2 + count * 12L + 4 > size) return Result(Depth.STRUCTURE, "broken file structure")
            val tags = HashMap<Int, LongArray>()
            for (i in 0 until count) {
                val e = (at + 2 + i * 12).toInt()
                val tag = data.getShort(e).toInt() and 0xFFFF
                if (tag !in setOf(273, 279, 324, 325, 330, 513, 514)) continue
                val bytes = when (data.getShort(e + 2).toInt()) { 3 -> 2; 4, 13 -> 4; else -> continue }
                val n = u32(data, e + 4)
                if (n < 1 || n > 100_000) continue
                val where = if (bytes * n <= 4) (e + 8).toLong() else u32(data, e + 8)
                if (where + bytes * n > size) return Result(Depth.STRUCTURE, "the file is shorter than its structure says (truncated)")
                tags[tag] = LongArray(n.toInt()) {
                    if (bytes == 2) data.getShort((where + it * 2).toInt()).toLong() and 0xFFFF else u32(data, (where + it * 4).toInt())
                }
            }
            for ((offsets, lengths) in listOf(273 to 279, 324 to 325, 513 to 514)) {
                val o = tags[offsets] ?: continue
                val l = tags[lengths] ?: continue
                for (i in 0 until minOf(o.size, l.size)) blocks += o[i] to l[i]
            }
            tags[330]?.forEach { queue.add(it) }
            queue.add(u32(data, (at + 2 + count * 12).toInt()))
        }
        if (blocks.isEmpty()) return Result(Depth.NONE, "no image data found")
        if (blocks.any { it.first + it.second > size }) return Result(Depth.STRUCTURE, "the file is shorter than its image data (truncated)")
        val main = blocks.maxBy { it.second }
        zeroBlock(data, main.first, main.second)?.let { return Result(Depth.STRUCTURE, "a block of zeros at byte $it of the file") }
        return Result(Depth.STRUCTURE)
    }

    private fun raf(source: ByteBuffer): Result {
        val data = source.duplicate().order(ByteOrder.BIG_ENDIAN)
        val magic = "FUJIFILMCCD-RAW"
        if (data.limit() < 160 || magic.indices.any { data.get(it) != magic[it].code.toByte() }) {
            return Result(Depth.STRUCTURE, "no RAF header", unreadable = true)
        }
        val size = data.limit().toLong()
        for (at in intArrayOf(84, 92, 100)) {
            if (u32(data, at) + u32(data, at + 4) > size) return Result(Depth.STRUCTURE, "the file is shorter than its structure says (truncated)")
        }
        zeroBlock(data, u32(data, 100), u32(data, 104))?.let { return Result(Depth.STRUCTURE, "a block of zeros at byte $it of the file") }
        return Result(Depth.STRUCTURE)
    }

    /** MP4 a MOV: krabice musí na sebe navazovat až do konce a mezi nimi být popis (moov) i data (mdat). */
    private fun boxes(f: RandomAccessFile, size: Long): Result {
        var at = 0L
        val types = HashSet<String>()
        while (at + 8 <= size) {
            f.seek(at)
            var length = f.readInt().toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also { f.readFully(it) }, Charsets.ISO_8859_1)
            if (length == 1L && at + 16 <= size) length = f.readLong()
            else if (length == 0L) length = size - at
            if (length < 8 || type.any { it.code < 32 }) break
            if (length > size - at) return Result(Depth.STRUCTURE, "the video is cut off (truncated)")
            types += type
            at += length
        }
        if ("moov" !in types || "mdat" !in types) return Result(Depth.STRUCTURE, "the video has no index or no data", unreadable = true)
        return Result(Depth.STRUCTURE)
    }

    private fun riff(f: RandomAccessFile, size: Long): Result {
        f.seek(0)
        if (f.readInt() != 0x52494646) return Result(Depth.STRUCTURE, "no AVI header", unreadable = true)
        val length = Integer.reverseBytes(f.readInt()).toLong() and 0xFFFFFFFFL
        return Result(Depth.STRUCTURE, if (length + 8 > size) "the video is cut off (truncated)" else null)
    }
}
