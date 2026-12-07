package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class ImportPlannerTest {
    private fun src(path: String) = SourceFile(path, 1, 0, LocalFileSource(File("/card/$path")))

    @Test fun rawAndJpgShareTimestampFromRaw() {
        val raw = src("DCIM/100_FUJI/DSCF5086.RAF")
        val jpg = src("DCIM/100_FUJI/DSCF5086.JPG")
        val plan = ImportPlanner.plan(listOf(jpg, raw), "x100f") { f ->
            if (f == raw) Metadata(LocalDateTime.of(2019, 8, 27, 15, 30, 12), TimeSource.EXIF, "X100F")
            else Metadata(LocalDateTime.of(2019, 8, 27, 15, 30, 13), TimeSource.EXIF, null)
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
        val plan = ImportPlanner.plan(listOf(raw, jpg), "x") { f ->
            if (f == raw) Metadata(LocalDateTime.of(2020, 1, 1, 0, 0), TimeSource.MTIME, null)
            else Metadata(LocalDateTime.of(2019, 5, 5, 5, 5, 5), TimeSource.EXIF, null)
        }
        assertEquals(setOf("2019/2019-05-05/20190505_050505_0001_x.raf",
            "2019/2019-05-05/20190505_050505_0001_x.jpg"), plan.map { it.destRelative }.toSet())
    }

    @Test fun burstFramesStayDistinct() {
        val t = LocalDateTime.of(2020, 1, 1, 12, 0, 0)
        val plan = ImportPlanner.plan(
            listOf(src("DCIM/100_FUJI/DSCF0001.JPG"), src("DCIM/100_FUJI/DSCF0002.JPG")), "x100f",
        ) { Metadata(t, TimeSource.EXIF, null) }
        assertEquals(2, plan.map { it.destRelative }.toSet().size)
    }
}
