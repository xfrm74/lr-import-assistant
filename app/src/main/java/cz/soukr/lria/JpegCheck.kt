package cz.soukr.lria

/**
 * Průchod obrazovými daty baseline JPEG: rozkódují se všechny bloky (jen Huffmanovy kódy, obraz se nepočítá).
 * Poškozená data se obvykle projeví neplatným kódem, špatným počtem bloků nebo chybějícím koncem. Ne každé poškození:
 * proud se může chytit znovu.
 */
object JpegCheck {
    /** [full] = prošla se obrazová data; jinak jen stavba souboru (progresivní apod.). [problem] `null` = nic nenalezeno. */
    class Result(val full: Boolean, val problem: String?)

    private class Huffman(counts: IntArray, symbols: IntArray) {
        /** Dalších 16 bitů → délka kódu (horní byte) a symbol; 0 = neplatný kód. */
        val table = IntArray(65536)

        init {
            var code = 0
            var k = 0
            for (length in 1..16) {
                repeat(counts[length - 1]) {
                    val from = code shl (16 - length)
                    if (from + (1 shl (16 - length)) <= table.size) table.fill((length shl 8) or symbols[k], from, from + (1 shl (16 - length)))
                    code++; k++
                }
                code = code shl 1
            }
        }
    }

    private class Broken(message: String) : Exception(message)

    private class Component(val id: Int, val h: Int, val v: Int) {
        var dc = 0
        var ac = 0
    }

    private class Bits(val data: ByteArray, var at: Int) {
        private var buffer = 0L
        private var count = 0
        private var padded = 0

        private fun fill() {
            while (count <= 48) {
                var b = 0xFF
                if (at < data.size && (data[at] != 0xFF.toByte() || (at + 1 < data.size && data[at + 1] == 0.toByte()))) {
                    b = data[at].toInt() and 0xFF
                    at += if (b == 0xFF) 2 else 1
                } else padded += 8      // značka nebo konec: dál jen výplň
                buffer = (buffer shl 8) or b.toLong()
                count += 8
            }
        }

        fun peek16(): Int { fill(); return ((buffer ushr (count - 16)) and 0xFFFF).toInt() }

        fun skip(n: Int) {
            fill()
            count -= n
            if (count < padded) throw Broken("image data ends too early")
        }

        /** Na konci úseku: celé nepřečtené bajty dat (mimo doplnění posledního bajtu). */
        fun leftover(): Int = (count - padded) / 8

        fun reset() { buffer = 0; count = 0; padded = 0 }
    }

    fun check(data: ByteArray): Result = try {
        walk(data)
    } catch (e: Broken) {
        Result(true, e.message)
    } catch (e: IndexOutOfBoundsException) {
        Result(false, "the file ends inside its header")
    }

    private fun u8(d: ByteArray, at: Int) = d[at].toInt() and 0xFF
    private fun u16(d: ByteArray, at: Int) = (u8(d, at) shl 8) or u8(d, at + 1)

    private fun walk(d: ByteArray): Result {
        if (d.size < 4 || u8(d, 0) != 0xFF || u8(d, 1) != 0xD8) return Result(false, "no JPEG header")
        val dc = arrayOfNulls<Huffman>(4)
        val ac = arrayOfNulls<Huffman>(4)
        var components = emptyList<Component>()
        var width = 0
        var height = 0
        var baseline = false
        var restart = 0
        var at = 2
        while (at + 4 <= d.size) {
            if (u8(d, at) != 0xFF) return Result(false, "broken header at byte $at")
            val marker = u8(d, at + 1)
            if (marker == 0xFF) { at++; continue }
            val length = u16(d, at + 2)
            if (length < 2 || at + 2 + length > d.size) return Result(false, "broken header at byte $at")
            val body = at + 4
            when (marker) {
                0xC4 -> {
                    var p = body
                    while (p < at + 2 + length) {
                        val kind = u8(d, p)
                        val counts = IntArray(16) { u8(d, p + 1 + it) }
                        val symbols = IntArray(counts.sum()) { u8(d, p + 17 + it) }
                        (if (kind shr 4 == 0) dc else ac)[kind and 3] = Huffman(counts, symbols)
                        p += 17 + symbols.size
                    }
                }
                0xDD -> restart = u16(d, body)
                in 0xC0..0xCF -> if (marker != 0xC8 && marker != 0xCC) {
                    baseline = marker == 0xC0 || marker == 0xC1
                    height = u16(d, body + 1)
                    width = u16(d, body + 3)
                    components = List(u8(d, body + 5)) { Component(u8(d, body + 6 + it * 3), u8(d, body + 7 + it * 3) shr 4, u8(d, body + 7 + it * 3) and 15) }
                }
                0xDA -> {
                    val n = u8(d, body)
                    val start = at + 2 + length
                    if (!baseline || n != components.size || width == 0 || height == 0 || components.any { it.h !in 1..4 || it.v !in 1..4 }) {
                        // Progresivní a jiné varianty: ověří se jen, že obraz má konec.
                        val ends = (start until d.size - 1).any { d[it] == 0xFF.toByte() && d[it + 1] == 0xD9.toByte() }
                        return Result(false, if (ends) null else "the end of the image is missing")
                    }
                    for (i in 0 until n) {
                        val c = components.first { it.id == u8(d, body + 1 + i * 2) }
                        c.dc = u8(d, body + 2 + i * 2) shr 4
                        c.ac = u8(d, body + 2 + i * 2) and 15
                    }
                    scan(d, start, components, width, height, restart, dc, ac)
                    return Result(true, null)
                }
            }
            at += 2 + length
        }
        return Result(false, "no image data")
    }

    private fun scan(
        d: ByteArray, start: Int, components: List<Component>, width: Int, height: Int, restart: Int,
        dc: Array<Huffman?>, ac: Array<Huffman?>,
    ) {
        val single = components.size == 1
        val hMax = if (single) 1 else components.maxOf { it.h }
        val vMax = if (single) 1 else components.maxOf { it.v }
        val mcus = ((width + 8 * hMax - 1) / (8 * hMax)).toLong() * ((height + 8 * vMax - 1) / (8 * vMax))
        val bits = Bits(d, start)
        var nextRestart = 0
        fun symbol(t: Huffman): Int {
            val e = t.table[bits.peek16()]
            if (e == 0) throw Broken("invalid code in the image data")
            bits.skip(e shr 8)
            return e and 0xFF
        }
        for (mcu in 0 until mcus) {
            if (restart > 0 && mcu > 0 && mcu % restart == 0L) {
                if (bits.leftover() > 0 || bits.at + 1 >= d.size || u8(d, bits.at) != 0xFF || u8(d, bits.at + 1) != 0xD0 + nextRestart) {
                    throw Broken("restart marker is missing or out of order")
                }
                bits.at += 2
                bits.reset()
                nextRestart = (nextRestart + 1) % 8
            }
            for (c in components) {
                val tdc = dc[c.dc and 3] ?: throw Broken("missing code table")
                val tac = ac[c.ac and 3] ?: throw Broken("missing code table")
                repeat(if (single) 1 else c.h * c.v) {
                    val size = symbol(tdc)
                    if (size > 11) throw Broken("impossible value in the image data")
                    bits.skip(size)
                    var k = 1
                    while (k < 64) {
                        val rs = symbol(tac)
                        val s = rs and 15
                        if (s == 0) {
                            if (rs != 0xF0) break
                            k += 16
                        } else {
                            k += rs shr 4
                            if (k > 63) throw Broken("impossible block in the image data")
                            bits.skip(s)
                            k++
                        }
                    }
                }
            }
        }
        // Po posledním bloku smí následovat jen značka (případně trocha výplně).
        var p = bits.at
        while (p + 1 < d.size && !(d[p] == 0xFF.toByte() && d[p + 1] != 0.toByte() && d[p + 1] != 0xFF.toByte())) p++
        if (p + 1 >= d.size) throw Broken("the end of the image is missing")
        if (bits.leftover() + (p - bits.at) > 64) throw Broken("extra data after the last block (the image is shifted)")
    }
}
