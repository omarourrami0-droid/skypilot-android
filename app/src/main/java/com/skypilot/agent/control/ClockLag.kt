package com.skypilot.agent.control

/**
 * Learns how late an app reacts. Touches come exactly as far apart as asked, but a stopwatch needs a moment before it starts
 * counting and then shows 2.96 instead of 3.00. After each timed pair the app's own display is read, and the difference is
 * added next time.
 */
object ClockLag {
    private const val MAX_LAG_MS = 250L

    /** Big at first; small afterwards, because the clocks themselves are 20 to 30 ms off from one time to the next. */
    private const val FIRST_STEP = 0.8
    private const val STEP = 0.25

    private val spoken = Regex("""^(?:(\d+)\s*Minutes?\s*)?(\d{1,2}(?:[.,]\d{1,3})?)\s*Seconds?$""", RegexOption.IGNORE_CASE)
    private val digits = Regex("""^(?:(\d{1,2}):)?(\d{1,3}):(\d{2})[.,](\d{1,3})$""")

    /** The time a stopwatch shows, in milliseconds, when exactly one of these texts is one. */
    fun shownMs(texts: List<String>): Long? = texts.mapNotNull { one(it.trim()) }.distinct().singleOrNull()

    private fun one(text: String): Long? {
        spoken.find(text)?.let { m ->
            // Whole seconds say nothing about hundredths.
            if ('.' !in m.groupValues[2] && ',' !in m.groupValues[2]) return if (m.groupValues[2].toInt() == 0 && m.groupValues[1].isEmpty()) 0L else null
            return (m.groupValues[1].ifEmpty { "0" }.toLong() * 60_000) + Math.round(m.groupValues[2].replace(',', '.').toDouble() * 1000)
        }
        return digits.find(text)?.destructured?.let { (h, min, s, part) ->
            (h.ifEmpty { "0" }.toLong() * 3600 + min.toLong() * 60 + s.toLong()) * 1000 + part.padEnd(3, '0').toLong()
        }
    }

    /**
     * The new lag after [wanted] ms were asked for and [shown] ms were displayed. Null when that says nothing: the clock did not
     * start at zero, or it is so far off that something else went wrong.
     */
    fun learn(lag: Long, wanted: Long, shownBefore: Long?, shown: Long?): Long? {
        if (shown == null || shownBefore != 0L) return null
        val off = wanted - shown
        if (off !in -MAX_LAG_MS..MAX_LAG_MS) return null
        return (lag + Math.round(off * if (lag == 0L) FIRST_STEP else STEP)).coerceIn(-MAX_LAG_MS, MAX_LAG_MS)
    }
}
