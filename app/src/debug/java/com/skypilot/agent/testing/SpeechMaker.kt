package com.skypilot.agent.testing

import android.content.Context
import android.util.Base64
import android.util.Log
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Reads a text aloud with Gemini, for the project's own films. Writes files/tts/VOICE.wav; the result is in the log, tag SkyPilotSpeech. */
object SpeechMaker {
    fun run(context: Context, script: String, style: String, voice: String) {
        val part = JSONObject().put("type", "text").put("text", script)
            .put("annotations", JSONArray().put(JSONObject().put("type", "speech_metadata").put("style", style)))
        val body = JSONObject().put("model", "gemini-3.8-flash-tts")
            .put("input", JSONArray().put(JSONObject().put("type", "user_input").put("content", JSONArray().put(part))))
            .put("response_format", JSONObject().put("type", "audio"))
            .put("generation_config", JSONObject().put("speech_config", JSONArray().put(JSONObject().put("voice", voice))))
        val request = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/interactions")
            .header("x-goog-api-key", SecurePrefs(context).apiKeyFor(AiProvider.GEMINI))
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        try {
            SecureHttpClient.buildRestClient().newBuilder().readTimeout(4, TimeUnit.MINUTES).build().newCall(request).execute().use { r ->
                val answer = r.body?.string().orEmpty()
                val audio = if (r.isSuccessful) audioIn(JSONObject(answer)) else null
                if (audio == null) {
                    Log.i(TAG, "$voice: HTTP ${r.code} ${SecretRedactor.redact(answer).take(400)}")
                } else {
                    File(context.filesDir, "tts").apply { mkdirs() }.resolve("$voice.wav").writeBytes(audio)
                    Log.i(TAG, "$voice: ${audio.size} bytes")
                }
            }
        } catch (e: IOException) {
            Log.i(TAG, "$voice: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun audioIn(answer: JSONObject): ByteArray? {
        val steps = answer.optJSONArray("steps") ?: return null
        var data: String? = null
        for (i in 0 until steps.length()) {
            val content = steps.getJSONObject(i).takeIf { it.optString("type") == "model_output" }?.optJSONArray("content") ?: continue
            for (k in 0 until content.length()) content.getJSONObject(k).takeIf { it.optString("type") == "audio" }?.let { data = it.optString("data") }
        }
        return data?.let { Base64.decode(it, Base64.DEFAULT) }
    }

    private const val TAG = "SkyPilotSpeech"
}
