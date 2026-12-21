package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class DayGroupsTest {
    private fun src(path: String, size: Long = 100) = SourceFile(path, size, 0, LocalFileSource(File("/card/$path")))
    private fun meta(t: LocalDateTime, source: TimeSource = TimeSource.EXIF) = Metadata(t, source, "X100F")

    @Test fun daysAreNewestFirstAndSortedByTime() {
        val a = src("DCIM/100_FUJI/A.JPG")
        val b = src("DCIM/100_FUJI/B.JPG")
        val c = src("DCIM/100_FUJI/C.JPG")
        val days = DayGroups.build(
            mapOf(
                a to meta(LocalDateTime.of(2026, 12, 20, 18, 0)),
                b to meta(LocalDateTime.of(2026, 12, 21, 9, 0)),
                c to meta(LocalDateTime.of(2026, 12, 20, 8, 0)),
            ),
        )
        assertEquals(listOf(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 20)), days.map { it.date })
        assertEquals(listOf("C.JPG", "A.JPG"), days[1].groups.map { it.lead.name })
    }

    @Test fun rawJpgPairIsOneGroupOnTheRawsDay() {
        val raw = src("DCIM/100_FUJI/DSCF1.RAF", 300)
        val jpg = src("DCIM/100_FUJI/DSCF1.JPG", 50)
        // JPG je o pár sekund za půlnocí; dvojice patří do dne RAWu, stejně jako při importu.
        val days = DayGroups.build(
            mapOf(
                raw to meta(LocalDateTime.of(2026, 12, 20, 23, 59, 58)),
                jpg to meta(LocalDateTime.of(2026, 12, 21, 0, 0, 1)),
            ),
        )
        assertEquals(1, days.size)
        assertEquals(LocalDate.of(2026, 12, 20), days[0].date)
        val g = days[0].groups.single()
        assertEquals(raw, g.lead)
        assertEquals("raf+jpg", g.kinds)
        assertEquals(2, days[0].fileCount)
        assertEquals(350L, days[0].bytes)
    }

    @Test fun realExifTimeBeatsFileTimeInPair() {
        val raw = src("DCIM/100_FUJI/DSCF2.RAF")
        val jpg = src("DCIM/100_FUJI/DSCF2.JPG")
        val days = DayGroups.build(
            mapOf(
                raw to meta(LocalDateTime.of(2026, 12, 25, 0, 0), TimeSource.MTIME),
                jpg to meta(LocalDateTime.of(2026, 12, 19, 10, 0)),
            ),
        )
        assertEquals(LocalDate.of(2026, 12, 19), days.single().date)
    }

    @Test fun sameNameInDifferentFolderIsNotAPair() {
        val a = src("DCIM/100_FUJI/DSCF3.JPG")
        val b = src("DCIM/101_FUJI/DSCF3.JPG")
        val t = LocalDateTime.of(2026, 12, 1, 12, 0)
        assertEquals(2, DayGroups.build(mapOf(a to meta(t), b to meta(t))).single().groups.size)
    }

    @Test fun videoIsFlagged() {
        val v = src("PRIVATE/M4ROOT/CLIP/C0001.MP4")
        val g = DayGroups.build(mapOf(v to meta(LocalDateTime.of(2026, 12, 1, 12, 0)))).single().groups.single()
        assertTrue(g.isVideo)
    }

    @Test fun keepPrefersPickedDaysOverRange() {
        val d = LocalDate.of(2026, 12, 20)
        val cutoff = LocalDateTime.of(2026, 12, 21, 0, 0)   // „dnes" = 21. 12.
        val onPickedDay = LocalDateTime.of(2026, 12, 20, 10, 0)
        val onOtherDay = LocalDateTime.of(2026, 12, 21, 10, 0)
        assertTrue(RangeFilter.keep(setOf(d), cutoff, onPickedDay))     // mimo „dnes", ale ručně zvolený
        assertFalse(RangeFilter.keep(setOf(d), cutoff, onOtherDay))     // v „dnes", ale ručně nezvolený
        assertFalse(RangeFilter.keep(null, cutoff, onPickedDay))        // bez ručního výběru platí rozsah
        assertTrue(RangeFilter.keep(null, null, onPickedDay))           // všechno
        assertTrue(RangeFilter.keep(setOf(d), cutoff, null))            // neznámý čas se počítá vždy
    }

    @Test fun describeDays() {
        assertEquals("1 selected day", RangeFilter.describeDays(1))
        assertEquals("3 selected days", RangeFilter.describeDays(3))
    }

    @Test fun toggleMonthSelectsWholeMonthUnlessAlreadyWhole() {
        val month = listOf(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 3))
        val other = LocalDate.of(2026, 11, 30)
        // nic zvoleno → zapne celý měsíc
        assertEquals(month.toSet(), DayGroups.toggleMonth(emptySet(), month))
        // část zvolena → doplní zbytek (nevypíná)
        assertEquals(month.toSet(), DayGroups.toggleMonth(setOf(month[0]), month))
        // celý zvolen → vypne jen tento měsíc, jiné dny nechá
        assertEquals(setOf(other), DayGroups.toggleMonth(month.toSet() + other, month))
    }
}
