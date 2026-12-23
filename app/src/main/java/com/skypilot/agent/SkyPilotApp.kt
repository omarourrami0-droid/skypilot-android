package com.skypilot.agent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import java.io.File

class SkyPilotApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()
        cleanupSharedScreenshotCache()
    }

    private fun cleanupSharedScreenshotCache() {
        try {
            val dir = File(cacheDir, "shared_shots")
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { file ->
                    try { file.delete() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val sessionChannel = NotificationChannel(
                CHANNEL_SESSION,
                "SkyPilot Live Session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the live AI voice and screen control agent active in the background"
                setShowBadge(false)
            }
            nm.createNotificationChannel(sessionChannel)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_AUTOMATION, "SkyPilot Automations", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Results of scheduled and notification-triggered tasks"
                }
            )
        }
    }

    companion object {
        const val CHANNEL_SESSION = "skypilot_live_session"
        const val CHANNEL_AUTOMATION = "skypilot_automations"
        lateinit var instance: SkyPilotApp
            private set
    }
}
