package com.skypilot.agent.live

import android.util.Base64
import android.util.Log
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Native WebSocket client for Gemini 4 Live via BidiGenerateContent (v1beta).
 * Supports:
 * - Fast default (MINIMAL) & background reasoning (LOW/MEDIUM/HIGH)
 * - NON_BLOCKING async function calling + inline JPEG screenshots inside functionResponse parts
 * - Proactive Video & live 1 FPS video streaming
 * - Context window compression + automatic session resumption on GoAway
 */
class BidiLiveClient(
    private val config: LiveSessionConfig,
    private val listener: LiveSessionListener
) : LiveSessionClient {

    private val okHttp = SecureHttpClient.buildWebSocketClient()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connected = AtomicBoolean(false)
    private val closedByUser = AtomicBoolean(false)
    private val lastVideoSentAt = AtomicLong(0L)
    private val socketLock = Any()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var resumptionHandle: String? = null

    @Volatile
    private var searchAllowed = true

    @Volatile
    private var pendingReconnectJob: Job? = null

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
        openWebSocket(resumeHandle = null)
    }

    override fun hasResumableSession(): Boolean =
        !closedByUser.get() && !resumptionHandle.isNullOrBlank()

    override fun reconnectWithResume(): Boolean {
        val handle = resumptionHandle
        if (closedByUser.get() || handle.isNullOrBlank()) return false
        Log.i(TAG, "Resuming Bidi session with saved handle")
        cancelPendingReconnect()
        connected.set(false)
        val oldWs = detachCurrentSocket()
        try {
            oldWs?.close(1000, "resume")
        } catch (_: Throwable) {}
        openWebSocket(resumeHandle = handle)
        return true
    }

    private fun openWebSocket(resumeHandle: String?) {
        if (closedByUser.get()) return
        // Pass API key strictly in the HTTP header — never in query parameters where proxies/logs capture it.
        val request = Request.Builder()
            .url(WS_BASE)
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
                    Log.i(TAG, "Bidi WS opened (${config.model.id}), resume=${resumeHandle != null}")
                    sendSetup(webSocket, resumeHandle)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!isCurrentSocket(webSocket)) return
                    handleMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!isCurrentSocket(webSocket)) return
                    handleMessage(bytes.utf8())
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
                    Log.e(TAG, "Bidi WS failure ($code): $msg")
                    connected.set(false)
                    if (!closedByUser.get()) {
                        val tag = if (code != null) "${config.model.displayName} $code" else config.model.displayName
                        listener.onError(AppStrings.wsErrorMsg(tag, msg, config.uiLanguageProvider()))
                    }
                }

                /** The server says goodbye and waits for ours. Without an answer [onClosed] never comes and the app waits in silence. */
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
                    Log.i(TAG, "Bidi WS closed: $code / $safeReason")
                    val beforeStart = !connected.getAndSet(false)
                    if (beforeStart && searchAllowed && config.googleSearchEnabled && safeReason.contains("quota", ignoreCase = true) && !closedByUser.get()) {
                        // Google search is not part of the free tier of this model. The phone works just as well without it.
                        Log.i(TAG, "Trying again without Google search")
                        searchAllowed = false
                        openWebSocket(resumeHandle = null)
                        return
                    }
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

    private fun sendSetup(webSocket: WebSocket, resumeHandle: String?) {
        webSocket.send(JSONObject().put("setup", setup(resumeHandle)).toString())
    }

    internal fun setup(resumeHandle: String?): JSONObject {
        val genConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))

        if (config.thinkingLevel != ThinkingLevel.MINIMAL) {
            genConfig.put(
                "thinkingConfig",
                JSONObject().put("thinkingLevel", config.thinkingLevel.wireValue.uppercase())
            )
        } else {
            genConfig.put(
                "thinkingConfig",
                JSONObject().put("thinkingLevel", "MINIMAL")
            )
        }

        if (config.voiceName.isNotBlank()) {
            val speechConfig = JSONObject().put(
                "voiceConfig",
                JSONObject().put(
                    "prebuiltVoiceConfig",
                    JSONObject().put("voiceName", config.voiceName)
                )
            )
            if (config.languageCode.isNotBlank() && config.languageCode != "auto") {
                speechConfig.put("languageCode", config.languageCode)
            }
            genConfig.put("speechConfig", speechConfig)
        }

        val setup = JSONObject()
            .put("model", "models/${config.model.id}")
            .put("generationConfig", genConfig)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", config.systemInstruction)))
            )
            .put(
                "tools",
                ToolDefinitions.toBidiToolsJson(
                    includeGoogleSearch = config.googleSearchEnabled && searchAllowed,
                    nonBlocking = true
                )
            )
            .put(
                "contextWindowCompression",
                JSONObject().put("slidingWindow", JSONObject())
            )

        val resumptionObj = JSONObject()
        if (!resumeHandle.isNullOrBlank()) {
            resumptionObj.put("handle", resumeHandle)
        }
        setup.put("sessionResumption", resumptionObj)

        if (config.proactiveVideo) {
            setup.put("proactivity", JSONObject().put("proactiveVideo", true))
        }

        return setup
    }

    private fun handleMessage(raw: String) {
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }

        obj.optJSONObject("error")?.let { errObj ->
            val code = errObj.optString("code")
            val rawMsg = errObj.optString("message")
                .ifBlank { errObj.optString("status") }
                .ifBlank { raw.take(240) }
            val msg = SecretRedactor.redactErrorMessage(rawMsg, config.extraSecretsProvider())
            val errMsg = if (code.isNotBlank()) "[$code] $msg" else msg
            Log.e(TAG, "Bidi server error: $errMsg")
            connected.set(false)
            listener.onError(AppStrings.wsErrorMsg("Bidi", errMsg, config.uiLanguageProvider()))
            return
        }

        if (obj.has("setupComplete")) {
            connected.set(true)
            listener.onConnected(resumptionHandle)
            return
        }

        obj.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            val newHandle = upd.optString("newHandle")
            if (newHandle.isNotBlank()) {
                resumptionHandle = newHandle
            }
        }

        obj.optJSONObject("goAway")?.let {
            Log.w(TAG, "Bidi GoAway received, resuming with handle=${resumptionHandle != null}")
            listener.onReconnecting(
                AppStrings.wsReconnectingMsg(config.model.displayName, config.uiLanguageProvider())
            )
            val handle = resumptionHandle
            val oldWs = detachCurrentSocket()
            connected.set(false)
            try {
                oldWs?.close(1000, "go_away_resume")
            } catch (_: Throwable) {}
            if (!closedByUser.get()) {
                synchronized(socketLock) {
                    pendingReconnectJob?.cancel()
                    pendingReconnectJob = scope.launch {
                        delay(300)
                        if (!closedByUser.get()) openWebSocket(resumeHandle = handle)
                    }
                }
            }
            return
        }

        obj.optJSONObject("toolCall")?.let { tc ->
            val calls = tc.optJSONArray("functionCalls")
            if (calls != null) {
                for (i in 0 until calls.length()) {
                    val fc = calls.optJSONObject(i) ?: continue
                    val id = fc.optString("id")
                    val name = fc.optString("name")
                    val args = fc.optJSONObject("args") ?: JSONObject()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        listener.onToolCall(ToolCallRequest(id, name, args))
                    } else {
                        Log.w(TAG, "Tool call without id or name skipped")
                    }
                }
            }
        }

        obj.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted", false)) {
                listener.onInterrupted()
            }

            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inline = part.optJSONObject("inlineData")
                    val b64 = inline?.optString("data").orEmpty()
                    if (b64.isNotEmpty()) {
                        listener.onAudioOutput(Base64.decode(b64, Base64.DEFAULT))
                    }
                }
            }

            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                listener.onTranscript("user", it, true)
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                listener.onTranscript("model", it, true)
            }

            val turnComplete = sc.optBoolean("turnComplete", false)
            if (turnComplete) {
                listener.onAudioOutputFinished()
            }
            // While it thinks, every spoken remark on the way ends with turnComplete; only the status says when the work is over.
            val status = sc.optString("interactionStatus").uppercase()
            when {
                status.endsWith("IDLE") -> listener.onStatusChanged("idle")
                status.endsWith("IN_PROGRESS") -> listener.onStatusChanged("in_progress")
                turnComplete && config.thinkingLevel == ThinkingLevel.MINIMAL -> listener.onStatusChanged("idle")
            }
        }
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray) {
        if (!connected.get()) return
        val b64 = Base64.encodeToString(pcm16kBytes, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000")
                    .put("data", b64)
            )
        )
        ws?.send(payload.toString())
    }

    override fun sendVideoFrame(jpegBytes: ByteArray) {
        if (!connected.get()) return
        val now = System.currentTimeMillis()
        if (now - lastVideoSentAt.get() < 950) return
        lastVideoSentAt.set(now)
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "video",
                JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", b64)
            )
        )
        ws?.send(payload.toString())
    }

    override fun sendTextTurn(text: String): Boolean {
        if (!connected.get()) return false
        val turn = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", text)))
        val payload = JSONObject().put(
            "clientContent",
            JSONObject()
                .put("turns", JSONArray().put(turn))
                .put("turnComplete", true)
        )
        return ws?.send(payload.toString()) == true
    }

    override fun sendToolResult(outcome: ToolCallOutcome) = sendToolResults(listOf(outcome))

    /** In one message: after the first answer alone the model starts to talk and act again, and repeats the steps still unanswered. */
    override fun sendToolResults(outcomes: List<ToolCallOutcome>) {
        if (!connected.get() || outcomes.isEmpty()) return
        val responses = JSONArray().apply { outcomes.forEach { put(functionResponse(it)) } }
        ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
    }

    private fun functionResponse(outcome: ToolCallOutcome): JSONObject {
        val fnResp = JSONObject()
            .put("id", outcome.callId)
            .put("name", outcome.name)
            .put("response", JSONObject().put("result", outcome.resultJson))

        // Embed fresh screen JPEG directly inside functionResponse.parts so model never hallucinates stale frames
        outcome.inlineJpegBytes?.let { jpeg ->
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            fnResp.put(
                "parts",
                JSONArray().put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64)
                    )
                )
            )
            lastVideoSentAt.set(System.currentTimeMillis())
        }

        return fnResp
    }

    override fun disconnect(cleanComplete: Boolean) {
        closedByUser.set(true)
        cancelPendingReconnect()
        val socket = detachCurrentSocket()
        try {
            socket?.close(1000, "user_stop")
        } catch (_: Throwable) {}
        connected.set(false)
        scope.cancel()
        okHttp.dispatcher.executorService.shutdown()
    }

    override fun isConnected(): Boolean = connected.get()

    companion object {
        private const val TAG = "BidiLiveClient"
        internal const val WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
