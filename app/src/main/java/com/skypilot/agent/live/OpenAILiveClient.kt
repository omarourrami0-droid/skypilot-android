package com.skypilot.agent.live

import android.util.Base64
import android.util.Log
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.schedule

/**
 * GPT-Live (`gpt-live-1.2`): one model listens and speaks, and hands every job on the phone to a second one that thinks and uses the
 * tools ("Responses delegation"). Spoken requests are handed over by the voice model; typed ones go to the second model directly.
 *
 * Protocol: https://developers.openai.com/api/docs/guides/voice-websockets?api=live and .../live-delegation
 */
class OpenAILiveClient(
    private val config: LiveSessionConfig,
    private val listener: LiveSessionListener
) : LiveSessionClient {

    private val okHttp = SecureHttpClient.buildWebSocketClient()
    private val connected = AtomicBoolean(false)
    private val closedByUser = AtomicBoolean(false)
    private val timer = Timer("gpt-live", true)
    private val lock = Any()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var latestFrame: ByteArray? = null

    // Guarded by [lock]: the second model answers one request at a time, and only when every call of the last one is answered.
    private val openCalls = HashSet<String>()
    private var working = false
    private var wanted = false
    private var dropped = false

    /** The second model's own words were passed on; the voice model now only repeats them. */
    @Volatile
    private var answered = false

    @Volatile
    private var lastAudioAt = 0L

    private var tier = config.openaiLive.tier

    override fun connect() {
        closedByUser.set(false)
        val request = Request.Builder().url(URL).header("Authorization", "Bearer ${config.apiKey}").build()
        synchronized(lock) { openCalls.clear(); working = false; wanted = false; dropped = false }
        ws = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "WS opened (${config.model.id}, ${config.openaiLive})")
                webSocket.send(JSONObject().put("type", "session.start").put("session", session(config, tier)).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== ws) return
                val event = try { JSONObject(text) } catch (_: org.json.JSONException) { return }
                onEvent(event)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== ws) return
                ws = null
                connected.set(false)
                val why = SecretRedactor.redactErrorMessage(t.message ?: t.javaClass.simpleName, config.extraSecretsProvider())
                Log.e(TAG, "WS failure (${response?.code}): $why")
                if (!closedByUser.get()) listener.onError(AppStrings.wsErrorMsg("${config.model.displayName} ${response?.code ?: ""}".trim(), why, config.uiLanguageProvider()))
            }

            /** Without an answer to the server's goodbye, [onClosed] never comes. */
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return
                ws = null
                connected.set(false)
                val why = SecretRedactor.redactErrorMessage(reason, config.extraSecretsProvider())
                Log.i(TAG, "WS closed: $code / $why")
                if (!closedByUser.get()) listener.onClosed(why.ifBlank { AppStrings.wsClosedMsg(code.toString(), config.uiLanguageProvider()) })
            }
        })
    }

    private fun onEvent(event: JSONObject) {
        when (event.optString("type")) {
            "session.started" -> if (connected.compareAndSet(false, true)) listener.onConnected(event.optJSONObject("session")?.optString("id"))
            "session.output_audio.delta" -> onAudio(event.optString("delta"))
            "session.input_transcript.delta" -> {
                answered = false
                synchronized(lock) { dropped = false }
                listener.onTranscript("user", event.optString("delta"), true)
            }
            "session.output_transcript.delta" -> if (!answered) listener.onTranscript("model", event.optString("delta"), true)
            "session.delegation.created" -> listener.onStatusChanged("in_progress")
            "response.event" -> event.optJSONObject("event")?.let(::onWork)
            "session.usage.updated" -> event.optJSONObject("usage")?.let { Log.i(TAG, "Voice so far: ${it.optInt("seconds")} s") }
            "session.closed" -> {
                Log.i(TAG, "Session closed: ${event.optString("reason")}")
                if (!closedByUser.get()) {
                    connected.set(false)
                    ws = null
                    listener.onClosed(AppStrings.wsClosedMsg(event.optString("reason"), config.uiLanguageProvider()))
                }
            }
            "error" -> event.optJSONObject("error")?.let(::onServerError)
        }
    }

    /** What the second model does. */
    private fun onWork(event: JSONObject) {
        when (event.optString("type")) {
            "response.created" -> {
                synchronized(lock) { working = true }
                listener.onStatusChanged("in_progress")
            }
            "response.output_item.done" -> {
                val item = event.optJSONObject("item") ?: return
                when (item.optString("type")) {
                    "function_call" -> onCall(item)
                    "message" -> textOf(item).takeIf { it.isNotBlank() }?.let {
                        if (!synchronized(lock) { dropped }) listener.onTranscript("model", it, true)
                        answered = true
                    }
                }
            }
            "response.completed", "response.incomplete", "response.failed" -> {
                val response = event.optJSONObject("response")
                usageOf(response)?.let { Log.i(TAG, "Usage: $it") }
                val over = synchronized(lock) {
                    working = false
                    openCalls.isEmpty() && !wanted
                }
                if (event.optString("type") == "response.failed") {
                    val error = response?.optJSONObject("error")
                    onServerError(error ?: JSONObject().put("message", "The backend gave no answer."))
                    return
                }
                continueIfReady()
                if (over) listener.onStatusChanged("idle")
            }
        }
    }

    private fun onCall(item: JSONObject) {
        val id = item.optString("call_id")
        val name = item.optString("name")
        if (id.isEmpty() || name.isEmpty()) return
        val ignore = synchronized(lock) { if (!dropped) openCalls.add(id); dropped }
        if (ignore) return sendItem(output(id, CANCELLED, null))
        val args = try { JSONObject(item.optString("arguments").ifBlank { "{}" }) } catch (_: org.json.JSONException) { JSONObject() }
        listener.onToolCall(ToolCallRequest(id, name, args))
    }

    private fun onServerError(error: JSONObject) {
        val code = error.optString("code")
        val why = SecretRedactor.redactErrorMessage(error.optString("message").ifBlank { code }, config.extraSecretsProvider())
        Log.e(TAG, "Server error [$code]: $why")
        if (tier == "ultrafast" && (code == "responses_validation_failed" || why.contains("tier", true) || why.contains("ultrafast", true))) {
            // Not every project may use the fastest service. The next fastest does the same work.
            tier = "priority"
            Log.i(TAG, "Falling back to $tier")
            send(JSONObject().put("type", "session.update").put("session", JSONObject().put("delegation",
                JSONObject().put("type", "responses").put("responses", JSONObject().put("service_tier", tier)))))
            if (synchronized(lock) { !working }) return wantAnswer()
            return
        }
        val shown = AppStrings.wsErrorMsg("OpenAI $code".trim(), why, config.uiLanguageProvider())
        when {
            !connected.get() || code in ENDING -> listener.onError(shown)
            code == "tool_outputs_required" || code == "function_call_outputs_required" -> synchronized(lock) { wanted = true }
            else -> {
                synchronized(lock) { working = false }
                listener.onTurnFailed(shown)
            }
        }
    }

    private fun onAudio(base64: String) {
        if (base64.isEmpty()) return
        listener.onAudioOutput(Base64.decode(base64, Base64.DEFAULT))
        // The end of speech is not announced; silence is.
        val at = System.nanoTime()
        lastAudioAt = at
        try {
            timer.schedule(SPEECH_PAUSE_MS) { if (lastAudioAt == at) listener.onAudioOutputFinished() }
        } catch (_: IllegalStateException) { /* the session has just ended */ }
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray) {
        if (!connected.get() || pcm16kBytes.isEmpty()) return
        val audio = Base64.encodeToString(OpenAIRealtimeClient.resample16kTo24k(pcm16kBytes), Base64.NO_WRAP)
        send(JSONObject().put("type", "session.input_audio.append").put("audio", audio))
    }

    /** GPT-Live takes video over WebRTC only. The newest frame goes along with typed words; everything else the tools show. */
    override fun sendVideoFrame(jpegBytes: ByteArray) {
        latestFrame = jpegBytes
    }

    override fun clearVideoFrame() {
        latestFrame = null
    }

    override fun sendTextTurn(text: String): Boolean {
        if (!connected.get()) return false
        answered = false
        synchronized(lock) { dropped = false }
        val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", text))
        latestFrame?.let { content.put(image(it)) }
        latestFrame = null
        sendItem(JSONObject().put("type", "message").put("role", "user").put("content", content))
        wantAnswer()
        return true
    }

    override fun sendToolResult(outcome: ToolCallOutcome) {
        // A call that was cancelled has been answered already.
        if (!synchronized(lock) { openCalls.remove(outcome.callId) }) return
        sendItem(output(outcome.callId, outcome.resultJson.toString(), outcome.inlineJpegBytes))
        wantAnswer()
    }

    private fun wantAnswer() {
        synchronized(lock) { wanted = true }
        continueIfReady()
    }

    private fun continueIfReady() {
        val go = synchronized(lock) {
            (wanted && !working && openCalls.isEmpty() && connected.get()).also { if (it) { wanted = false; working = true } }
        }
        if (go) send(JSONObject().put("type", "response.create"))
    }

    /** There is no cancel command. What still comes is ignored, and open calls are answered so that the next request can start. */
    override fun cancelTurn() {
        val open = synchronized(lock) {
            wanted = false
            dropped = working
            openCalls.toList().also { openCalls.clear() }
        }
        open.forEach { sendItem(output(it, CANCELLED, null)) }
    }

    override fun disconnect(cleanComplete: Boolean) {
        closedByUser.set(true)
        connected.set(false)
        val socket = ws
        ws = null
        socket?.send(JSONObject().put("type", "session.close").toString())
        socket?.close(1000, "user_stop")
        timer.cancel()
        okHttp.dispatcher.executorService.shutdown()
    }

    override fun isConnected(): Boolean = connected.get()

    private fun send(event: JSONObject) {
        ws?.send(event.toString())
    }

    private fun sendItem(item: JSONObject) = send(JSONObject().put("type", "response.item.create").put("item", item))

    companion object {
        private const val TAG = "OpenAILiveClient"
        private const val URL = "wss://api.openai.com/v1/live/sessions"
        private const val SPEECH_PAUSE_MS = 700L
        private const val CANCELLED = "{\"ok\":false,\"error\":\"The user stopped this.\"}"
        private val ENDING = setOf("invalid_api_key", "insufficient_quota", "model_not_found", "session_expired", "billing_hard_limit_reached")

        private const val VOICE_RULES =
            "You are the voice of SkyPilot, an assistant that operates this Android phone for its owner. You cannot see or touch the phone; " +
                "the backend can. Hand over every request that concerns the phone, its apps, its screen or the owner's things at once, without " +
                "asking back first. While it works, say nothing or at most three words. When it has finished, tell the result in one short " +
                "sentence. Never say that something is done before the backend says so. Answer small talk yourself. Speak the owner's language."
        private const val BACKEND_RULES = "\n\nYour written answer is read aloud by a voice model: one short sentence, no lists, no markdown."

        internal fun session(config: LiveSessionConfig, tier: String): JSONObject {
            val tools = ToolDefinitions.toOpenAiRealtimeToolsJson()
            for (i in 0 until tools.length()) tools.getJSONObject(i).put("strict", false) // most parameters are optional
            val responses = JSONObject()
                .put("model", config.openaiLive.backend)
                .put("instructions", config.systemInstruction + BACKEND_RULES)
                .put("tools", tools)
                .put("tool_choice", "auto")
                .put("parallel_tool_calls", true)
                .put("service_tier", tier)
                .put("reasoning", JSONObject().put("effort", config.openaiLive.effort))
                .put("text", JSONObject().put("verbosity", "low"))
            return JSONObject()
                .put("model", config.model.id)
                .put("instructions", VOICE_RULES)
                .put("speech_eagerness", "high")
                .put("audio", JSONObject()
                    .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                    .put("output", JSONObject().put("voice", config.openaiVoiceName.trim().ifBlank { "marin" })))
                .put("delegation", JSONObject().put("type", "responses").put("responses", responses))
        }

        private fun image(jpeg: ByteArray) = JSONObject().put("type", "input_image").put("detail", "high")
            .put("image_url", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))

        private fun output(callId: String, result: String, picture: ByteArray?): JSONObject {
            val item = JSONObject().put("type", "function_call_output").put("call_id", callId)
            return if (picture == null) item.put("output", result)
            else item.put("output", JSONArray().put(JSONObject().put("type", "input_text").put("text", result)).put(image(picture)))
        }

        internal fun textOf(message: JSONObject): String {
            val parts = message.optJSONArray("content") ?: return ""
            return (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text").orEmpty() }.trim()
        }

        internal fun usageOf(response: JSONObject?): String? = response?.optJSONObject("usage")?.let {
            "in ${it.optInt("input_tokens")}, cached ${it.optJSONObject("input_tokens_details")?.optInt("cached_tokens") ?: 0}, out ${it.optInt("output_tokens")}"
        }
    }
}
