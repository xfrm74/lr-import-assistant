package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import kotlin.random.Random

class FileCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun jpg(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()

    private fun check(name: String, bytes: ByteArray) = FileCheck.check(tmp.newFile(name).apply { writeBytes(bytes) })

    @Test fun healthyJpegsHaveNoProblem() {
        for (name in listOf("check420.jpg", "check444.jpg", "checkrst.jpg", "checkgray.jpg")) {
            val r = check(name, jpg(name))
            assertNull(name, r.problem)
            assertEquals(name, FileCheck.Depth.FULL, r.depth)
        }
        assertEquals(FileCheck.Depth.STRUCTURE, check("p.jpg", jpg("checkprog.jpg")).depth)
    }

    @Test fun truncatedAndDamagedJpegsAreFound() {
        val good = jpg("check420.jpg")
        assertNotNull(check("cut.jpg", good.copyOf(good.size * 2 / 3)).problem)
        assertTrue(check("head.jpg", ByteArray(8192) + good).unreadable)
        val random = Random(5)
        var caught = 0
        repeat(20) { i ->
            val bad = good.copyOf()
            val at = good.size / 3 + random.nextInt(good.size / 3)
            for (k in at until at + 512) bad[k] = 0
            if (check("z$i.jpg", bad).problem != null) caught++
        }
        assertTrue("$caught of 20", caught >= 16)
    }

    private fun box(type: String, length: Int) =
        ByteBuffer.allocate(length).putInt(length).put(type.toByteArray()).array()

    @Test fun videoMustBeComplete() {
        val video = box("ftyp", 24) + box("mdat", 4000) + box("moov", 500)
        assertNull(check("v.mp4", video).problem)
        assertNotNull(check("cut.mp4", video.copyOf(3000)).problem)
    }

    @Test fun rawOfOtherCamerasNeedsAValidHeader() {
        assertTrue(check("x.nef", ByteArray(10_000) { 7 }).unreadable)
        assertTrue(check("x.raf", ByteArray(10_000) { 7 }).unreadable)
    }
}
