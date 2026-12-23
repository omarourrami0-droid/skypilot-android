package com.skypilot.agent.automation

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.skypilot.agent.MainActivity
import com.skypilot.agent.R
import com.skypilot.agent.SkyPilotApp
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AutomationStrings
import com.skypilot.agent.service.SkyPilotForegroundService

/** Starts an unattended session for an automation and reports its outcome as a notification. */
object AutomationRunner {
    private const val TAG = "SkyPilotAutomation"

    fun run(context: Context, automation: Automation, attempt: Int = 0) {
        try {
            SkyPilotForegroundService.runAutomation(context, automation.id, attempt)
        } catch (e: IllegalStateException) {
            // Android 12+ refuses background service starts unless the app is exempt; say so instead of failing silently.
            Log.w(TAG, "Background start refused: ${e.message}")
            val s = AutomationStrings.forCode(SecurePrefs(context).uiLanguage)
            notify(context, automation, s.couldNotStart)
        }
    }

    fun notify(context: Context, automation: Automation, text: String) {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, SkyPilotApp.CHANNEL_AUTOMATION)
            .setSmallIcon(R.drawable.ic_tile_skypilot)
            .setContentTitle(automation.prompt.take(60))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            // The result can quote private messages, so keep it off the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(automation.id.hashCode(), notification)
    }
}
