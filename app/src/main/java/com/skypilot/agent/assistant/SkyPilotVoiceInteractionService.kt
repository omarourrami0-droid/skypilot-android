package com.skypilot.agent.assistant

import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import com.skypilot.agent.service.SkyPilotForegroundService

/**
 * Registers SkyPilot as an Android Default Digital Assistant (Settings -> Default Digital Assistant).
 * Security: refuses to auto-start live phone control while the device lock screen is active.
 */
class SkyPilotVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Log.i("SkyPilotAssistant", "SkyPilotVoiceInteractionService ready as Digital Assistant")
    }
}

class SkyPilotVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return SkyPilotVoiceSession(this)
    }
}

class SkyPilotVoiceSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km?.isKeyguardLocked == true) {
                Log.w("SkyPilotAssistant", "Blocked VoiceInteraction auto-start while device is locked")
                finish()
                return
            }
            if (SkyPilotForegroundService.instance == null) {
                SkyPilotForegroundService.start(context)
            }
        } catch (t: Throwable) {
            Log.w("SkyPilotAssistant", "Failed to start SkyPilot from VoiceSession: ${t.message}")
        }
        finish()
    }
}
