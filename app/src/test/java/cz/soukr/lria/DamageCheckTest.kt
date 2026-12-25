package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlin.random.Random

class DamageCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val w = 2048
    private val h = 600

    /** Umělý senzorový obraz: přechody, šikmá struktura, šum a jiný jas každé barvy. */
    private fun pixels(seed: Int = 1): ShortArray {
        val r = Random(seed)
        return ShortArray(w * h) {
            val x = it % w
            val y = it / w
            val gain = if (y % 2 == 0) (if (x % 2 == 0) 0.5 else 1.0) else (if (x % 2 == 0) 1.0 else 0.7)
            val scene = 4000 + 2500 * sin(x / 97.0 + y / 41.0) + 1500 * sin(x / 13.0 - y / 29.0)
            (512 + gain * scene + r.nextInt(-40, 41)).toInt().toShort()
        }
    }

    private fun arw(name: String, pixels: ShortArray, compression: Int = 1): File {
        val tags = listOf(256 to w, 257 to h, 258 to 14, 259 to compression, 262 to 32803, 273 to 0, 279 to w * h * 2)
        val offset = 8 + 2 + tags.size * 12 + 4 + 100
        val b = ByteBuffer.allocate(offset + pixels.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x002A4949).putInt(8).putShort(tags.size.toShort())
        for ((tag, value) in tags) b.putShort(tag.toShort()).putShort(4).putInt(1).putInt(if (tag == 273) offset else value)
        b.position(offset)
        b.asShortBuffer().put(pixels)
        return tmp.newFile(name).apply { writeBytes(b.array()) }
    }

    @Test fun readsSensorDataAndItsAlignment() {
        val p = pixels()
        val raw = DamageCheck.load(arw("a.arw", p))
        assertEquals(w, raw.width)
        assertTrue(raw.pixels.contentEquals(p))
        assertEquals(157, raw.start)    // data začínají na 198. bajtu
    }

    @Test fun saysItCannotCheckCompressedOrTruncatedFiles() {
        assertThrows(DamageCheck.Unsupported::class.java) { DamageCheck.load(arw("c.arw", pixels(), compression = 32767)) }
        val cut = arw("t.arw", pixels())
        cut.writeBytes(cut.readBytes().copyOf(100_000))
        assertThrows(DamageCheck.Unsupported::class.java) { DamageCheck.load(cut) }
    }

    /** ARW bez hlavičky je poškozený, ne „nelze zkontrolovat“. */
    @Test fun missingHeaderIsSuspicious() {
        val good = arw("s.arw", pixels()).readBytes()
        val shifted = tmp.newFile("shifted.arw").apply { writeBytes(ByteArray(1024) { 7 } + good) }
        val result = DamageReport.check(listOf(shifted))
        assertTrue(result.text, result.text.startsWith("Suspicious: 1 · No damage found: 0 · Cannot check: 0"))
        assertTrue(result.text, "a TIFF header found at byte 1024" in result.text)
    }

    @Test fun healthyImagesHaveNoFindings() {
        for (seed in 1..3) {
            val found = DamageCheck.analyse(DamageCheck.load(arw("h$seed.arw", pixels(seed)))).findings
            assertEquals(emptyList<DamageCheck.Finding>(), found)
        }
    }

    /** Tenké šikmé linky (spára u dveří): řádek nesedí na sousední, ale po posunu ano. */
    @Test fun tiltedThinLinesAreNotDamage() {
        for (slope in listOf(0.001, 0.0035, 0.01, 0.025)) {
            val r = Random(3)
            val p = ShortArray(w * h) {
                val x = it % w
                val y = it / w
                val gain = if (y % 2 == 0) (if (x % 2 == 0) 0.5 else 1.0) else (if (x % 2 == 0) 1.0 else 0.7)
                var scene = 4000 + 800 * sin(x / 311.0 + y / 173.0)
                for (r0 in listOf(100, 300, 450)) if (y > r0 + slope * x && y < r0 + 6 + slope * x) scene -= 2800
                (512 + gain * scene + r.nextInt(-40, 41)).toInt().toShort()
            }
            val found = DamageCheck.analyse(DamageCheck.Raw(p, w, 157)).findings
            assertEquals("slope $slope", emptyList<DamageCheck.Finding>(), found)
        }
    }

    @Test fun catchesArtificialDamage() {
        val raw = DamageCheck.load(arw("d.arw", pixels()))
        val noise = DamageCheck.analyse(raw).noise
        val random = Random(7)
        for (kind in DamageCheck.Damage.entries) {
            val caught = (1..10).count { DamageCheck.caught(DamageCheck.damage(raw, kind, random), noise) }
            assertTrue("$kind: $caught of 10", caught >= 8)
        }
        assertTrue(raw.pixels.contentEquals(pixels()))
    }

    @Test fun reportNeverCallsAFileOk() {
        val good = arw("g.arw", pixels())
        val bad = arw("z.arw", pixels().also { it.fill(0, 400_000, 402_048) })
        val originals = originalNames(listOf(VerifyEntry("DCIM/100MSDCF/DSC00443.ARW", "z.arw", 1, 0, null)))
        val result = DamageReport.check(listOf(good, bad), originals = originals)
        val text = result.text
        val suspect = result.suspects.single()
        for (picture in listOf(suspect.overview!!, suspect.detail!!)) {
            assertEquals(picture.width * picture.height, picture.argb.size)
            assertTrue("no red box", 0xFFFF2020.toInt() in picture.argb)
        }
        assertTrue(text, "z.arw (was DSC00443.ARW)" in text)
        assertTrue(text, text.startsWith("Suspicious: 1 · No damage found: 1 · Cannot check: 0"))
        assertTrue(text, "z.arw" in text && "zero pixels" in text)
        assertTrue(text, "OK" !in text)
    }
}
