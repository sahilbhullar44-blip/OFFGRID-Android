package com.offgrid.chat.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private fun dayOf(ts: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()

/** The line between days in a chat: Today, Yesterday, then the date. */
fun dayLabel(ts: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = dayOf(ts, zone)
    val ago = ChronoUnit.DAYS.between(day, dayOf(now, zone))
    return when (ago) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).format(day)
    }
}

/** The ids of the messages that need a date line above them. [messages] are id and time, oldest first. */
fun dayStarts(messages: List<Pair<String, Long>>, zone: ZoneId = ZoneId.systemDefault()): Set<String> {
    val ids = HashSet<String>()
    var last: LocalDate? = null
    for ((id, ts) in messages) {
        val day = dayOf(ts, zone)
        if (day != last) ids.add(id)
        last = day
    }
    return ids
}
