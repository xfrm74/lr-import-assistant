package cz.soukr.lria

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Kontrola poškozených souborů bez originálu na porovnání: zatím jen **nekomprimovaný Sony ARW**
 * (viz `docs/file-damage-check.md`; stejný postup má `tools/damage-check.py`). Soubory jen čte.
 *
 * Hledá hodnoty nad 14 bitů, souvislé nuly a úsek, který nesedí na okolní řádky stejné barvy, ale sedí po posunu
 * o násobek 1 KB. „Nic nenašla“ neznamená, že je soubor v pořádku: v hladké ploše posun poznat nejde.
 */
object DamageCheck {
    private const val SEG = 256                  // pixelů v úseku = 512 B
    private val SHIFTS = (1..8).flatMap { listOf(it * 512, -it * 512) }   // posuny o 1 až 8 KB
    private const val RATIO = 0.55f              // po posunu musí rozdíl klesnout aspoň na tenhle podíl
    private const val FLOOR = 3f                 // a původní rozdíl musí být aspoň tolikrát nad běžným šumem
    private const val ZERO_RUN = 64
    private const val MIN_RUN = 4                // na stejný posun musí sedět tolik úseků za sebou (ostrá hrana se netrefí)
    private const val PROBE = 96                 // o kolik pixelů vedle se zkouší, jestli posun sedí jen přesně
    private const val SHARP = 0.15f              // a o kolik násobků šumu tam musí sedět hůř
    private const val MAX_PIXELS = 150_000_000L

    private val LUT = FloatArray(65536) { sqrt(it.toFloat()) }   // po odmocnině je šum světel a stínů zhruba stejný

    open class Unsupported(message: String) : Exception(message)

    /** Soubor je vidět poškozený (ARW bez hlavičky TIFF); [message] popisuje jeho začátek. */
    class Damaged(message: String) : Unsupported(message)

    private const val HEADER = 0x002A4949        // „II*\0“

    /** Co je na začátku souboru a jestli hlavička neleží o kus dál (posun dat po 1 KB). */
    private fun describeStart(data: ByteBuffer): String {
        val head = minOf(data.limit(), 4096)
        val bytes = (0 until minOf(head, 16)).joinToString(" ") { "%02X".format(data.get(it).toInt() and 0xFF) }
        val zeros = (0 until head).count { data.get(it) == 0.toByte() }
        val at = (1024 until minOf(data.limit() - 8, 1 shl 20) step 512)
            .firstOrNull { data.getInt(it) == HEADER && data.getInt(it + 4) == 8 }
        return "starts with $bytes; ${if (head > 0) zeros * 100 / head else 0} % zeros in the first $head B; " +
            (at?.let { "a TIFF header found at byte $it (data shifted?)" } ?: "no TIFF header in the first 1 MB")
    }

    /** Senzorová data: [pixels] po řádcích šířky [width]; [start] = první pixel na hranici 512 B v souboru. */
    class Raw(val pixels: ShortArray, val width: Int, val start: Int)

    /** [length] = kolik pixelů od [pixel] nález zabírá (kvůli rámečku v náhledu). */
    data class Finding(val pixel: Int, val text: String, val length: Int = SEG) {
        fun describe(width: Int) = "row ${pixel / width}, column ${pixel % width}: $text"
    }

    class Analysis(val findings: List<Finding>, val noise: Float)

    fun load(file: File): Raw = RandomAccessFile(file, "r").use { f ->
        if (f.length() > Int.MAX_VALUE) throw Unsupported("not a RAW file")
        if (f.length() < 16) throw Damaged("only ${f.length()} B long")
        val data = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()).order(ByteOrder.LITTLE_ENDIAN)
        parse(data)
    }

    private fun parse(data: ByteBuffer): Raw {
        val size = data.limit().toLong()
        if (data.getInt(0) != HEADER) throw Damaged("no ARW header, ${Bytes.format(size)}; ${describeStart(data)}")
        val queue = ArrayDeque<Long>()
        queue.add(data.getInt(4).toLong() and 0xFFFFFFFFL)
        val seen = HashSet<Long>()
        while (queue.isNotEmpty() && seen.size < 64) {
            val at = queue.removeFirst()
            if (at < 8 || at > size - 2 || !seen.add(at)) continue
            val count = data.getShort(at.toInt()).toInt() and 0xFFFF
            if (at + 2 + count * 12L + 4 > size) continue
            val tags = HashMap<Int, LongArray>()
            for (i in 0 until count) {
                val e = (at + 2 + i * 12).toInt()
                val tag = data.getShort(e).toInt() and 0xFFFF
                val bytes = when (data.getShort(e + 2).toInt()) { 3 -> 2; 4 -> 4; else -> continue }
                val n = data.getInt(e + 4).toLong() and 0xFFFFFFFFL
                if (n < 1 || n > 1024) continue
                val where = if (bytes * n <= 4) (e + 8).toLong() else data.getInt(e + 8).toLong() and 0xFFFFFFFFL
                if (where + bytes * n > size) continue
                tags[tag] = LongArray(n.toInt()) {
                    if (bytes == 2) data.getShort((where + it * 2).toInt()).toLong() and 0xFFFF
                    else data.getInt((where + it * 4).toInt()).toLong() and 0xFFFFFFFFL
                }
            }
            tags[330]?.forEach { queue.add(it) }
            val next = data.getInt((at + 2 + count * 12).toInt()).toLong() and 0xFFFFFFFFL
            if (next != 0L) queue.add(next)
            if (tags[262]?.first() != 32803L) continue    // CFA = data ze senzoru

            val width = tags[256]?.first() ?: continue
            val height = tags[257]?.first() ?: continue
            if (tags[259]?.first() != 1L) throw Unsupported("compressed RAW")
            val offset = tags[273]?.singleOrNull()
            val length = tags[279]?.singleOrNull()
            if (offset == null || length == null) throw Unsupported("raw data in more than one strip")
            if (width < 64 || height < 8 || width * height > MAX_PIXELS || length != width * height * 2) {
                throw Unsupported("unexpected raw data length")
            }
            if (offset + length > size) throw Unsupported("file is shorter than its raw data (truncated)")
            val pixels = ShortArray((width * height).toInt())
            val view = data.duplicate()
            view.position(offset.toInt())
            view.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pixels)
            return Raw(pixels, width.toInt(), ((512 - offset % 512) % 512 / 2).toInt())
        }
        throw Unsupported("no sensor data found")
    }

    /** [noise] `null` = odhadne se z dat (u zkoušky se bere z celého souboru). [tick] smí vyhodit zrušení. */
    fun analyse(raw: Raw, noise: Float? = null, tick: () -> Unit = {}): Analysis {
        val p = raw.pixels
        val width = raw.width
        val findings = mutableListOf<Finding>()

        var over = 0
        var firstOver = -1
        var zeros = 0
        for (i in p.indices) {
            val v = p[i].toInt() and 0xFFFF
            if (v > 16383) { if (firstOver < 0) firstOver = i; over++ }
            if (v == 0) zeros++ else {
                if (zeros >= ZERO_RUN) findings += Finding(i - zeros, "$zeros zero pixels in a row", zeros)
                zeros = 0
            }
        }
        if (zeros >= ZERO_RUN) findings += Finding(p.size - zeros, "$zeros zero pixels in a row", zeros)
        if (over > 0) findings += Finding(firstOver, "$over values above 14 bits")

        val segments = ((p.size - raw.start) / SEG).coerceAtLeast(0)
        /** Průměrný rozdíl úseku proti datům posunutým o [delta] pixelů; `NaN`, když sahají mimo obraz. */
        fun mismatch(segment: Int, delta: Int): Float {
            val from = raw.start + segment * SEG
            if (from + delta < 0 || from + SEG + delta > p.size) return Float.NaN
            var sum = 0f
            for (i in from until from + SEG) sum += abs(LUT[p[i].toInt() and 0xFFFF] - LUT[p[i + delta].toInt() and 0xFFFF])
            return sum / SEG
        }

        // Stejná barva senzoru je o dva řádky výš a níž.
        val refs = intArrayOf(-2 * width, 2 * width)
        val local = refs.map { ref -> tick(); FloatArray(segments) { mismatch(it, ref) } }
        val level = noise ?: local[0].filter { !it.isNaN() }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }

        val matches = HashMap<Int, HashMap<Int, Float>>()    // posun → úsek → podíl rozdílu po posunu
        refs.forEachIndexed { r, ref ->
            val here = local[r]
            val suspects = (0 until segments).filter { here[it] > FLOOR * level }
            for (k in SHIFTS) {
                tick()
                if (k + ref == 0) continue    // u úzkého obrazu by se úsek porovnával sám se sebou
                for (s in suspects) {
                    val shifted = mismatch(s, k + ref)
                    val before = here[s]
                    if (!(shifted < RATIO * before && before - shifted > (FLOOR - 1) * level)) continue
                    // Skutečný posun sedí jen přesně; hrana nebo linka (futra, dveře) sedí i o kousek vedle.
                    fun near(delta: Int) = mismatch(s, delta).let { if (it.isNaN()) Float.MAX_VALUE else it }
                    if (minOf(near(k + ref - PROBE), near(k + ref + PROBE)) - shifted <= SHARP * level) continue
                    matches.getOrPut(k) { HashMap() }.merge(s, shifted / before) { a, b -> minOf(a, b) }
                }
            }
        }
        val shifts = HashMap<Int, Pair<Float, Finding>>()    // první úsek série → nejlepší vysvětlení
        for ((k, found) in matches) {
            val sorted = found.keys.sorted()
            var first = 0
            for (i in 1..sorted.size) {
                if (i < sorted.size && sorted[i] == sorted[i - 1] + 1) continue
                val count = i - first
                if (count >= MIN_RUN) {
                    var sum = 0f
                    for (j in first until i) sum += found.getValue(sorted[j])
                    val score = sum / count
                    val head = sorted[first]
                    if (score < (shifts[head]?.first ?: Float.MAX_VALUE)) {
                        shifts[head] = score to Finding(raw.start + head * SEG, "${count * SEG * 2} B look shifted by ${"%+d".format(k * 2)} B", count * SEG)
                    }
                }
                first = i
            }
        }
        findings += shifts.toSortedMap().values.map { it.second }
        return Analysis(findings, level)
    }

    // ---------------------------------------------------------------- zkouška na uměle poškozených kopiích

    enum class Damage(val label: String, val pixels: Int) {
        SHIFT_64K("64 KB shifted by 1 KB", 32768),
        SHIFT_2K("2 KB shifted by 1 KB", 1024),
        FOREIGN("1023 B of random data", 512),
        ZEROS("4 KB of zeros", 2048),
    }

    /** Poškozená kopie okolí náhodného místa; soubor ani [raw] se nemění. */
    class Sample(val raw: Raw, val at: Int, val length: Int)

    fun damage(raw: Raw, kind: Damage, random: Random): Sample {
        val p = raw.pixels
        val w = raw.width
        val length = kind.pixels
        // Vadný blok ze čtečky začíná na hranici 512 B v souboru.
        val at = raw.start + random.nextInt(16, (p.size - length - 8192) / SEG) * SEG
        val first = (at / w - 8).coerceAtLeast(0) / 2 * 2
        val last = minOf(p.size / w, (at + length) / w + 10)
        val part = p.copyOfRange(first * w, last * w)
        val a = at - first * w
        when (kind) {
            Damage.SHIFT_64K, Damage.SHIFT_2K -> {
                val k = if (random.nextBoolean()) 512 else -512
                val source = if (at + k >= 0 && at + k <= p.size - length) at + k else at - k
                p.copyInto(part, a, source, source + length)
            }
            Damage.FOREIGN -> for (i in a until a + length) part[i] = random.nextInt(65536).toShort()
            Damage.ZEROS -> part.fill(0, a, a + length)
        }
        val start = Math.floorMod(raw.start - first * w, SEG)
        return Sample(Raw(part, w, start), a, length)
    }

    /** Je nález u místa umělého poškození? */
    fun caught(sample: Sample, noise: Float): Boolean {
        val margin = 4 * sample.raw.width
        return analyse(sample.raw, noise).findings.any { it.pixel >= sample.at - margin && it.pixel < sample.at + sample.length + margin }
    }
}
