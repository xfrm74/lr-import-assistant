package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CardProbeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String, size: Int) =
        File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)) }

    @Test fun picksVideoBehindFullPhotoFolder() {
        repeat(400) { file("DCIM/100MSDCF/$it.ARW", 5_000) }
        file("PRIVATE/M4ROOT/CLIP/C0001.MP4", 50_000)
        file("AVF_INFO/AVIN0001.INP", 10_000)
        assertEquals("C0001.MP4", CardProbe.largestFile(FileNode(tmp.root))?.name)
    }

    @Test fun nothingReadable() {
        file("DCIM/tiny.txt", 10)
        assertNull(CardProbe.largestFile(FileNode(tmp.root)))
    }
}
