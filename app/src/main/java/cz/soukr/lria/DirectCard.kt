package cz.soukr.lria

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException

/** Jedno otevření čtečky: disk s kartou a způsob, jak spojení zavřít. */
class CardLink(val disk: ScsiDisk, val close: (giveBackToAndroid: Boolean) -> Unit)

/**
 * Karta čtená přímo přes USB, která přežije výpadek spojení: čtečku znovu otevře, ověří, že je v ní táž karta,
 * a zopakuje jen nedokončené čtení. Kdo čte soubor, pozná nanejvýš pauzu a pokračuje od stejného místa.
 */
class DirectCard(
    private val serial: String,
    private val connect: () -> CardLink,
    private val log: (String) -> Unit = {},
    /** Volá se během čekání na čtečku s dobou od výpadku. */
    private val waiting: (millis: Long) -> Unit = {},
    /** Čtení po výpadku zase jede. */
    private val restored: () -> Unit = {},
    /** Vyhodí [CancellationException] nebo vrátí `true`, když se na čtečku už čekat nemá. */
    private val giveUp: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : BlockDevice {
    private var link: CardLink? = null
    private var attentions = 0

    /** Čtečka se nevrátila; všechna další čtení hned selžou. */
    @Volatile var dead = false
        private set
    var recoveries = 0
        private set
    var bytesRead = 0L
        private set

    override var blockSize = 512
        private set
    override var blockCount = 0L
        private set

    private lateinit var fs: CardFs
    private val listings = HashMap<String, Map<String, CardEntry>>()

    /** První otevření; když se nepovede, vyhodí výjimku a nečeká. */
    @Synchronized
    fun open() {
        open(connect())
        fs = CardFs.open(this)
    }

    private fun open(candidate: CardLink): CardLink {
        try {
            val found = CardFs.open(candidate.disk).serial
            if (found != serial) throw IOException("a different card in the reader: $found instead of $serial")
        } catch (e: Exception) {
            candidate.close(false)
            throw e
        }
        blockSize = candidate.disk.blockSize
        blockCount = candidate.disk.blockCount
        attentions = candidate.disk.attentions
        link = candidate
        return candidate
    }

    @Synchronized
    override fun read(lba: Long, count: Int, dst: ByteArray, offset: Int) {
        var lostAt = -1L
        var failedReads = 0
        var failures = 0
        while (true) {
            if (dead) throw IOException(GONE)
            if (giveUp() && link == null) {
                dead = true
                throw IOException(GONE)
            }
            var reading = false
            try {
                val current = link ?: open(connect())
                reading = true
                current.disk.read(lba, count, dst, offset)
                // Čtečka ohlásila možnou výměnu karty: data platí, jen když je to pořád táž karta.
                if (current.disk.attentions != attentions) {
                    val found = CardFs.open(current.disk).serial
                    if (found != serial) throw IOException("the card changed: $serial -> $found")
                    attentions = current.disk.attentions
                }
                if (lostAt >= 0) {
                    recoveries++
                    log("reading again after ${(clock() - lostAt) / 1000} s")
                    restored()
                }
                bytesRead += count.toLong() * blockSize
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Vadný sektor nebo odmítnutý příkaz: nové otevření nepomůže.
                if (e is ScsiException && (e.senseKey == MEDIUM_ERROR || e.senseKey == ILLEGAL_REQUEST)) throw e
                if (reading && ++failedReads > MAX_FAILED_READS) throw e
                drop()
                // Proč se nedaří ani znovu otevřít; ne pokaždé, ať to nezaplní osu.
                if (++failures % 5 == 0) log("still failing, attempt $failures: ${CardProbe.causeChain(e)}")
                if (lostAt < 0) {
                    lostAt = clock()
                    log("reading failed at block $lba: ${CardProbe.causeChain(e)}, reopening the reader")
                }
                val lost = clock() - lostAt
                if (lost > WAIT_MS) {
                    dead = true
                    log("the card did not return, giving up: ${CardProbe.causeChain(e)}")
                    throw IOException(GONE, e)
                }
                waiting(lost)
                pause(RETRY_MS)
            }
        }
    }

    private fun drop() {
        link?.close?.invoke(false)
        link = null
    }

    /** Zavře čtečku; vrací `true`, když se vrátila Androidu (byla otevřená). */
    @Synchronized
    fun close(): Boolean {
        val current = link ?: return false
        link = null
        current.close(true)
        return true
    }

    /** Soubor na cestě `DCIM/100_FUJI/X.RAF`, nebo `null`, když na kartě není. */
    @Synchronized
    fun find(path: String): CardEntry? {
        var entry = fs.root
        var walked = ""
        for (name in path.split('/').filter { it.isNotEmpty() }) {
            if (!entry.isDirectory) return null
            val children = listings.getOrPut(walked) { fs.list(entry).associateBy { it.name } }
            entry = children[name] ?: children.values.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
            walked = "$walked/$name"
        }
        return entry
    }

    fun source(entry: CardEntry): FileSource = object : RereadSource {
        override fun openStream(): InputStream = object : InputStream() {
            private var at = 0L

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 1) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                return readFile(entry, at, b, off, len).also { if (it > 0) at += it }
            }

            override fun skip(n: Long): Long {
                val skipped = n.coerceIn(0, entry.size - at)
                at += skipped
                return skipped
            }
        }

        override fun openReader(): RandomReader = object : CachedReader() {
            override val length = entry.size
            override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int) =
                readFile(entry, position, dst, offset, length)
        }
    }

    @Synchronized
    private fun readFile(entry: CardEntry, position: Long, dst: ByteArray, offset: Int, length: Int): Int =
        fs.read(entry, position, dst, offset, length)

    companion object {
        /** Některý import právě drží čtečku. */
        @Volatile var active = false

        private const val GONE = "the card is no longer available (removed, or the reader lost contact)"
        private const val WAIT_MS = 300_000L
        private const val RETRY_MS = 2_000L
        private const val MAX_FAILED_READS = 5
        private const val MEDIUM_ERROR = 3
        private const val ILLEGAL_REQUEST = 5
    }
}
