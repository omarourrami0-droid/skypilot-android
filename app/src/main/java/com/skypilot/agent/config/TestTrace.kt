package com.skypilot.agent.config

import android.content.Context
import android.util.Log
import com.skypilot.agent.BuildConfig
import java.io.File

/**
 * Keeps, during a recorded test only, the exact pictures sent to the model and the words spoken on both sides, so
 * tools/phone-test can show them next to the real screen. Off in every release build; see [ScreenPrivacy.isTestRecording].
 */
object TestTrace {
    private const val MAX_FRAMES = 400

    @Volatile
    private var dir: File? = null

    fun refresh(context: Context) {
        dir = if (ScreenPrivacy.isTestRecording(context)) File(context.filesDir, "test-trace").apply { mkdirs() } else null
    }

    fun frameSent(jpeg: ByteArray, source: String) {
        val target = dir ?: return
        try {
            if ((target.list()?.size ?: 0) < MAX_FRAMES) File(target, "${System.currentTimeMillis()}-$source.jpg").writeBytes(jpeg)
        } catch (e: java.io.IOException) {
            Log.w("SkyPilotTestTrace", "Frame not kept: ${e.message}")
        }
    }

    @Synchronized
    fun said(who: String, text: String) {
        val target = dir ?: return
        try {
            File(target, "words.tsv").appendText("${System.currentTimeMillis()}\t$who\t${text.replace(Regex("\\s+"), " ").trim()}\n")
        } catch (e: java.io.IOException) {
            Log.w("SkyPilotTestTrace", "Words not kept: ${e.message}")
        }
    }
}
