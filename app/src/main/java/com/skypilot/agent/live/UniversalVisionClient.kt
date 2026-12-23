package com.skypilot.agent.live

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.util.Log
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Universal Vision + Tool-Calling client supporting:
 * - Anthropic Claude Messages API (`claude-sonnet-4-6`, `claude-haiku-4-5`)
 * - OpenRouter (`https://openrouter.ai/api/v1/chat/completions`, any vision model)
 * - Local / Custom OpenAI-compatible servers (Ollama, LM Studio, vLLM, Groq, DeepSeek, etc.)
 *
 * Uses SkyPilot's exact 39-tool contract + on-device Android SpeechRecognizer & TextToSpeech so
 * non-Realtime providers still deliver a complete hands-free voice + vision phone pilot experience!
 */
class UniversalVisionClient(
    private val context: Context,
    private val config: LiveSessionConfig,
    private val listener: LiveSessionListener
) : LiveSessionClient {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turnMutex = Mutex()

    private val connected = AtomicBoolean(false)
    private val closedByUser = AtomicBoolean(false)
    private val micMuted = AtomicBoolean(false)
    private val isSpeaking = AtomicBoolean(false)
    private val isListeningStt = AtomicBoolean(false)

    @Volatile
    private var latestFrameJpeg: ByteArray? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false

    @Volatile
    private var speechRecognizer: SpeechRecognizer? = null

    private val pendingToolWaiters = ConcurrentHashMap<String, CompletableDeferred<ToolCallOutcome>>()

    // Rolling message history (Anthropic or OpenAI format depending on provider)
    private val history = mutableListOf<JSONObject>()

    /** Parent of the running turn and of any turn queued behind it, so "stop" ends them all. */
    private val turns: Job = SupervisorJob(scope.coroutineContext[Job])

    @Volatile
    private var activeCall: Call? = null

    private val resolvedEndpoint: Pair<Boolean, String> by lazy {
        when (config.model.provider) {
            AiProvider.ANTHROPIC -> true to "https://api.anthropic.com/v1/messages"
            AiProvider.OPENROUTER -> true to "https://openrouter.ai/api/v1/chat/completions"
            AiProvider.LOCAL_COMPAT -> {
                val (ok, clean) = SecureHttpClient.validateEndpointUrl(config.customBaseUrl)
                if (!ok) false to clean
                else {
                    val finalUrl = if (clean.endsWith("/chat/completions", ignoreCase = true)) {
                        clean
                    } else {
                        "$clean/chat/completions"
                    }
                    true to finalUrl
                }
            }
            else -> false to "Unsupported provider for UniversalVisionClient: ${config.model.provider}"
        }
    }

    private val effectiveModelId: String by lazy {
        when (config.model.provider) {
            AiProvider.OPENROUTER -> config.customModelId.trim().ifBlank { "anthropic/claude-sonnet-4.6" }
            AiProvider.LOCAL_COMPAT -> config.customModelId.trim().ifBlank { "qwen2.5vl:7b" }
            else -> config.model.id
        }
    }

    private val okHttp by lazy {
        val allowLocal = config.model.provider == AiProvider.LOCAL_COMPAT &&
            resolvedEndpoint.first &&
            SecureHttpClient.isLocalOrPrivateHost(
                try { URI(resolvedEndpoint.second).host } catch (_: Throwable) { null }
            )
        SecureHttpClient.buildRestClient(allowLocalCleartext = allowLocal)
    }

    override fun usesManagedVoiceLoop(): Boolean = true

    override fun setMicMuted(muted: Boolean) {
        micMuted.set(muted)
        mainHandler.post {
            if (muted) {
                stopSttListening()
            } else if (connected.get() && !isSpeaking.get() && !closedByUser.get()) {
                startSttListening()
            }
        }
    }

    override fun connect() {
        closedByUser.set(false)
        val (ok, msgOrUrl) = resolvedEndpoint
        if (!ok) {
            listener.onError(msgOrUrl)
            return
        }
        if (config.voiceEnabled) initTts()
        connected.set(true)
        listener.onConnected("universal_${config.model.provider.id}_${UUID.randomUUID().toString().take(8)}")
        if (!micMuted.get()) {
            mainHandler.postDelayed({ startSttListening() }, 450L)
        }
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            isSpeaking.set(true)
                            listener.onStatusChanged("speaking")
                        }

                        override fun onDone(utteranceId: String?) {
                            isSpeaking.set(false)
                            listener.onAudioOutputFinished()
                            listener.onStatusChanged("idle")
                            if (connected.get() && !micMuted.get() && !closedByUser.get()) {
                                mainHandler.postDelayed({ startSttListening() }, 300L)
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            isSpeaking.set(false)
                            listener.onStatusChanged("idle")
                            if (connected.get() && !micMuted.get() && !closedByUser.get()) {
                                mainHandler.postDelayed({ startSttListening() }, 500L)
                            }
                        }
                    })
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "TTS init failed: ${t.message}")
        }
    }

    private fun speakReply(text: String) {
        val clean = text.replace(Regex("[*_`#]+"), "").trim()
        if (clean.isEmpty() || !ttsReady || closedByUser.get()) return
        val locale = detectTtsLocale(clean, config.uiLanguageProvider())
        // Set before speak(): TTS can take a while to start, and the recognizer would hear the reply as a command.
        isSpeaking.set(true)
        mainHandler.post {
            stopSttListening()
            try {
                tts?.language = locale
                val queued = tts?.speak(clean.take(420), TextToSpeech.QUEUE_FLUSH, null, "sp_${System.currentTimeMillis()}")
                if (queued != TextToSpeech.SUCCESS) isSpeaking.set(false)
            } catch (t: Throwable) {
                isSpeaking.set(false)
                Log.w(TAG, "TTS speak failed: ${t.message}")
            }
        }
    }

    private fun detectTtsLocale(text: String, uiLang: String): Locale {
        if (text.any { it in '\u0600'..'\u06FF' }) return Locale("ar")
        val lower = text.lowercase()
        val frenchHints = listOf("bonjour", "merci", "j'ai", "voici", "d'accord", "l'application", "écran", "terminé")
        if (frenchHints.any { lower.contains(it) }) return Locale.FRENCH
        return when {
            uiLang.startsWith("ar") -> Locale("ar")
            uiLang.startsWith("fr") -> Locale.FRENCH
            else -> Locale.US
        }
    }

    private fun startSttListening() {
        if (!config.voiceEnabled || closedByUser.get() || !connected.get() || micMuted.get() || isSpeaking.get() || isListeningStt.get()) return
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) return
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            isListeningStt.set(true)
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            isListeningStt.set(false)
                        }
                        override fun onError(error: Int) {
                            isListeningStt.set(false)
                            if (connected.get() && !micMuted.get() && !closedByUser.get() && !isSpeaking.get()) {
                                val backoff = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 600L
                                mainHandler.postDelayed({ startSttListening() }, backoff)
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            isListeningStt.set(false)
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val spoken = matches?.firstOrNull()?.trim().orEmpty()
                            if (spoken.isNotEmpty() && !listener.onDeviceSpeech(spoken)) submitUserTurn(spoken)
                            // Keep listening while a task runs, otherwise a spoken "stop" could not be heard.
                            if (connected.get() && !micMuted.get() && !closedByUser.get()) {
                                mainHandler.postDelayed({ startSttListening() }, 450L)
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                val langPref = config.languageCode.takeIf { it.isNotBlank() && it != "auto" }
                    ?: when {
                        config.uiLanguageProvider().startsWith("ar") -> "ar-MA"
                        config.uiLanguageProvider().startsWith("fr") -> "fr-FR"
                        else -> Locale.getDefault().toLanguageTag()
                    }
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langPref)
            }
            speechRecognizer?.startListening(intent)
        } catch (t: Throwable) {
            isListeningStt.set(false)
            Log.w(TAG, "STT start skipped: ${t.message}")
        }
    }

    private fun stopSttListening() {
        isListeningStt.set(false)
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Throwable) {}
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray) {
        // Managed STT loop handles microphone input for REST vision providers.
    }

    override fun sendVideoFrame(jpegBytes: ByteArray) {
        if (jpegBytes.isNotEmpty()) {
            latestFrameJpeg = jpegBytes
        }
    }

    override fun sendTextTurn(text: String): Boolean {
        if (!connected.get() || text.isBlank()) return false
        submitUserTurn(text.trim())
        return true
    }

    override fun sendToolResult(outcome: ToolCallOutcome) {
        outcome.inlineJpegBytes?.let { latestFrameJpeg = it }
        pendingToolWaiters.remove(outcome.callId)?.complete(outcome)
    }

    override fun cancelTurn() {
        turns.cancelChildren()
        activeCall?.cancel()
        pendingToolWaiters.values.forEach { it.cancel() }
        pendingToolWaiters.clear()
        isSpeaking.set(false)
        mainHandler.post { try { tts?.stop() } catch (_: Throwable) {} }
    }

    override fun clearVideoFrame() {
        latestFrameJpeg = null
    }

    private fun submitUserTurn(userText: String) {
        scope.launch(turns) {
            turnMutex.withLock {
                if (!connected.get() || closedByUser.get()) return@withLock
                listener.onStatusChanged("thinking")
                try {
                    if (config.model.protocol == LiveModel.Protocol.ANTHROPIC_VISION) {
                        runAnthropicTurnLoop(userText)
                    } else {
                        runOpenAiCompatTurnLoop(userText)
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    val safeMsg = SecretRedactor.redactErrorMessage(
                        t.message ?: t.javaClass.simpleName,
                        config.extraSecretsProvider()
                    )
                    Log.e(TAG, "Vision turn failed: $safeMsg")
                    if (!closedByUser.get()) listener.onTurnFailed(safeMsg)
                } finally {
                    VisionHistory.dropUnansweredCalls(history)
                    if (!closedByUser.get()) listener.onStatusChanged("idle")
                    if (connected.get() && !micMuted.get() && !isSpeaking.get() && !closedByUser.get()) {
                        mainHandler.postDelayed({ startSttListening() }, 400L)
                    }
                }
            }
        }
    }

    private suspend fun runAnthropicTurnLoop(userText: String) {
        val contentArr = JSONArray()
        takeLatestFrame()?.let { jpeg ->
            contentArr.put(
                JSONObject()
                    .put("type", "image")
                    .put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", "image/jpeg")
                            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                    )
            )
        }
        contentArr.put(JSONObject().put("type", "text").put("text", userText))
        history.add(JSONObject().put("role", "user").put("content", contentArr))
        VisionHistory.trim(history, MAX_HISTORY_ITEMS)

        val toolsJson = ToolDefinitions.toAnthropicToolsJson()
        val endpoint = resolvedEndpoint.second

        for (step in 0 until MAX_AGENT_STEPS) {
            if (!connected.get() || closedByUser.get()) break

            val body = JSONObject()
                .put("model", effectiveModelId)
                .put("max_tokens", 1024)
                .put("system", config.systemInstruction)
                .put("tools", toolsJson)
                .put("messages", JSONArray(history))

            val req = Request.Builder()
                .url(endpoint)
                .header("x-api-key", config.apiKey)
                .header("anthropic-version", "2023-06-01")
                .header("content-type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val respJson = executeJsonCall(req)
            val blocks = respJson.optJSONArray("content") ?: JSONArray()
            history.add(JSONObject().put("role", "assistant").put("content", blocks))

            val spokenParts = StringBuilder()
            val toolUses = mutableListOf<ToolCallRequest>()
            for (i in 0 until blocks.length()) {
                val b = blocks.optJSONObject(i) ?: continue
                when (b.optString("type")) {
                    "text" -> {
                        val txt = b.optString("text").trim()
                        if (txt.isNotEmpty()) {
                            if (spokenParts.isNotEmpty()) spokenParts.append(' ')
                            spokenParts.append(txt)
                        }
                    }
                    "tool_use" -> {
                        val input = b.optJSONObject("input") ?: JSONObject()
                        toolUses.add(ToolCallRequest(b.optString("id"), b.optString("name"), input))
                    }
                }
            }

            if (spokenParts.isNotEmpty()) {
                val reply = spokenParts.toString()
                listener.onTranscript("model", reply, true)
                if (toolUses.isEmpty()) {
                    speakReply(reply)
                }
            }

            if (toolUses.isEmpty()) break

            val resultsContent = JSONArray()
            for (tc in toolUses) {
                val outcome = dispatchAndAwaitTool(tc)
                val inner = JSONArray().put(
                    JSONObject().put("type", "text").put("text", outcome.resultJson.toString())
                )
                outcome.inlineJpegBytes?.let { jpeg ->
                    inner.put(
                        JSONObject()
                            .put("type", "image")
                            .put(
                                "source",
                                JSONObject()
                                    .put("type", "base64")
                                    .put("media_type", "image/jpeg")
                                    .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                            )
                    )
                }
                resultsContent.put(
                    JSONObject()
                        .put("type", "tool_result")
                        .put("tool_use_id", tc.callId)
                        .put("is_error", outcome.isError)
                        .put("content", inner)
                )
            }
            history.add(JSONObject().put("role", "user").put("content", resultsContent))
            VisionHistory.trim(history, MAX_HISTORY_ITEMS)
            if (step == MAX_AGENT_STEPS - 1) listener.onTurnFailed("Stopped after $MAX_AGENT_STEPS steps without finishing.")
        }
    }

    private suspend fun runOpenAiCompatTurnLoop(userText: String) {
        val userContent = JSONArray().put(JSONObject().put("type", "text").put("text", userText))
        takeLatestFrame()?.let { jpeg ->
            userContent.put(
                JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,${Base64.encodeToString(jpeg, Base64.NO_WRAP)}")
                    )
            )
        }
        history.add(JSONObject().put("role", "user").put("content", userContent))
        VisionHistory.trim(history, MAX_HISTORY_ITEMS)

        val toolsJson = ToolDefinitions.toOpenAiChatToolsJson()
        val endpoint = resolvedEndpoint.second

        for (step in 0 until MAX_AGENT_STEPS) {
            if (!connected.get() || closedByUser.get()) break

            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", config.systemInstruction))
            history.forEach { messages.put(it) }

            val body = JSONObject()
                .put("model", effectiveModelId)
                .put("messages", messages)
                .put("tools", toolsJson)
                .put("tool_choice", "auto")
                .put("max_tokens", 1024)

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .header("content-type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
            if (config.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
            }
            if (config.model.provider == AiProvider.OPENROUTER) {
                reqBuilder.header("HTTP-Referer", "https://github.com/omarourrami0-droid/skypilot-android")
                reqBuilder.header("X-Title", "SkyPilot")
            }

            val respJson = executeJsonCall(reqBuilder.build())
            val msg = respJson.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?: throw IOException("The server returned no answer: ${respJson.toString().take(200)}")

            history.add(msg)

            val contentText = msg.optString("content").takeIf { it != "null" }?.trim().orEmpty()
            val toolCallsArr = msg.optJSONArray("tool_calls")
            val toolUses = mutableListOf<ToolCallRequest>()
            if (toolCallsArr != null) {
                for (i in 0 until toolCallsArr.length()) {
                    val tc = toolCallsArr.optJSONObject(i) ?: continue
                    // Some local servers omit the id; the echoed message and the result must still carry the same one.
                    val id = tc.optString("id").ifBlank { "call_${UUID.randomUUID()}".also { tc.put("id", it) } }
                    val fn = tc.optJSONObject("function") ?: continue
                    val name = fn.optString("name")
                    val argsRaw = fn.optString("arguments").ifBlank { "{}" }
                    val args = try { JSONObject(argsRaw) } catch (_: Throwable) { JSONObject() }
                    toolUses.add(ToolCallRequest(id, name, args))
                }
            }

            if (contentText.isNotEmpty()) {
                listener.onTranscript("model", contentText, true)
                if (toolUses.isEmpty()) {
                    speakReply(contentText)
                }
            }

            if (toolUses.isEmpty()) break

            var latestPostActionJpeg: ByteArray? = null
            for (tc in toolUses) {
                val outcome = dispatchAndAwaitTool(tc)
                if (outcome.inlineJpegBytes != null) {
                    latestPostActionJpeg = outcome.inlineJpegBytes
                }
                history.add(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tc.callId)
                        .put("content", outcome.resultJson.toString())
                )
            }
            latestPostActionJpeg?.let { jpeg ->
                val imgArr = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", VisionHistory.SCREEN_UPDATE_TEXT))
                    .put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put("url", "data:image/jpeg;base64,${Base64.encodeToString(jpeg, Base64.NO_WRAP)}")
                            )
                    )
                history.add(JSONObject().put("role", "user").put("content", imgArr))
            }
            VisionHistory.trim(history, MAX_HISTORY_ITEMS)
            if (step == MAX_AGENT_STEPS - 1) listener.onTurnFailed("Stopped after $MAX_AGENT_STEPS steps without finishing.")
        }
    }

    private suspend fun dispatchAndAwaitTool(call: ToolCallRequest): ToolCallOutcome {
        currentCoroutineContext().ensureActive()
        // Servers may reuse ids between responses, and the service drops a repeated id as a duplicate.
        val req = call.copy(callId = "rest_${UUID.randomUUID()}")
        val deferred = CompletableDeferred<ToolCallOutcome>()
        pendingToolWaiters[req.callId] = deferred
        listener.onToolCall(req)
        return withTimeoutOrNull(TOOL_TIMEOUT_MS) {
            deferred.await()
        } ?: run {
            pendingToolWaiters.remove(req.callId)
            ToolCallOutcome(
                callId = req.callId,
                name = req.name,
                resultJson = JSONObject().put("ok", false).put("error", "Tool timed out"),
                isError = true
            )
        }
    }

    private fun takeLatestFrame(): ByteArray? = latestFrameJpeg.also { latestFrameJpeg = null }

    /** Retries only what can succeed on a second try (rate limit, server error, dropped connection). */
    private suspend fun executeJsonCall(request: Request): JSONObject {
        var lastError: IOException? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            if (attempt > 1) delay(1_000L shl (attempt - 1))
            currentCoroutineContext().ensureActive()
            val call = okHttp.newCall(request).also { activeCall = it }
            try {
                call.execute().use { resp ->
                    currentCoroutineContext().ensureActive()
                    val rawBody = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val json = JSONObject(rawBody)
                        val error = json.opt("error")
                        if (error == null || error == JSONObject.NULL) return json
                        throw TurnRejected("The server reported an error: ${error.toString().take(220)}")
                    }
                    val message = "HTTP ${resp.code}: ${rawBody.take(220)}"
                    if (resp.code != 408 && resp.code != 429 && resp.code < 500) throw TurnRejected(message)
                    lastError = IOException(message)
                }
            } catch (rejected: TurnRejected) {
                throw rejected
            } catch (io: IOException) {
                currentCoroutineContext().ensureActive() // cancelTurn() surfaces here as an IOException
                lastError = io
            } finally {
                activeCall = null
            }
        }
        throw lastError ?: IOException("Request failed")
    }

    /** The server understood the request and refused it, so repeating it cannot help. */
    private class TurnRejected(message: String) : IOException(message)

    override fun disconnect(cleanComplete: Boolean) {
        closedByUser.set(true)
        connected.set(false)
        pendingToolWaiters.values.forEach { it.cancel() }
        pendingToolWaiters.clear()
        mainHandler.post {
            stopSttListening()
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null
            } catch (_: Throwable) {}
            try {
                tts?.stop()
                tts?.shutdown()
                tts = null
            } catch (_: Throwable) {}
        }
        activeCall?.cancel()
        scope.cancel()
        okHttp.dispatcher.executorService.shutdown()
    }

    override fun isConnected(): Boolean = connected.get()

    companion object {
        private const val TAG = "UniversalVisionClient"
        private const val MAX_AGENT_STEPS = 30
        private const val MAX_HISTORY_ITEMS = 40
        private const val TOOL_TIMEOUT_MS = 60_000L
        private const val MAX_ATTEMPTS = 3
    }
}
