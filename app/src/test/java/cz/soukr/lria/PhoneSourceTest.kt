package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime

class PhoneSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String, size: Int = 3) =
        java.io.File(tmp.root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(size)) }

    @Test fun scansCameraFoldersAndSkipsHiddenAndScreenshots() {
        file("DCIM/Camera/20261210_101500.jpg")
        file("DCIM/Camera/20261210_101501.mp4")
        file("DCIM/Camera/20261210_101502.dng")
        file("DCIM/Camera/.trashed-1766-20261210_101503.jpg")
        file("DCIM/Camera/notes.txt")
        file("DCIM/Screenshots/shot.jpg")
        file("DCIM/.thumbnails/t.jpg")
        file("DCIM/loose.heic")
        val found = PhoneSource.scan(java.io.File(tmp.root, "DCIM")).map { it.relativePath }
        assertEquals(
            listOf(
                "DCIM/loose.heic",
                "DCIM/Camera/20261210_101500.jpg",
                "DCIM/Camera/20261210_101501.mp4",
                "DCIM/Camera/20261210_101502.dng",
            ).sorted(),
            found.sorted(),
        )
    }

    @Test fun missingDcimGivesEmptyList() {
        assertTrue(PhoneSource.scan(java.io.File(tmp.root, "DCIM")).isEmpty())
    }

    @Test fun modelIsSetEvenWhenFileHasNone() {
        val f = SourceFile("DCIM/Camera/a.mp4", 1, 0, LocalFileSource(file("DCIM/Camera/a.mp4")))
        val m = Metadata(LocalDateTime.of(2026, 12, 10, 10, 0), TimeSource.CONTAINER, null)
        assertEquals("SM-S948B", PhoneSource.withModel(mapOf(f to m), "SM-S948B").getValue(f).model)
    }

    @Test fun rangeIsInclusiveOnBothEnds() {
        val a = SourceFile("DCIM/Camera/a.jpg", 1, 0, LocalFileSource(file("DCIM/Camera/a.jpg")))
        val b = SourceFile("DCIM/Camera/b.jpg", 1, 0, LocalFileSource(file("DCIM/Camera/b.jpg")))
        val c = SourceFile("DCIM/Camera/c.jpg", 1, 0, LocalFileSource(file("DCIM/Camera/c.jpg")))
        fun meta(h: Int, min: Int) = Metadata(LocalDateTime.of(2026, 12, 10, h, min), TimeSource.EXIF, "x")
        val metas = mapOf(a to meta(9, 59), b to meta(10, 0), c to meta(11, 0))
        val from = LocalDateTime.of(2026, 12, 10, 10, 0)
        val to = LocalDateTime.of(2026, 12, 10, 11, 0)
        assertEquals(listOf(b, c), PhoneSource.inRange(metas, from, to))
        assertEquals(listOf(a, b, c), PhoneSource.inRange(metas, null, null))
        assertEquals(listOf(a), PhoneSource.inRange(metas, null, from.minusSeconds(1)))
    }

    @Test fun betweenTreatsUnknownTimeAsInside() {
        assertTrue(RangeFilter.between(LocalDateTime.of(2026, 1, 1, 0, 0), null, null))
        assertFalse(RangeFilter.between(LocalDateTime.of(2026, 1, 2, 0, 0), null, LocalDateTime.of(2026, 1, 1, 0, 0)))
    }
}
