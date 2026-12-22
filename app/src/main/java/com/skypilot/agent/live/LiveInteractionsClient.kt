package com.skypilot.agent.live

import android.util.Base64
import android.util.Log
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Native WebSocket client for Google's Live Interactions API:
 *   wss://generativelanguage.googleapis.com/v1beta/interactions/live
 *
 * Supports:
 * - gemini-live-1 (turn-based + barge-in + 70+ languages + text turns + async tools)
 * - gemini-live-duplex-1 (full-duplex audio+video 1 FPS + continuous zero-PCM keepalive + async tools)
 * - Automatic seamless reconnection via interaction.connect on interaction.requires_reconnection
 */
class LiveInteractionsClient(
    private val config: LiveSessionConfig,
    private val listener: LiveSessionListener
) : LiveSessionClient {

    private val okHttp = SecureHttpClient.buildWebSocketClient()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connected = AtomicBoolean(false)
    private val closedByUser = AtomicBoolean(false)
    private val lastAudioSentAt = AtomicLong(0L)
    private val lastVideoSentAt = AtomicLong(0L)
    private val socketLock = Any()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var interactionId: String? = null

    private var keepaliveJob: Job? = null
    @Volatile
    private var pendingReconnectJob: Job? = null
    private val transcripts = ConcurrentHashMap<String, TranscriptBuffer>()

    private data class TranscriptBuffer(val source: String, val sb: StringBuilder = StringBuilder())

    private fun cancelPendingReconnect() {
        synchronized(socketLock) {
            pendingReconnectJob?.cancel()
            pendingReconnectJob = null
        }
    }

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
        cancelPendingReconnect()
        openWebSocket(reconnectToId = null)
    }

    override fun hasResumableSession(): Boolean =
        !closedByUser.get() && !interactionId.isNullOrBlank()

    override fun reconnectWithResume(): Boolean {
        val id = interactionId
        if (closedByUser.get() || id.isNullOrBlank()) return false
        Log.i(TAG, "Resuming LiveInteractions session id=$id")
        cancelPendingReconnect()
        stopKeepalive()
        connected.set(false)
        val oldWs = detachCurrentSocket()
        try {
            oldWs?.close(1000, "resume")
        } catch (_: Throwable) {}
        openWebSocket(reconnectToId = id)
        return true
    }

    private fun openWebSocket(reconnectToId: String?) {
        if (closedByUser.get()) return
        val request = Request.Builder()
            .url(WS_URL)
            .header("x-goog-api-key", config.apiKey)
            .build()

        val stale = detachCurrentSocket()
        try {
            stale?.close(1000, "replaced")
        } catch (_: Throwable) {}

        synchronized(socketLock) {
            if (closedByUser.get()) return
            ws = okHttp.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!isCurrentSocket(webSocket)) {
                        try { webSocket.close(1000, "stale") } catch (_: Throwable) {}
                        return
                    }
                    Log.i(TAG, "WS opened (${config.model.id}), reconnect=$reconnectToId")
                    if (reconnectToId != null) {
                        val connectMsg = JSONObject()
                            .put("event_type", "interaction.connect")
                            .put("id", reconnectToId)
                        webSocket.send(connectMsg.toString())
                    } else {
                        sendCreatePayload(webSocket)
                    }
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
                    Log.e(TAG, "WS failure ($code): $msg")
                    connected.set(false)
                    stopKeepalive()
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
                    Log.i(TAG, "WS closed: $code / $safeReason")
                    connected.set(false)
                    stopKeepalive()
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

    private fun sendCreatePayload(webSocket: WebSocket) {
        val effectiveThinking = config.thinkingLevel.effectiveFor(config.model)

        val audioConfig = JSONObject()
            .put("input_stream", "audio/pcm;rate=16000")
        if (config.model == LiveModel.GEMINI_LIVE_1) {
            audioConfig.put("vad_mode", "auto")
        }

        val genConfig = JSONObject()
            .put("thinking_level", effectiveThinking.wireValue)
            .put("audio_config", audioConfig)

        if (config.voiceName.isNotBlank()) {
            val speechObj = JSONObject().put("voice", config.voiceName)
            if (config.languageCode.isNotBlank() && config.languageCode != "auto") {
                // Duplex 1 is optimized for English; only pin language when explicitly chosen or on Live 1
                if (config.model != LiveModel.GEMINI_LIVE_DUPLEX_1 || config.languageCode.startsWith("en")) {
                    speechObj.put("language", config.languageCode)
                }
            }
            genConfig.put("speech_config", JSONArray().put(speechObj))
        }

        val createEvent = JSONObject()
            .put("event_type", "interaction.create")
            .put("model", config.model.id)
            .put("store", false)
            .put("system_instruction", config.systemInstruction)
            .put("tools", ToolDefinitions.toLiveInteractionsToolsJson(config.googleSearchEnabled))
            .put("generation_config", genConfig)

        webSocket.send(createEvent.toString())
    }

    private fun handleServerEvent(raw: String) {
        val ev = try {
            JSONObject(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Non-JSON frame ignored")
            return
        }

        when (val type = ev.optString("event_type")) {
            "interaction.created" -> {
                interactionId = ev.optString("interaction_id").ifBlank { null }
                connected.set(true)
                lastAudioSentAt.set(System.currentTimeMillis())
                startDuplexKeepaliveIfNeeded()
                listener.onConnected(interactionId)
            }

            "interaction.connected" -> {
                connected.set(true)
                lastAudioSentAt.set(System.currentTimeMillis())
                startDuplexKeepaliveIfNeeded()
                listener.onConnected(interactionId)
            }

            "output.audio.append" -> {
                val b64 = ev.optString("data")
                if (b64.isNotEmpty()) {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    listener.onAudioOutput(bytes)
                }
            }

            "output.audio.stop" -> {
                listener.onAudioOutputFinished()
            }

            "output.transcript.start" -> {
                val id = ev.optString("transcript_id")
                val source = ev.optString("source", "model")
                if (id.isNotEmpty()) {
                    transcripts[id] = TranscriptBuffer(source)
                }
            }

            "output.transcript.delta" -> {
                val id = ev.optString("transcript_id")
                val delta = ev.optString("text")
                val kind = ev.optString("transcription_type", "final")
                if (id.isNotEmpty() && delta.isNotEmpty() && kind != "interim") {
                    transcripts[id]?.sb?.append(delta)
                }
            }

            "output.transcript.stop" -> {
                val id = ev.optString("transcript_id")
                val buf = transcripts.remove(id)
                val full = buf?.sb?.toString()?.trim().orEmpty()
                if (full.isNotEmpty()) {
                    listener.onTranscript(buf?.source ?: "model", full, true)
                }
            }

            "output.interrupted" -> {
                listener.onInterrupted()
            }

            "function_call" -> {
                val callId = ev.optString("call_id")
                val name = ev.optString("name")
                val args = ev.optJSONObject("arguments") ?: JSONObject()
                if (callId.isNotEmpty() && name.isNotEmpty()) {
                    listener.onToolCall(ToolCallRequest(callId, name, args))
                }
            }

            "interaction.status_update" -> {
                val st = ev.optString("status")
                if (st.isNotEmpty()) {
                    listener.onStatusChanged(st)
                }
            }

            "interaction.requires_reconnection" -> {
                val id = interactionId
                Log.w(TAG, "Server requested reconnection for $id")
                listener.onReconnecting(
                    AppStrings.wsReconnectingMsg(config.model.displayName, config.uiLanguageProvider())
                )
                stopKeepalive()
                connected.set(false)
                val oldWs = detachCurrentSocket()
                try {
                    oldWs?.send(JSONObject().put("event_type", "interaction.disconnect").toString())
                } catch (_: Throwable) {}
                try {
                    oldWs?.close(1000, "reconnecting")
                } catch (_: Throwable) {}
                if (id != null && !closedByUser.get()) {
                    synchronized(socketLock) {
                        pendingReconnectJob?.cancel()
                        pendingReconnectJob = scope.launch {
                            delay(300)
                            if (!closedByUser.get()) {
                                openWebSocket(reconnectToId = id)
                            }
                        }
                    }
                }
            }

            "interaction.completed", "interaction.cancelled" -> {
                interactionId = null
                connected.set(false)
                stopKeepalive()
                cancelPendingReconnect()
                val oldWs = detachCurrentSocket()
                try {
                    oldWs?.close(1000, "session_ended")
                } catch (_: Throwable) {}
                listener.onClosed(AppStrings.wsEndedMsg(type, config.uiLanguageProvider()))
            }

            "error" -> {
                val errObj = ev.optJSONObject("error")
                val code = errObj?.optString("code").orEmpty()
                val rawMsg = errObj?.optString("message").orEmpty().ifBlank { raw.take(240) }
                val msg = SecretRedactor.redactErrorMessage(rawMsg, config.extraSecretsProvider())
                Log.e(TAG, "Server error [$code]: $msg")
                val tag = if (code.isNotBlank()) "Gemini $code" else "Gemini"
                listener.onError(AppStrings.wsErrorMsg(tag, msg, config.uiLanguageProvider()))
            }

            else -> {
                // output.audio.start, step.*, usage_update — safely ignored
            }
        }
    }

    /**
     * Gemini Live Duplex 1 over WebSocket MUST receive continuous 16 kHz PCM
     * chunks every 100-500 ms (zero-PCM silence when muted/idle) so inference
     * does not stall or trigger the 60s session_idle_timeout.
     */
    private fun startDuplexKeepaliveIfNeeded() {
        stopKeepalive()
        if (config.model != LiveModel.GEMINI_LIVE_DUPLEX_1) return
        val silentChunkB64 = Base64.encodeToString(ByteArray(3200), Base64.NO_WRAP) // 100ms @ 16kHz 16-bit mono
        keepaliveJob = scope.launch {
            while (isActive && connected.get() && !closedByUser.get()) {
                delay(200)
                val elapsed = System.currentTimeMillis() - lastAudioSentAt.get()
                if (elapsed >= 190) {
                    val msg = JSONObject()
                        .put("event_type", "input.audio.append")
                        .put("data", silentChunkB64)
                    ws?.send(msg.toString())
                    lastAudioSentAt.set(System.currentTimeMillis())
                }
            }
        }
    }

    private fun stopKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = null
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray) {
        if (!connected.get()) return
        val b64 = Base64.encodeToString(pcm16kBytes, Base64.NO_WRAP)
        val msg = JSONObject()
            .put("event_type", "input.audio.append")
            .put("data", b64)
        ws?.send(msg.toString())
        lastAudioSentAt.set(System.currentTimeMillis())
    }

    override fun sendVideoFrame(jpegBytes: ByteArray) {
        if (!connected.get()) return
        val now = System.currentTimeMillis()
        // Live Interactions API enforces <= 1 FPS per stream_id
        if (now - lastVideoSentAt.get() < 950) return
        lastVideoSentAt.set(now)
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val msg = JSONObject()
            .put("event_type", "input.video.append")
            .put("mime_type", "image/jpeg")
            .put("data", b64)
        ws?.send(msg.toString())
    }

    override fun sendTextTurn(text: String): Boolean {
        if (!connected.get()) return false
        if (config.model == LiveModel.GEMINI_LIVE_DUPLEX_1) {
            // Duplex 1 does not accept mid-session discrete text turns
            return false
        }
        val contentArr = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", text)
        )
        val msg = JSONObject()
            .put("event_type", "input")
            .put("content", contentArr)
        return ws?.send(msg.toString()) == true
    }

    override fun sendToolResult(outcome: ToolCallOutcome) {
        if (!connected.get()) return
        // If tool produced a fresh screenshot, push it right before the tool result so the model sees it immediately
        outcome.inlineJpegBytes?.let { jpeg ->
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            ws?.send(
                JSONObject()
                    .put("event_type", "input.video.append")
                    .put("mime_type", "image/jpeg")
                    .put("data", b64)
                    .toString()
            )
            lastVideoSentAt.set(System.currentTimeMillis())
        }

        val msg = JSONObject()
            .put("event_type", "function_result")
            .put("call_id", outcome.callId)
            .put("name", outcome.name)
            .put("is_error", outcome.isError)
            .put("result", outcome.resultJson)
        ws?.send(msg.toString())
    }

    override fun disconnect(cleanComplete: Boolean) {
        closedByUser.set(true)
        cancelPendingReconnect()
        stopKeepalive()
        val socket = detachCurrentSocket()
        if (socket != null) {
            if (connected.get() && cleanComplete) {
                try {
                    socket.send(JSONObject().put("event_type", "interaction.complete").toString())
                } catch (_: Exception) {}
            }
            try {
                socket.close(1000, "user_stop")
            } catch (_: Throwable) {}
        }
        connected.set(false)
        scope.cancel()
        okHttp.dispatcher.executorService.shutdown()
    }

    override fun isConnected(): Boolean = connected.get()

    companion object {
        private const val TAG = "LiveInteractionsClient"
        private const val WS_URL = "wss://generativelanguage.googleapis.com/v1beta/interactions/live"
    }
}
