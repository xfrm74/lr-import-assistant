package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CardNameFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun root() = FileNode(tmp.root)

    @Test fun readsNameFromHiddenFileInCardRoot() {
        File(tmp.root, ".imagetank-name").writeText("  D750 card 1\n")
        assertEquals("D750 card 1", CardNameFile.read(root()))
    }

    @Test fun missingOrEmptyFileMeansNoName() {
        assertNull(CardNameFile.read(root()))
        File(tmp.root, ".imagetank-name").writeText("   \n")
        assertNull(CardNameFile.read(root()))
    }

    @Test fun nameFileDoesNotDisturbCameraCardDetection() {
        File(tmp.root, ".imagetank-name").writeText("X")
        File(tmp.root, "DCIM/100_FUJI").mkdirs()
        File(tmp.root, "DCIM/100_FUJI/DSCF0001.JPG").writeText("x")
        val scan = CardScanner.scan(root())!!
        assertEquals(listOf("DCIM/100_FUJI/DSCF0001.JPG"), scan.files.map { it.relativePath })
    }

    @Test fun cardLabelCombinesNameAndUuid() {
        assertEquals("D750 · 5B2E-A632", Fmt.cardLabel("D750", "5B2E-A632"))
        assertEquals("5B2E-A632", Fmt.cardLabel("  ", "5B2E-A632"))
        assertEquals("5B2E-A632", Fmt.cardLabel(null, "5B2E-A632"))
    }
}
