package com.skypilot.agent.widget

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.skypilot.agent.MainActivity
import com.skypilot.agent.R
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.service.SkyPilotForegroundService

/**
 * Home Screen Cockpit Widget localized dynamically to the selected interface language (English default).
 */
class SkyPilotWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, id)
        }
    }

    companion object {
        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, SkyPilotWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                updateSingleWidget(appCtx, manager, id)
            }
        }

        private fun updateSingleWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val prefs = SecurePrefs(context)
            val str = AppStrings.forCode(prefs.uiLanguage)
            val isRunning = AgentStateStore.state.value.isRunning
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val needsSetup = !prefs.hasCredentialsFor(prefs.model) || !hasMic

            val views = RemoteViews(context.packageName, R.layout.widget_skypilot)
            val headerSuffix = if (isRunning) str.widgetActiveStatus else com.skypilot.agent.i18n.DeckCopy.forCode(prefs.uiLanguage).trustChip.getValue(prefs.trustLevel)
            views.setTextViewText(R.id.widget_title, "${str.topTitlePilot} • $headerSuffix")
            views.setTextViewText(R.id.widget_btn_start, com.skypilot.agent.i18n.DeckCopy.forCode(prefs.uiLanguage).let { if (isRunning) it.stop else it.talk })
            views.setTextViewText(R.id.widget_btn_screen, str.qmSeeScreenTitle)
            views.setTextViewText(R.id.widget_btn_status, str.qmStatusTitle)

            val openAppIntent = PendingIntent.getActivity(
                context,
                104,
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                ),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val primaryIntent = when {
                isRunning -> PendingIntent.getService(
                    context,
                    105,
                    Intent(context, SkyPilotForegroundService::class.java).setAction(SkyPilotForegroundService.ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                needsSetup -> openAppIntent
                else -> PendingIntent.getForegroundService(
                    context,
                    101,
                    Intent(context, SkyPilotForegroundService::class.java).setAction(SkyPilotForegroundService.ACTION_START),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }

            val screenIntent = if (needsSetup) {
                openAppIntent
            } else {
                PendingIntent.getForegroundService(
                    context,
                    102,
                    Intent(context, SkyPilotForegroundService::class.java)
                        .setAction(SkyPilotForegroundService.ACTION_SEND_TEXT)
                        .putExtra(SkyPilotForegroundService.EXTRA_TEXT, str.qmSeeScreenPrompt),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }

            val statusIntent = if (needsSetup) {
                openAppIntent
            } else {
                PendingIntent.getForegroundService(
                    context,
                    103,
                    Intent(context, SkyPilotForegroundService::class.java)
                        .setAction(SkyPilotForegroundService.ACTION_SEND_TEXT)
                        .putExtra(SkyPilotForegroundService.EXTRA_TEXT, str.qmStatusPrompt),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }

            views.setOnClickPendingIntent(R.id.widget_title, openAppIntent)
            views.setOnClickPendingIntent(R.id.widget_btn_start, primaryIntent)
            views.setOnClickPendingIntent(R.id.widget_btn_screen, screenIntent)
            views.setOnClickPendingIntent(R.id.widget_btn_status, statusIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
