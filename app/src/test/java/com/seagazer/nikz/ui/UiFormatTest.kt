package com.seagazer.nikz.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class UiFormatTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    @Test
    fun dateLabelerUsesTodayYesterdayAndYearBuckets() {
        val now = at(2026, 12, 25)
        val labeler = DateLabeler(nowMillis = now)
        assertEquals("今天", labeler.label(at(2026, 12, 25, 0, 5)))
        assertEquals("昨天", labeler.label(at(2026, 12, 24, 23, 55)))
        val sameYear = labeler.label(at(2026, 12, 20))
        assertFalse(sameYear == "今天" || sameYear == "昨天")
        assertTrue(sameYear.contains("12月20日"))
        val older = labeler.label(at(2025, 12, 20))
        assertTrue(older.contains("2025年12月20日"))
        assertEquals("未知日期", labeler.label(null))
        assertEquals("未知日期", labeler.label(0L))
    }

    @Test
    fun dateLabelerCachesRepeatedDay() {
        val now = at(2026, 12, 25)
        val labeler = DateLabeler(nowMillis = now)
        val first = labeler.label(at(2026, 6, 1, 1, 0))
        val second = labeler.label(at(2026, 6, 1, 23, 0))
        assertEquals(first, second)
    }

    @Test
    fun formatDateTimeAndShortFormatKeepPatterns() {
        val millis = at(2026, 12, 25, 9, 7)
        assertEquals("2026-12-25 09:07", formatDateTime(millis))
        assertEquals("12月25日 09:07", formatMemoryShort(millis))
        assertEquals("时间未知", formatDateTime(null))
        assertEquals("未知时间", formatMemoryShort(0L))
    }
}
