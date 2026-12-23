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
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Native WebSocket client for OpenAI Realtime API (`gpt-realtime` / `gpt-realtime-mini`):
 *   wss://api.openai.com/v1/realtime?model=<model_id>
 *
 * Key architecture features (surpassing Skydive / Freefall on mobile):
 * - Header-only Bearer authentication over hardened TLS (no redirects, no query keys).
 * - Built-in 16 kHz -> 24 kHz PCM16 linear resampler for mic uplink; native 24 kHz PCM16 downlink.
 * - Rolling visual frame context via `conversation.item.create` (`input_image`) + automatic
 *   `conversation.item.delete` keeping at most 2 screen frames in memory so sessions never bloat.
 * - Full tool calling (`response.output_item.done` -> `function_call_output` + coalesced `response.create`).
 * - Instant barge-in cancellation on `input_audio_buffer.speech_started`.
 */
class OpenAIRealtimeClient(
    private val config: LiveSessionConfig,
    private val listener: LiveSessionListener
) : LiveSessionClient {

    private val okHttp = SecureHttpClient.buildWebSocketClient()
    private val connected = AtomicBoolean(false)
    private val closedByUser = AtomicBoolean(false)
    private val lastVideoSentAt = AtomicLong(0L)
    private val socketLock = Any()
    private val imageLock = Any()
    private val imageItemIds = ArrayDeque<String>()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var sessionId: String? = null

    private val turnLock = Any()
    private val unansweredCalls = HashSet<String>()
    private var responseActive = false
    private var responseWanted = false

    private fun isCurrentSocket(webSocket: WebSocket): Boolean =
        synchronized(socketLock) { webSocket === ws }

    private fun detachCurrentSocket(): WebSocket? =
        synchronized(socketLock) {
            val cur = ws
            ws = null
            cur
        }

    override fun connect() {
        closedByUser.set(false)
        openWebSocket()
    }

    private fun openWebSocket() {
        if (closedByUser.get()) return
        val modelId = config.model.id
        val url = "$WS_BASE?model=$modelId"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.apiKey}")
            .build()

        val stale = detachCurrentSocket()
        try {
            stale?.close(1000, "replaced")
        } catch (_: Throwable) {}

        synchronized(imageLock) {
            imageItemIds.clear()
        }
        synchronized(turnLock) {
            unansweredCalls.clear()
            responseActive = false
            responseWanted = false
        }

        synchronized(socketLock) {
            if (closedByUser.get()) return
            ws = okHttp.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!isCurrentSocket(webSocket)) {
                        try { webSocket.close(1000, "stale") } catch (_: Throwable) {}
                        return
                    }
                    Log.i(TAG, "OpenAI Realtime WS opened ($modelId)")
                    sendSessionUpdate(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!isCurrentSocket(webSocket)) return
                    handleServerEvent(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!isCurrentSocket(webSocket)) return
                    handleServerEvent(bytes.utf8())
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val isCurrent = synchronized(socketLock) {
                        if (webSocket !== ws) false
                        else {
                            ws = null
                            true
                        }
                    }
                    if (!isCurrent) return
                    val code = response?.code
                    val rawMsg = t.message ?: t.javaClass.simpleName
                    val msg = SecretRedactor.redactErrorMessage(rawMsg, config.extraSecretsProvider())
                    Log.e(TAG, "OpenAI WS failure ($code): $msg")
                    connected.set(false)
                    if (!closedByUser.get()) {
                        val tag = if (code != null) "${config.model.displayName} $code" else config.model.displayName
                        listener.onError(AppStrings.wsErrorMsg(tag, msg, config.uiLanguageProvider()))
                    }
                }

                /** Without an answer to the server's goodbye, [onClosed] never comes. */
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    val isCurrent = synchronized(socketLock) {
                        if (webSocket !== ws) false
                        else {
                            ws = null
                            true
                        }
                    }
                    if (!isCurrent) return
                    val safeReason = SecretRedactor.redactErrorMessage(reason, config.extraSecretsProvider())
                    Log.i(TAG, "OpenAI WS closed: $code / $safeReason")
                    connected.set(false)
                    if (!closedByUser.get()) {
                        val localized = safeReason.ifBlank {
                            AppStrings.wsClosedMsg(code.toString(), config.uiLanguageProvider())
                        }
                        listener.onClosed(localized)
                    }
                }
            })
        }
    }

    private fun sendSessionUpdate(webSocket: WebSocket) {
        val voice = config.openaiVoiceName.trim().ifBlank { "marin" }
        val inputAudio = JSONObject()
            .put(
                "format",
                JSONObject()
                    .put("type", "audio/pcm")
                    .put("rate", 24000)
            )
            .put(
                "turn_detection",
                JSONObject()
                    .put("type", "server_vad")
                    .put("silence_duration_ms", 450)
                    .put("create_response", true)
                    .put("interrupt_response", true)
            )
            .put(
                "transcription",
                JSONObject().put("model", "gpt-4o-mini-transcribe")
            )

        val outputAudio = JSONObject()
            .put(
                "format",
                JSONObject()
                    .put("type", "audio/pcm")
                    .put("rate", 24000)
            )
            .put("voice", voice)

        val session = JSONObject()
            .put("type", "realtime")
            .put("instructions", config.systemInstruction)
            .put("output_modalities", JSONArray().put("audio"))
            .put(
                "audio",
                JSONObject()
                    .put("input", inputAudio)
                    .put("output", outputAudio)
            )
            .put("tools", ToolDefinitions.toOpenAiRealtimeToolsJson())
            .put("tool_choice", "auto")

        val payload = JSONObject()
            .put("type", "session.update")
            .put("session", session)
        webSocket.send(payload.toString())
    }

    private fun handleServerEvent(raw: String) {
        val ev = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }

        when (ev.optString("type")) {
            "session.created" -> {
                sessionId = ev.optJSONObject("session")?.optString("id")?.ifBlank { null }
            }

            "session.updated" -> {
                if (connected.compareAndSet(false, true)) {
                    listener.onConnected(sessionId)
                }
            }

            "input_audio_buffer.speech_started" -> {
                listener.onInterrupted()
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = ev.optString("transcript").trim()
                if (transcript.isNotEmpty()) {
                    listener.onTranscript("user", transcript, true)
                }
            }

            "response.output_audio.delta" -> {
                val b64 = ev.optString("delta")
                if (b64.isNotEmpty()) {
                    try {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        listener.onAudioOutput(bytes)
                    } catch (_: Throwable) {}
                }
            }

            "response.output_audio.done" -> {
                listener.onAudioOutputFinished()
            }

            "response.output_audio_transcript.done",
            "response.audio_transcript.done" -> {
                val transcript = ev.optString("transcript").trim()
                if (transcript.isNotEmpty()) {
                    listener.onTranscript("model", transcript, true)
                }
            }

            "response.output_item.done" -> {
                val item = ev.optJSONObject("item") ?: return
                if (item.optString("type") == "function_call" && item.optString("status") == "completed") {
                    val callId = item.optString("call_id").ifBlank { item.optString("id") }
                    val name = item.optString("name")
                    val argsRaw = item.optString("arguments").ifBlank { "{}" }
                    val args = try {
                        JSONObject(argsRaw)
                    } catch (_: Throwable) {
                        JSONObject()
                    }
                    if (callId.isNotEmpty() && name.isNotEmpty()) {
                        synchronized(turnLock) { unansweredCalls.add(callId) }
                        listener.onToolCall(ToolCallRequest(callId, name, args))
                    }
                }
            }

            "response.created" -> synchronized(turnLock) { responseActive = true }

            "response.done" -> {
                val taskOver = synchronized(turnLock) {
                    responseActive = false
                    unansweredCalls.isEmpty() && !responseWanted
                }
                requestResponseIfReady()
                if (taskOver) listener.onStatusChanged("idle")
            }

            "error" -> {
                val errObj = ev.optJSONObject("error")
                val code = errObj?.optString("code").orEmpty()
                val rawMsg = errObj?.optString("message").orEmpty().ifBlank { raw.take(240) }
                val msg = SecretRedactor.redactErrorMessage(rawMsg, config.extraSecretsProvider())
                // Ignore harmless deletion race if an old image item was already evicted server-side
                if (code == "item_delete_invalid_item_id" || msg.contains("item_not_found", ignoreCase = true)) {
                    return
                }
                Log.e(TAG, "OpenAI Realtime error [$code]: $msg")
                val tag = if (code.isNotBlank()) "OpenAI $code" else "OpenAI"
                val shown = AppStrings.wsErrorMsg(tag, msg, config.uiLanguageProvider())
                when {
                    code == "conversation_already_has_active_response" -> synchronized(turnLock) {
                        responseActive = true
                        responseWanted = true
                    }
                    // A dropped socket arrives through onFailure/onClosed; only errors that end the session belong here.
                    code in SESSION_ENDING_ERRORS || !connected.get() -> listener.onError(shown)
                    else -> {
                        synchronized(turnLock) { responseActive = false }
                        listener.onTurnFailed(shown)
                    }
                }
            }
        }
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray) {
        if (!connected.get() || pcm16kBytes.isEmpty()) return
        val pcm24k = resample16kTo24k(pcm16kBytes)
        val b64 = Base64.encodeToString(pcm24k, Base64.NO_WRAP)
        val payload = JSONObject()
            .put("type", "input_audio_buffer.append")
            .put("audio", b64)
        ws?.send(payload.toString())
    }

    override fun sendVideoFrame(jpegBytes: ByteArray) {
        if (!connected.get() || jpegBytes.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastVideoSentAt.get() < 1600L) return
        pushRollingImageFrame(jpegBytes)
    }

    private fun pushRollingImageFrame(jpegBytes: ByteArray) {
        val socket = ws ?: return
        lastVideoSentAt.set(System.currentTimeMillis())
        val itemId = "img_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

        val item = JSONObject()
            .put("id", itemId)
            .put("type", "message")
            .put("role", "user")
            .put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "input_image")
                        .put("image_url", "data:image/jpeg;base64,$b64")
                )
            )
        socket.send(
            JSONObject()
                .put("type", "conversation.item.create")
                .put("item", item)
                .toString()
        )

        val evictedIds = mutableListOf<String>()
        synchronized(imageLock) {
            imageItemIds.addLast(itemId)
            while (imageItemIds.size > MAX_ROLLING_IMAGES) {
                evictedIds.add(imageItemIds.removeFirst())
            }
        }
        evictedIds.forEach { oldId ->
            socket.send(
                JSONObject()
                    .put("type", "conversation.item.delete")
                    .put("item_id", oldId)
                    .toString()
            )
        }
    }

    override fun sendTextTurn(text: String): Boolean {
        if (!connected.get()) return false
        val socket = ws ?: return false
        val item = JSONObject()
            .put("type", "message")
            .put("role", "user")
            .put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "input_text")
                        .put("text", text)
                )
            )
        val sent = socket.send(
            JSONObject()
                .put("type", "conversation.item.create")
                .put("item", item)
                .toString()
        )
        if (sent) wantResponse()
        return sent
    }

    override fun sendToolResult(outcome: ToolCallOutcome) {
        if (!connected.get()) return
        val socket = ws ?: return
        val outputItem = JSONObject()
            .put("type", "function_call_output")
            .put("call_id", outcome.callId)
            .put("output", outcome.resultJson.toString())
        socket.send(
            JSONObject()
                .put("type", "conversation.item.create")
                .put("item", outputItem)
                .toString()
        )

        outcome.inlineJpegBytes?.let { jpeg ->
            pushRollingImageFrame(jpeg)
        }

        synchronized(turnLock) { unansweredCalls.remove(outcome.callId) }
        wantResponse()
    }

    private fun wantResponse() {
        synchronized(turnLock) { responseWanted = true }
        requestResponseIfReady()
    }

    /** The API allows one response at a time, and only once every tool call of the previous one is answered. */
    private fun requestResponseIfReady() {
        val send = synchronized(turnLock) {
            val ready = responseWanted && !responseActive && unansweredCalls.isEmpty() && connected.get()
            if (ready) {
                responseWanted = false
                responseActive = true
            }
            ready
        }
        if (send) ws?.send(JSONObject().put("type", "response.create").toString())
    }

    override fun cancelTurn() {
        val active = synchronized(turnLock) {
            responseWanted = false
            responseActive
        }
        if (active) ws?.send(JSONObject().put("type", "response.cancel").toString())
    }

    override fun disconnect(cleanComplete: Boolean) {
        closedByUser.set(true)
        val socket = detachCurrentSocket()
        try {
            socket?.close(1000, "user_stop")
        } catch (_: Throwable) {}
        connected.set(false)
        okHttp.dispatcher.executorService.shutdown()
    }

    override fun isConnected(): Boolean = connected.get()

    companion object {
        private const val TAG = "OpenAIRealtimeClient"
        private const val WS_BASE = "wss://api.openai.com/v1/realtime"
        private const val MAX_ROLLING_IMAGES = 2
        private val SESSION_ENDING_ERRORS = setOf(
            "invalid_api_key", "insufficient_quota", "model_not_found", "session_expired"
        )

        /**
         * Linear 16-bit little-endian PCM upsampler from 16 kHz -> 24 kHz (exact 2:3 sample ratio).
         * Keeps audio latency near-zero with zero JNI dependencies.
         */
        fun resample16kTo24k(pcm16k: ByteArray): ByteArray {
            val inSamples = pcm16k.size / 2
            if (inSamples == 0) return ByteArray(0)
            val outSamples = (inSamples * 3) / 2
            val out = ByteArray(outSamples * 2)

            fun readSample(idx: Int): Int {
                val safeIdx = idx.coerceIn(0, inSamples - 1)
                val b0 = pcm16k[safeIdx * 2].toInt() and 0xFF
                val b1 = pcm16k[safeIdx * 2 + 1].toInt()
                return (b1 shl 8) or b0
            }

            fun writeSample(idx: Int, value: Int) {
                val clamped = value.coerceIn(-32768, 32767)
                out[idx * 2] = (clamped and 0xFF).toByte()
                out[idx * 2 + 1] = ((clamped shr 8) and 0xFF).toByte()
            }

            for (i in 0 until outSamples) {
                val srcPos = (i * 2.0) / 3.0
                val idx0 = srcPos.toInt()
                val frac = srcPos - idx0
                val s0 = readSample(idx0)
                val s1 = readSample(idx0 + 1)
                val interp = (s0 + ((s1 - s0) * frac)).toInt()
                writeSample(i, interp)
            }
            return out
        }
    }
}
