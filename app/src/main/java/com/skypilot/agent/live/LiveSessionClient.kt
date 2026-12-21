package com.skypilot.agent.live

import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.ThinkingLevel
import org.json.JSONObject

data class LiveSessionConfig(
    val apiKey: String,
    val model: LiveModel,
    val thinkingLevel: ThinkingLevel,
    val voiceName: String,
    val languageCode: String,
    val systemInstruction: String,
    val googleSearchEnabled: Boolean,
    val proactiveVideo: Boolean,
    val uiLanguageProvider: () -> String = { "en" },
    val customModelId: String = "",
    val customBaseUrl: String = "",
    val openaiVoiceName: String = "marin",
    val extraSecretsProvider: () -> List<String> = { emptyList() }
)

data class ToolCallRequest(
    val callId: String,
    val name: String,
    val arguments: JSONObject
)

data class ToolCallOutcome(
    val callId: String,
    val name: String,
    val resultJson: JSONObject,
    val isError: Boolean = false,
    val inlineJpegBytes: ByteArray? = null
)

interface LiveSessionListener {
    fun onConnected(sessionId: String?)
    fun onAudioOutput(pcm24kBytes: ByteArray)
    fun onAudioOutputFinished() {}
    fun onTranscript(source: String, text: String, isFinal: Boolean)
    fun onInterrupted()
    fun onToolCall(request: ToolCallRequest)
    fun onStatusChanged(status: String)
    fun onReconnecting(reason: String)
    fun onError(message: String)
    fun onClosed(reason: String)
}

interface LiveSessionClient {
    fun connect()
    fun reconnectWithResume(): Boolean = false
    fun hasResumableSession(): Boolean = false
    /** True when the client manages its own on-device STT/TTS loop instead of raw 16k/24k PCM streaming. */
    fun usesManagedVoiceLoop(): Boolean = false
    fun setMicMuted(muted: Boolean) {}
    fun sendAudioChunk(pcm16kBytes: ByteArray)
    fun sendVideoFrame(jpegBytes: ByteArray)
    fun sendTextTurn(text: String): Boolean
    fun sendToolResult(outcome: ToolCallOutcome)
    fun disconnect(cleanComplete: Boolean = true)
    fun isConnected(): Boolean
}
