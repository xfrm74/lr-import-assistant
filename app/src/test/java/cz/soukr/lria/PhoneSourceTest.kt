package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class PhoneSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String) = File(tmp.root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(3)) }

    @Test fun supportedExtensionsIgnoreCase() {
        assertTrue(PhoneSource.isSupported("IMG.JPG"))
        assertTrue(PhoneSource.isSupported("a.dng"))
        assertFalse(PhoneSource.isSupported("shot.png"))
        assertFalse(PhoneSource.isSupported("noext"))
    }

    @Test fun relativePathIsRelativeToRoot() {
        val f = file("DCIM/Camera/a.jpg")
        assertEquals("DCIM/Camera/a.jpg", PhoneSource.relativePath(tmp.root, f))
    }

    @Test fun relativePathRejectsFilesOutsideRootAndSimilarPrefix() {
        val root = File(tmp.root, "storage").apply { mkdirs() }
        val other = File(tmp.root, "storage2/a.jpg").apply { parentFile.mkdirs(); writeBytes(ByteArray(1)) }
        assertNull(PhoneSource.relativePath(root, other))
        assertNull(PhoneSource.relativePath(root, root))
    }

    @Test fun companionsAreSameNameOtherFormat() {
        val jpg = file("DCIM/Camera/20261210_101500.jpg")
        file("DCIM/Camera/20261210_101500.dng")
        file("DCIM/Camera/20261210_101501.jpg")
        file("DCIM/Camera/20261210_101500.xmp")
        file("DCIM/Camera/.20261210_101500.mp4")
        assertEquals(listOf("20261210_101500.dng"), PhoneSource.companions(jpg).map { it.name })
    }

    @Test fun modelIsSetEvenWhenFileHasNone() {
        val f = SourceFile("DCIM/Camera/a.mp4", 1, 0, LocalFileSource(file("DCIM/Camera/a.mp4")))
        val m = Metadata(LocalDateTime.of(2026, 12, 10, 10, 0), TimeSource.CONTAINER, null)
        assertEquals("SM-S948B", PhoneSource.withModel(mapOf(f to m), "SM-S948B").getValue(f).model)
    }
}
