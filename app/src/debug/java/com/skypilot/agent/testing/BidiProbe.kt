package com.skypilot.agent.testing

import android.content.Context
import android.util.Log
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.live.BidiLiveClient
import com.skypilot.agent.live.LiveSessionConfig
import com.skypilot.agent.live.LiveSessionListener
import com.skypilot.agent.live.ToolDefinitions
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Finds the part of a session setup that Gemini 4 Live does not answer to. Results go to the log, tag SkyPilotProbe. */
object BidiProbe {
    /** Never called: only the setup message is taken from the client. */
    private val nobody = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LiveSessionListener::class.java)) { _, _, _ -> null } as LiveSessionListener

    fun run(context: Context) {
        val prefs = SecurePrefs(context)
        val key = prefs.apiKeyFor(AiProvider.GEMINI)
        fun full(search: Boolean) = BidiLiveClient(
            LiveSessionConfig(
                apiKey = key, model = LiveModel.GEMINI_4_LIVE, thinkingLevel = ThinkingLevel.MINIMAL, voiceName = prefs.voiceName,
                languageCode = prefs.languageCode, googleSearchEnabled = search, proactiveVideo = prefs.proactiveVideo,
                systemInstruction = ToolDefinitions.buildSystemInstruction(
                    customInstructions = prefs.customInstructions, fullAuthority = prefs.fullAuthorityMode, trustLevel = prefs.trustLevel,
                    savedMemory = emptyMap(), uiLanguageCode = prefs.uiLanguage, spokenLanguageCode = prefs.languageCode
                )
            ),
            nobody
        ).setup(null)

        val tools = full(false).getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        fun some(range: IntRange) = full(false).put(
            "tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().apply { range.filter { it < tools.length() }.forEach { put(tools.get(it)) } }))
        )
        val variants = listOf(
            "bare" to JSONObject().put("model", full(false).getString("model")).put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))),
            "full" to full(prefs.googleSearchEnabled),
            "no search" to full(false),
            "search" to full(true),
            "no tools" to full(false).apply { remove("tools") },
            "no proactivity" to full(false).apply { remove("proactivity") },
            "no speech config" to full(false).apply { getJSONObject("generationConfig").remove("speechConfig") },
            "no thinking" to full(false).apply { getJSONObject("generationConfig").remove("thinkingConfig") },
            "no instruction" to full(false).apply { remove("systemInstruction") },
            "no compression, no resumption" to full(false).apply { remove("contextWindowCompression"); remove("sessionResumption") },
            "tools 0-21" to some(0..21),
            "tools 22-43" to some(22..60)
        )
        Log.i(TAG, "proactive=${prefs.proactiveVideo} search=${prefs.googleSearchEnabled} language=${prefs.languageCode} tools=${tools.length()}")
        variants.forEach { (name, setup) -> Log.i(TAG, "$name (${setup.toString().length} chars): ${attempt(key, setup)}") }
        Log.i(TAG, "done")
    }

    private fun attempt(key: String, setup: JSONObject): String {
        val answered = CountDownLatch(1)
        var answer = "no answer"
        val from = System.currentTimeMillis()
        fun reply(text: String) {
            if (answered.count > 0) answer = "${SecretRedactor.redact(text).take(260)} after ${System.currentTimeMillis() - from}ms"
            answered.countDown()
        }
        val socket = SecureHttpClient.buildWebSocketClient().newWebSocket(
            Request.Builder().url(BidiLiveClient.WS_BASE).header("x-goog-api-key", key).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONObject().put("setup", setup).toString())
                }
                override fun onMessage(webSocket: WebSocket, text: String) = reply(text)
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = reply(bytes.utf8())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = reply("closed $code $reason")
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reply("failed ${response?.code} ${t.message}")
            }
        )
        answered.await(9, TimeUnit.SECONDS)
        socket.cancel()
        return answer
    }

    private const val TAG = "SkyPilotProbe"
}
