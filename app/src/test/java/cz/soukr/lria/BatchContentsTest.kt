package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime

class BatchContentsTest {
    @Test fun timeComesFromNameElseFromFileTime() {
        assertEquals(LocalDateTime.of(2026, 12, 20, 18, 30, 5), BatchContents.timeOf("20261220_183005_0001_a7c.arw", 0))
        // Neplatné datum v názvu → čas změny souboru.
        assertEquals(1970, BatchContents.timeOf("20269999_999999_0001_a7c.arw", 0).year)
        assertEquals(1970, BatchContents.timeOf("IMG_0001.JPG", 0).year)
    }

    @Test fun folderIsGroupedByDayWithPairsAndIgnoresOtherFiles() {
        val dir = Files.createTempDirectory("batch").toFile().apply { deleteOnExit() }
        listOf(
            "20261220_100000_0001_x100f.raf", "20261220_100000_0001_x100f.jpg",
            "20261221_090000_0002_x100f.jpg", "20261221_091500_0003_x100f.mov",
            "notes.txt", ".nomedia",
        ).forEach { java.io.File(dir, it).apply { writeText("x"); deleteOnExit() } }
        val days = BatchContents.days(dir)
        assertEquals(listOf(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 20)), days.map { it.date })
        assertEquals(2, days[0].groups.size)
        assertEquals(1, days[1].groups.size)           // RAF+JPG je jedna položka
        assertEquals(2, days[1].groups.single().files.size)
        assertTrue(days[0].groups.any { it.isVideo })
    }

    @Test fun missingFolderGivesNoDays() {
        assertTrue(BatchContents.days(java.io.File("/nonexistent/lria")).isEmpty())
    }
}
