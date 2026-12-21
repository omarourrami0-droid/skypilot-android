package com.skypilot.agent.live

import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.config.TrustLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AgentPhase(val arabicLabel: String) {
    IDLE("جاهز للانطلاق"),
    CONNECTING("جارٍ الاتصال بـ Gemini..."),
    LISTENING("يستمع ويرى الشاشة"),
    THINKING("يفكّر ويخطّط..."),
    ACTING("ينفّذ على الهاتف..."),
    SPEAKING("يتحدّث إليك"),
    RECONNECTING("إعادة الاتصال بسلاسة..."),
    ERROR("توقّف بسبب خطأ")
}

data class PlanStep(
    val title: String,
    val status: Status = Status.PENDING
) {
    enum class Status { PENDING, ACTIVE, DONE }
}

data class MissionStepSummary(
    val toolName: String,
    val arabicLabel: String,
    val targetResId: String = "",
    val targetLabel: String = "",
    val argsJson: String = "",
    val verified: Boolean = true,
    val thumbnailId: String = ""
)

data class MissionRecord(
    val id: String,
    val startedAtMs: Long,
    val prompt: String,
    val outcomeLabel: String,
    val steps: List<MissionStepSummary> = emptyList(),
    val success: Boolean = true,
    /** Language-neutral outcome ("done" / "ended" / "error"); blank on records saved before 3.0 Flight Deck. */
    val outcomeKey: String = ""
)

data class SavedRoutine(
    val id: String,
    val name: String,
    val prompt: String,
    val steps: List<MissionStepSummary> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis()
)

data class LogEntry(
    val id: Long = System.nanoTime(),
    val timestampMs: Long = System.currentTimeMillis(),
    val role: Role,
    val text: String,
    val detail: String = ""
) {
    enum class Role { USER, MODEL, TOOL, SYSTEM, ERROR }
}

data class PermissionSnapshot(
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val microphoneGranted: Boolean = false,
    val notificationsListenerEnabled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val shizukuUserServiceActive: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false
)

data class AudioLevels(
    val input: Float = 0f,
    val output: Float = 0f
)

data class SessionUiState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val isRunning: Boolean = false,
    val isMuted: Boolean = false,
    val isVisionStreaming: Boolean = true,
    val isCallPaused: Boolean = false,
    val networkStatusNote: String = "",
    val activeModel: LiveModel = LiveModel.GEMINI_LIVE_1,
    val thinkingLevel: ThinkingLevel = ThinkingLevel.LOW,
    val trustLevel: TrustLevel = TrustLevel.INTERACTIVE,
    val untrustedTaintActive: Boolean = false,
    val currentActionBanner: String = "",
    val inputLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val sessionStartedAtMs: Long = 0L,
    val liveCaption: String = "",
    val planSteps: List<PlanStep> = emptyList(),
    val stepCount: Int = 0,
    val framesSent: Int = 0,
    val lastError: String? = null,
    val logs: List<LogEntry> = emptyList(),
    val missions: List<MissionRecord> = emptyList(),
    val routines: List<SavedRoutine> = emptyList(),
    val memoryNotes: Map<String, String> = emptyMap(),
    val permissions: PermissionSnapshot = PermissionSnapshot()
)

object AgentStateStore {
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val _audioLevels = MutableStateFlow(AudioLevels())
    val audioLevels: StateFlow<AudioLevels> = _audioLevels.asStateFlow()

    private val _audioEnergy = MutableStateFlow(0f)
    val audioEnergy: StateFlow<Float> = _audioEnergy.asStateFlow()

    fun update(transform: (SessionUiState) -> SessionUiState) {
        _state.update(transform)
    }

    fun updateAudioLevels(input: Float, output: Float) {
        val inNorm = input.coerceIn(0f, 1f)
        val outNorm = output.coerceIn(0f, 1f)
        _audioLevels.value = AudioLevels(inNorm, outNorm)
        _audioEnergy.value = maxOf(inNorm, outNorm)
    }

    fun resetSession() {
        _audioLevels.value = AudioLevels(0f, 0f)
        _audioEnergy.value = 0f
        _state.update {
            it.copy(
                phase = AgentPhase.IDLE,
                isRunning = false,
                isCallPaused = false,
                networkStatusNote = "",
                sessionStartedAtMs = 0L,
                currentActionBanner = "",
                planSteps = emptyList(),
                inputLevel = 0f,
                outputLevel = 0f
            )
        }
    }

    fun appendLog(role: LogEntry.Role, text: String, detail: String = "") {
        if (text.isBlank()) return
        _state.update { s ->
            val next = (s.logs + LogEntry(role = role, text = text.trim(), detail = detail)).takeLast(120)
            s.copy(logs = next)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList(), lastError = null, stepCount = 0, framesSent = 0, planSteps = emptyList()) }
    }
}
