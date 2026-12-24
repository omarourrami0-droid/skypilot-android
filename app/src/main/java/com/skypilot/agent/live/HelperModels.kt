package com.skypilot.agent.live

import java.util.concurrent.ConcurrentHashMap

/**
 * The free models that help beside the live one, and which of them are worth asking at this moment. Every model has its own free
 * allowance per minute and per day. One that has used it up is left alone until it can answer again, and the next one is asked.
 */
object HelperModels {
    /** Best first: how often they were right on the screens of finished tasks, and how quickly. */
    val ORDER = listOf("gemini-3-flash-preview", "gemini-robotics-er-2-preview", "gemini-helium", "gemini-4-hydrogen", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite")

    private val restUntil = ConcurrentHashMap<String, Long>()

    fun rested(now: Long = System.currentTimeMillis()): List<String> = ORDER.filter { isRested(it, now) }

    fun isRested(model: String, now: Long = System.currentTimeMillis()): Boolean = (restUntil[model] ?: 0L) <= now

    /** [body] is Google's error text, which names the allowance that ran out. */
    fun failed(model: String, code: Int, body: String, now: Long = System.currentTimeMillis()) {
        val pause = when {
            code == 429 && "PerDay" in body -> 3 * 3_600_000L
            code == 429 -> 65_000L
            code == 503 || code == 500 -> 45_000L
            code == 404 -> 24 * 3_600_000L
            else -> return
        }
        restUntil[model] = now + pause
    }

    /** What ran out, for the log: "GenerateRequestsPerDayPerProjectPerModel-FreeTier 20". */
    fun reason(body: String): String =
        listOf("quotaId", "quotaValue").mapNotNull { Regex("\"$it\"\\s*:\\s*\"([^\"]{1,90})\"").find(body)?.groupValues?.get(1) }.joinToString(" ")

    fun reset() = restUntil.clear()
}
