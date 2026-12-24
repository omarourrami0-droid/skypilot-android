package com.skypilot.agent.control

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Times as people write them. A model that had to work out milliseconds since 1970 put appointments on the wrong hour, day and year. */
object LocalTime {
    private val shape = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})(?:[T ]+(\d{1,2}):(\d{2})(?::\d{2})?)?$""")

    fun parse(text: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val (year, month, day, hour, minute) = shape.find(text.trim())?.destructured ?: return null
        return try {
            LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.ifEmpty { "9" }.toInt(), minute.ifEmpty { "0" }.toInt()).atZone(zone).toInstant().toEpochMilli()
        } catch (e: DateTimeException) {
            null
        }
    }

    fun readable(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("EEEE d MMMM yyyy HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(epochMs).atZone(zone))
}
