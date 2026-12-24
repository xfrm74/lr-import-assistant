package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CardScannerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun touch(path: String) {
        val f = File(tmp.root, path)
        f.parentFile.mkdirs()
        f.writeText("x")
    }

    @Test fun phoneCardWithoutCameraDirIsNotCamera() {
        touch("DCIM/Camera/IMG_1.jpg")
        assertNull(CardScanner.scan(FileNode(tmp.root)))
    }

    @Test fun emptyCardIsNotCamera() {
        assertNull(CardScanner.scan(FileNode(tmp.root)))
    }

    @Test fun fujiCardListsRawAndJpgAndVideo() {
        touch("DCIM/100_FUJI/DSCF5086.RAF")
        touch("DCIM/100_FUJI/DSCF5086.JPG")
        touch("DCIM/100_FUJI/DSCF5087.MOV")
        touch("DCIM/100_FUJI/._DSCF5086.RAF")
        touch("DCIM/100_FUJI/Thumbs.db")
        val scan = CardScanner.scan(FileNode(tmp.root))!!
        assertEquals(
            listOf(
                "DCIM/100_FUJI/DSCF5086.JPG",
                "DCIM/100_FUJI/DSCF5086.RAF",
                "DCIM/100_FUJI/DSCF5087.MOV",
            ),
            scan.files.map { it.relativePath },
        )
    }

    @Test fun nikonAndCanonDirsMatch() {
        touch("DCIM/100NCD90/DSC_0001.NEF")
        touch("DCIM/100CANON/IMG_0001.CR2")
        assertEquals(2, CardScanner.scan(FileNode(tmp.root))!!.files.size)
    }

    @Test fun sonyClipsOutsideDcimAreIncluded() {
        touch("DCIM/100MSDCF/DSC01234.ARW")
        touch("PRIVATE/M4ROOT/CLIP/C0001.MP4")
        touch("PRIVATE/M4ROOT/CLIP/C0001M01.XML")
        val paths = CardScanner.scan(FileNode(tmp.root))!!.files.map { it.relativePath }
        assertEquals(
            listOf("DCIM/100MSDCF/DSC01234.ARW", "PRIVATE/M4ROOT/CLIP/C0001.MP4"),
            paths,
        )
    }

    @Test fun sonyVideoOnlyCardIsCamera() {
        touch("PRIVATE/M4ROOT/CLIP/C0001.MP4")
        assertEquals(1, CardScanner.scan(FileNode(tmp.root))!!.files.size)
    }

    @Test fun sonySidecarXmlIsAttachedToItsClip() {
        touch("PRIVATE/M4ROOT/CLIP/C0001.MP4")
        touch("PRIVATE/M4ROOT/CLIP/C0001M01.XML")
        touch("PRIVATE/M4ROOT/CLIP/C0002.MP4")
        val files = CardScanner.scan(FileNode(tmp.root))!!.files
        assertEquals(listOf(true, false), files.map { it.sidecar != null })
    }

    @Test fun unsupportedMediaIsReportedAndCompanionsAreNot() {
        touch("DCIM/100MSDCF/DSC1.ARW")
        touch("DCIM/100MSDCF/DSC1.HIF")
        touch("DCIM/100MSDCF/DSC1.XMP")
        touch("DCIM/Camera/IMG_1.jpg")
        touch("DCIM/CANONMSC/M0100.CTG")
        touch("PRIVATE/AVCHD/BDMV/STREAM/00001.MTS")
        touch("PRIVATE/M4ROOT/CLIP/C0001M01.XML")
        val scan = CardScanner.scan(FileNode(tmp.root))!!
        assertEquals(1, scan.files.size)
        assertEquals(listOf("DCIM/100MSDCF/DSC1.HIF", "DCIM/Camera/IMG_1.jpg", "PRIVATE/AVCHD/BDMV/STREAM/00001.MTS"), scan.ignored)
        assertEquals("HIF, JPG, MTS", scan.ignoredKinds)
    }
}
