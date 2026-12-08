package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class RangeFilterTest {
    private val today = LocalDate.of(2026, 12, 8)

    @Test fun allMeansNoCutoff() {
        assertNull(RangeFilter.cutoff(null, today))
        assertTrue(RangeFilter.within(null, LocalDateTime.of(1999, 1, 1, 0, 0)))
    }

    @Test fun todayStartsAtMidnight() {
        assertEquals(LocalDateTime.of(2026, 12, 8, 0, 0), RangeFilter.cutoff(1, today))
    }

    @Test fun threeDaysMeansTodayAndTwoBefore() {
        assertEquals(LocalDateTime.of(2026, 12, 6, 0, 0), RangeFilter.cutoff(3, today))
    }

    @Test fun boundaryIsInclusive() {
        val cutoff = RangeFilter.cutoff(3, today)
        assertTrue(RangeFilter.within(cutoff, LocalDateTime.of(2026, 12, 6, 0, 0)))
        assertFalse(RangeFilter.within(cutoff, LocalDateTime.of(2026, 12, 5, 23, 59, 59)))
    }

    @Test fun worksAcrossMonthBoundary() {
        assertEquals(LocalDateTime.of(2026, 11, 8, 0, 0), RangeFilter.cutoff(31, today))
    }

    @Test fun unknownTimeIsNeverHidden() {
        assertTrue(RangeFilter.within(RangeFilter.cutoff(1, today), null))
    }

    @Test fun labels() {
        assertEquals("All", RangeFilter.label(null))
        assertEquals("Today", RangeFilter.label(1))
        assertEquals("7 d", RangeFilter.label(7))
        assertEquals("last 7 days", RangeFilter.describe(7))
        assertEquals("today", RangeFilter.describe(1))
        assertEquals("all dates", RangeFilter.describe(null))
    }
}
