package com.skypilot.agent.config

import android.content.Context
import android.provider.Settings
import android.view.WindowManager
import com.skypilot.agent.BuildConfig

/** Keeps SkyPilot's own windows (API keys, confirmation card) out of screenshots and screen recordings. */
object ScreenPrivacy {
    /**
     * [WindowManager.LayoutParams.FLAG_SECURE], except in a debug build while a recorded test is running: only adb can
     * write the global setting, and a release build never reads it.
     */
    fun secureFlag(context: Context): Int =
        if (isTestRecording(context)) 0 else WindowManager.LayoutParams.FLAG_SECURE

    fun isTestRecording(context: Context): Boolean =
        BuildConfig.DEBUG && Settings.Global.getInt(context.contentResolver, "skypilot_allow_recording", 0) == 1
}
