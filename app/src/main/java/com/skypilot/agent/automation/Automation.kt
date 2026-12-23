package com.skypilot.agent.automation

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale

/** What starts an [Automation]. */
sealed interface AutomationTrigger {

    /** Runs at a local wall-clock time. An empty [days] means every day; [once] disables it after the first run. */
    data class AtTime(
        val hour: Int,
        val minute: Int,
        val days: Set<DayOfWeek> = emptySet(),
        val once: Boolean = false
    ) : AutomationTrigger

    /** Runs when a notification arrives. A blank filter matches anything, but at least one must be set. */
    data class OnNotification(
        val appFilter: String,
        val textFilter: String
    ) : AutomationTrigger
}

data class Automation(
    val id: String,
    val prompt: String,
    val trigger: AutomationTrigger,
    val enabled: Boolean = true,
    val lastRunAtMs: Long = 0L
) {
    fun toJson(): JSONObject {
        val t = JSONObject()
        when (trigger) {
            is AutomationTrigger.AtTime -> t.put("type", "time")
                .put("hour", trigger.hour)
                .put("minute", trigger.minute)
                .put("days", JSONArray(trigger.days.sorted().map { it.value }))
                .put("once", trigger.once)
            is AutomationTrigger.OnNotification -> t.put("type", "notification")
                .put("app", trigger.appFilter)
                .put("text", trigger.textFilter)
        }
        return JSONObject()
            .put("id", id)
            .put("prompt", prompt)
            .put("trigger", t)
            .put("enabled", enabled)
            .put("lastRun", lastRunAtMs)
    }

    companion object {
        const val MAX_AUTOMATIONS = 20
        const val MAX_PROMPT_CHARS = 500

        /** A chatty app must not start a paid session for every message it posts. */
        const val NOTIFICATION_COOLDOWN_MS = 5 * 60_000L

        /** Returns null for records this version cannot run, so one bad entry never hides the others. */
        fun fromJson(o: JSONObject): Automation? {
            val t = o.optJSONObject("trigger") ?: return null
            val trigger = when (t.optString("type")) {
                "time" -> {
                    val hour = t.optInt("hour", -1)
                    val minute = t.optInt("minute", -1)
                    if (hour !in 0..23 || minute !in 0..59) return null
                    val arr = t.optJSONArray("days")
                    val days = (0 until (arr?.length() ?: 0))
                        .map { arr!!.optInt(it) }
                        .filter { it in 1..7 }
                        .map { DayOfWeek.of(it) }
                        .toSet()
                    AutomationTrigger.AtTime(hour, minute, days, t.optBoolean("once"))
                }
                "notification" -> AutomationTrigger.OnNotification(t.optString("app"), t.optString("text"))
                    .takeIf { it.appFilter.isNotBlank() || it.textFilter.isNotBlank() } ?: return null
                else -> return null
            }
            val id = o.optString("id")
            val prompt = o.optString("prompt")
            if (id.isBlank() || prompt.isBlank()) return null
            return Automation(id, prompt, trigger, o.optBoolean("enabled", true), o.optLong("lastRun"))
        }
    }
}

object AutomationRules {

    /** First moment strictly after [now] that matches [trigger], in the zone of [now] (DST-safe). */
    fun nextRun(trigger: AutomationTrigger.AtTime, now: ZonedDateTime): ZonedDateTime {
        val time = LocalTime.of(trigger.hour, trigger.minute)
        return (0L..7L).asSequence()
            .map { now.toLocalDate().plusDays(it) }
            .filter { trigger.days.isEmpty() || it.dayOfWeek in trigger.days }
            .map { ZonedDateTime.of(it, time, now.zone) }
            .first { it.isAfter(now) }
    }

    fun matchesNotification(
        automation: Automation,
        packageName: String,
        appLabel: String,
        title: String,
        body: String,
        nowMs: Long
    ): Boolean {
        val trigger = automation.trigger as? AutomationTrigger.OnNotification ?: return false
        if (!automation.enabled) return false
        if (nowMs - automation.lastRunAtMs < Automation.NOTIFICATION_COOLDOWN_MS) return false
        val app = trigger.appFilter.trim().lowercase(Locale.ROOT)
        val text = trigger.textFilter.trim().lowercase(Locale.ROOT)
        if (app.isEmpty() && text.isEmpty()) return false
        val appOk = app.isEmpty() ||
            packageName.lowercase(Locale.ROOT) == app ||
            appLabel.lowercase(Locale.ROOT).contains(app)
        val textOk = text.isEmpty() || "$title\n$body".lowercase(Locale.ROOT).contains(text)
        return appOk && textOk
    }

    /** Parses "HH:mm" (24 h). Returns null when it is not a real time. */
    fun parseTime(raw: String): Pair<Int, Int>? {
        val m = Regex("""^\s*(\d{1,2}):(\d{2})\s*$""").find(raw) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) h to min else null
    }

    /** Parses "mon,wed,fri", "weekdays", "weekend", "daily" or blank. Returns null on an unknown day. */
    fun parseDays(raw: String): Set<DayOfWeek>? {
        val value = raw.trim().lowercase(Locale.ROOT)
        return when (value) {
            "", "daily", "everyday", "every day" -> emptySet()
            "weekdays" -> DayOfWeek.entries.filter { it.value <= 5 }.toSet()
            "weekend", "weekends" -> setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
            else -> value.split(',', ' ').filter { it.isNotBlank() }.map { token ->
                DayOfWeek.entries.firstOrNull { token.length >= 3 && it.name.lowercase(Locale.ROOT).startsWith(token) }
                    ?: return null
            }.toSet()
        }
    }
}
