package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

class LogFilterTest {
    private val zone = ZoneId.of("Europe/Prague")
    private fun millis(d: Int, h: Int) = LocalDateTime.of(2026, 12, d, h, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun defaultTakesOnlyVisibleRows() {
        val (where, args) = LogFilter().where(millis(24, 12), zone)
        assertEquals("hidden=0", where)
        assertEquals(0, args.size)
        assertTrue(LogFilter().unnarrowed)
    }

    @Test fun periodStartsAtLocalMidnight() {
        val (_, today) = LogFilter(period = LogPeriod.TODAY).where(millis(24, 12), zone)
        assertEquals(listOf(millis(24, 0).toString()), today.toList())
        val (_, week) = LogFilter(period = LogPeriod.WEEK).where(millis(24, 12), zone)
        assertEquals(listOf(millis(18, 0).toString()), week.toList())
    }

    @Test fun statusSourceAndSearchCombine() {
        val f = LogFilter(LogStatus.ERRORS, cardUuid = "27C5-99BE", query = " a_1% ")
        val (where, args) = f.where(millis(24, 12), zone)
        assertTrue(where.startsWith("hidden=0 AND status=? AND card_uuid=? AND (source_path LIKE ? ESCAPE '\\'"))
        assertEquals(listOf("ERROR", "27C5-99BE") + List(4) { "%a\\_1\\%%" }, args.toList())
        assertEquals(where.count { it == '?' }, args.size)
        assertFalse(f.unnarrowed)
        assertFalse(f.where(millis(24, 12), zone, withStatus = false).first.contains("status"))
    }

    @Test fun lineCannotBeForgedByFileName() {
        val line = logLine(LogRow(0, "u", "a\nb.arw", "batch", "n.arw", "COPIED", null), TimeZone.getTimeZone("UTC"))
        assertEquals("1970-01-01 00:00:00 COPIED [u] a b.arw → batch/n.arw", line)
    }
}
