package com.skypilot.agent.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.skypilot.agent.config.SecurePrefs
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Keeps one system alarm per enabled time automation. Safe to call as often as needed. */
object AutomationScheduler {
    private const val RETRY_DELAY_MS = 60_000L
    const val MAX_ATTEMPTS = 10

    fun syncAll(context: Context) {
        AutomationStore(SecurePrefs(context)).load().forEach { sync(context, it) }
    }

    fun sync(context: Context, automation: Automation) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context, automation.id)
        val trigger = automation.trigger
        if (!automation.enabled || trigger !is AutomationTrigger.AtTime) {
            alarms.cancel(pending)
            return
        }
        val at = AutomationRules.nextRun(trigger, ZonedDateTime.now()).toInstant().toEpochMilli()
        // Exact alarms are off by default on Android 14+. Without them the system may delay the run by some minutes.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    fun cancel(context: Context, automationId: String) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.cancel(pendingIntent(context, automationId))
        alarms.cancel(pendingIntent(context, automationId, attempt = 1))
    }

    /** The phone was busy with another task: try again in a minute instead of losing the run. */
    fun retryLater(context: Context, automationId: String, attempt: Int) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val at = System.currentTimeMillis() + RETRY_DELAY_MS
        val pending = pendingIntent(context, automationId, attempt)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    fun nextRunAtMs(automation: Automation, nowMs: Long = System.currentTimeMillis()): Long? {
        val trigger = automation.trigger as? AutomationTrigger.AtTime ?: return null
        if (!automation.enabled) return null
        return AutomationRules.nextRun(trigger, ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault()))
            .toInstant().toEpochMilli()
    }

    /** [attempt] 0 is the scheduled run; retries share one separate alarm, so they never replace the next run. */
    private fun pendingIntent(context: Context, automationId: String, attempt: Int = 0): PendingIntent {
        val intent = Intent(context, AutomationReceiver::class.java)
            .setAction(AutomationReceiver.ACTION_FIRE)
            // The data URI is what makes the PendingIntent unique per automation.
            .setData(Uri.fromParts(if (attempt == 0) "skypilot-automation" else "skypilot-automation-retry", automationId, null))
            .putExtra(AutomationReceiver.EXTRA_ATTEMPT, attempt)
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}
