package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class ImportPlannerTest {
    private fun src(path: String) = SourceFile(path, 1, 0, LocalFileSource(File("/card/$path")))
    private val x100f = { _: String? -> "x100f" }

    @Test fun rawAndJpgShareTimestampFromRaw() {
        val raw = src("DCIM/100_FUJI/DSCF5086.RAF")
        val jpg = src("DCIM/100_FUJI/DSCF5086.JPG")
        val plan = ImportPlanner.plan(listOf(jpg, raw), x100f) { f ->
            if (f == raw) Metadata(LocalDateTime.of(2019, 8, 27, 15, 30, 12), TimeSource.EXIF, "X100F")
            else Metadata(LocalDateTime.of(2019, 8, 27, 15, 30, 13), TimeSource.EXIF, "X100F")
        }
        assertEquals(
            listOf(
                "2019/2019-08-27/20190827_153012_5086_x100f.jpg",
                "2019/2019-08-27/20190827_153012_5086_x100f.raf",
            ),
            plan.map { it.destRelative },
        )
    }

    @Test fun pairPrefersRealTimeOverMtime() {
        val raw = src("DCIM/100_FUJI/DSCF0001.RAF")
        val jpg = src("DCIM/100_FUJI/DSCF0001.JPG")
        val plan = ImportPlanner.plan(listOf(raw, jpg), { "x" }) { f ->
            if (f == raw) Metadata(LocalDateTime.of(2020, 1, 1, 0, 0), TimeSource.MTIME, null)
            else Metadata(LocalDateTime.of(2019, 5, 5, 5, 5, 5), TimeSource.EXIF, null)
        }
        assertEquals(setOf("2019/2019-05-05/20190505_050505_0001_x.raf",
            "2019/2019-05-05/20190505_050505_0001_x.jpg"), plan.map { it.destRelative }.toSet())
    }

    @Test fun burstFramesStayDistinct() {
        val t = LocalDateTime.of(2020, 1, 1, 12, 0, 0)
        val plan = ImportPlanner.plan(
            listOf(src("DCIM/100_FUJI/DSCF0001.JPG"), src("DCIM/100_FUJI/DSCF0002.JPG")), x100f,
        ) { Metadata(t, TimeSource.EXIF, null) }
        assertEquals(2, plan.map { it.destRelative }.toSet().size)
    }

    @Test fun slugIsChosenPerModelOnMixedCard() {
        val t = LocalDateTime.of(2026, 9, 1, 10, 0, 0)
        val sony = src("DCIM/751ND750/DSC00391.ARW")
        val nikon = src("DCIM/751ND750/_DSC0261.NEF")
        val store = SlugStore(MemoryStore())
        val plan = ImportPlanner.plan(listOf(sony, nikon), store::slugFor) { f ->
            Metadata(t, TimeSource.EXIF, if (f == sony) "ILCE-7CM2" else "NIKON D750")
        }
        assertEquals(
            listOf(
                "2026/2026-09-01/20260901_100000_0391_a7c.arw",
                "2026/2026-09-01/20260901_100000_0261_d750.nef",
            ),
            plan.map { it.destRelative },
        )
    }

    @Test fun unknownModelHasNoDestinationAndReason() {
        val plan = ImportPlanner.plan(listOf(src("DCIM/100X/IMG_0001.JPG")), { null }) {
            Metadata(LocalDateTime.of(2020, 1, 1, 0, 0), TimeSource.EXIF, "Foo Cam")
        }
        assertNull(plan.single().destRelative)
        assertTrue(plan.single().problem!!.contains("Foo Cam"))
    }

    @Test fun readErrorNeverBecomesAName() {
        val plan = ImportPlanner.plan(listOf(src("DCIM/100X/IMG_0001.JPG")), { "x" }) {
            Metadata(LocalDateTime.of(2020, 1, 1, 0, 0), TimeSource.MTIME, null, readError = "IOException: boom")
        }
        assertNull(plan.single().destRelative)
        assertTrue(plan.single().problem!!.contains("boom"))
    }

    @Test fun videoNeedsNeitherSlugNorFrameNumber() {
        val t = LocalDateTime.of(2019, 1, 27, 13, 11, 48)
        val plan = ImportPlanner.plan(
            listOf(src("DCIM/100_FUJI/DSCF2609.MOV"), src("PRIVATE/M4ROOT/CLIP/C0001.MP4")),
            { null },   // žádný slug není znám
        ) { Metadata(t, TimeSource.CONTAINER, null) }
        assertEquals(
            listOf("2019/2019-01-27/20190127_131148.mov", "2019/2019-01-27/20190127_131148.mp4"),
            plan.map { it.destRelative },
        )
        assertTrue(plan.all { it.problem == null })
    }

    @Test fun videoWithReadErrorIsStillNotNamed() {
        val plan = ImportPlanner.plan(listOf(src("DCIM/100_FUJI/DSCF2609.MOV")), { null }) {
            Metadata(LocalDateTime.of(2020, 1, 1, 0, 0), TimeSource.MTIME, null, readError = "IOException: x")
        }
        assertNull(plan.single().destRelative)
    }
}
