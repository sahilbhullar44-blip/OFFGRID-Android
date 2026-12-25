package com.offgrid.chat

import com.offgrid.chat.ui.dayLabel
import com.offgrid.chat.ui.dayStarts
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DaysTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(d: Int, h: Int) = LocalDateTime.of(2026, 12, d, h, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun labelsFollowTheCalendarDay() {
        val now = at(25, 12)
        assertEquals("Today", dayLabel(at(25, 0), now, zone))
        assertEquals("Yesterday", dayLabel(at(24, 23), now, zone))
        assertEquals("23 December 2026", dayLabel(at(23, 9), now, zone))
        assertEquals("18 December 2026", dayLabel(at(18, 9), now, zone))
    }

    @Test
    fun oneLineAtTheFirstMessageOfEachDay() {
        val list = listOf("a" to at(23, 9), "b" to at(23, 22), "c" to at(25, 1))
        assertEquals(setOf("a", "c"), dayStarts(list, zone))
    }
}
