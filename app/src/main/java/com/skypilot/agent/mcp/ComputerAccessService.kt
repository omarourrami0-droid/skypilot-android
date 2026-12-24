package com.skypilot.agent.mcp

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.skypilot.agent.BuildConfig
import com.skypilot.agent.MainActivity
import com.skypilot.agent.R
import com.skypilot.agent.SkyPilotApp
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.control.PhoneToolExecutor
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.DeveloperCopy
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.MissionOutcome
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.MissionStepSummary
import com.skypilot.agent.live.ToolCallRequest
import com.skypilot.agent.live.ToolDefinitions
import com.skypilot.agent.overlay.FloatingHudController
import com.skypilot.agent.record.Films
import com.skypilot.agent.record.MissionFilm
import com.skypilot.agent.storage.MissionHistoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * Lets an AI program on the user's computer (Claude Code, Cursor and others that speak MCP) use this phone while the user has
 * switched it on. The same guard as for SkyPilot's own model applies, and it is stricter in one way: whatever the trust
 * setting says, sending and calling always wait for the owner's yes.
 */
class ComputerAccessService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val oneAtATime = Mutex()
    private val steps = ArrayList<MissionStepSummary>()
    private lateinit var prefs: SecurePrefs
    private lateinit var history: MissionHistoryStore
    private lateinit var hud: FloatingHudController
    private lateinit var executor: PhoneToolExecutor
    private var server: McpServer? = null
    private var film: MissionFilm? = null
    private var missionId = ""
    private var startedAt = 0L
    private var idle: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = SecurePrefs(this)
        history = MissionHistoryStore(this, prefs)
        hud = FloatingHudController(
            serviceContext = this,
            uiLanguageProvider = { prefs.uiLanguage },
            onOpenApp = { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) },
            onToggleMute = {},
            onToggleVision = {},
            onEmergencyStop = { stop(this) }
        )
        executor = PhoneToolExecutor(
            context = this,
            prefs = prefs,
            historyStore = history,
            onHudHideForCapture = { hud.setTemporarilyHidden(it) },
            onPreTapAim = { x, y, label -> hud.showPreTapAim(x, y, label) },
            onSwipeTrail = { x1, y1, x2, y2 -> hud.showSwipeTrail(x1, y1, x2, y2) },
            onRequestConfirmation = { title, summary, destructive, tool -> hud.requestConfirmation(title, summary, destructive, toolName = tool) },
            onStepRecorded = { step ->
                synchronized(steps) { steps.add(step) }
                film?.step(step.arabicLabel)
            },
            onShowMe = { x, y, caption -> hud.showMe(x, y, caption) }
        )
        scope.launch(Dispatchers.IO) { Films.recover(applicationContext) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION, notification)
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server == null) {
            val made = McpServer(McpServer.PORT, token(prefs), McpProtocol(BuildConfig.VERSION_NAME, ::tools, ::call))
            try {
                made.start()
                server = made
                running.value = true
            } catch (e: IOException) {
                Log.w(TAG, "Port ${McpServer.PORT} is not free: ${e.message}")
                stopSelf()
            }
        }
        // Not restarted by the system: access to the phone begins only when the owner switches it on.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running.value = false
        server?.stop()
        closeMission()
        film?.finish()
        hud.dismiss()
        scope.launch { delay(5_000); scope.cancel() }
        super.onDestroy()
    }

    private suspend fun call(name: String, arguments: JSONObject): McpProtocol.Result = oneAtATime.withLock {
        if (AgentStateStore.state.value.isRunning) {
            return@withLock McpProtocol.Result("The owner is using SkyPilot right now. Try again later.", isError = true)
        }
        idle?.cancel()
        if (missionId.isEmpty()) openMission()
        // Whatever comes from another AI counts as untrusted: nothing leaves the phone without the owner's yes.
        SafetyGuard.markUntrustedRead(DeveloperCopy.forCode(prefs.uiLanguage).source)
        val outcome = executor.execute(ToolCallRequest(UUID.randomUUID().toString(), name, arguments))
        idle = scope.launch {
            delay(IDLE_MS)
            closeMission()
            hud.dismiss()
        }
        McpProtocol.Result(
            outcome.resultJson.toString(), outcome.isError,
            outcome.inlineJpegBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        )
    }

    private fun openMission() {
        val title = DeveloperCopy.forCode(prefs.uiLanguage).mission
        missionId = "m_${UUID.randomUUID().toString().take(8)}"
        startedAt = System.currentTimeMillis()
        synchronized(steps) { steps.clear() }
        executor.resetSessionGuards()
        executor.resetLoopGuard()
        hud.configureVisuals(edgeGlow = true, aimReticle = prefs.aimReticleEnabled, pointerTravelMs = prefs.pointerTravelMs, small = prefs.smallBar)
        hud.show() // always visible: the owner has to see that somebody else is at work, and needs the stop button
        if (prefs.filmMissions) {
            film = MissionFilm(this, missionId, title) { executor.isScreenPrivate() }.also { it.start(scope) }
        }
    }

    private fun closeMission() {
        val id = missionId
        val done = synchronized(steps) { steps.toList() }
        missionId = ""
        val finished = film
        film = null
        if (id.isNotEmpty() && done.isNotEmpty()) {
            val s = AppStrings.forCode(prefs.uiLanguage)
            finished?.taskDone(MissionOutcome.UNSURE, "")
            val updated = history.recordMission(
                MissionRecord(
                    id = id, startedAtMs = startedAt, prompt = DeveloperCopy.forCode(prefs.uiLanguage).mission, outcomeLabel = s.missionEndedOutcome,
                    steps = done, success = true, outcomeKey = MissionOutcome.STOPPED, filmId = finished?.id.orEmpty()
                )
            )
            AgentStateStore.update { it.copy(missions = updated) }
        }
        finished?.finish()
    }

    private fun notification(): Notification {
        val copy = DeveloperCopy.forCode(prefs.uiLanguage)
        val stop = PendingIntent.getService(this, 41, Intent(this, ComputerAccessService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 42, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, SkyPilotApp.CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_tile_skypilot)
            .setContentTitle(copy.running)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, copy.turnOff, stop)
            .build()
    }

    companion object {
        private const val TAG = "SkyPilotMcp"
        private const val NOTIFICATION = 4093
        private const val IDLE_MS = 45_000L
        private const val ACTION_STOP = "com.skypilot.agent.mcp.STOP"

        private val running = MutableStateFlow(false)

        /** Whether a computer can reach the phone at this moment. */
        val isRunning: StateFlow<Boolean> = running

        /**
         * What another AI may use: looking and touching. Left out on purpose: shell, unlocking, closing apps, notifications,
         * clipboard, documents, contacts, notes, messages, calls and automations.
         */
        val ALLOWED = setOf(
            "see_screen", "read_screen_text", "zoom", "tap_element", "tap_text", "tap", "tap_sequence", "double_tap", "long_press", "swipe", "scroll",
            "type_text", "press_key", "open_app", "open_url", "open_settings_page", "list_apps", "toggle_setting", "device_status", "wait_seconds", "show_me"
        )

        fun tools(): JSONArray = JSONArray().apply {
            val all = ToolDefinitions.toAnthropicToolsJson()
            for (i in 0 until all.length()) {
                val t = all.getJSONObject(i)
                // The benchmark's empty emulator tests every tool through this door; debug builds only.
                if (t.getString("name") !in ALLOWED && !(BuildConfig.DEBUG && PhoneToolExecutor.nobodyToAsk)) continue
                put(JSONObject().put("name", t.getString("name")).put("description", t.getString("description")).put("inputSchema", t.getJSONObject("input_schema")))
            }
        }

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, ComputerAccessService::class.java))

        fun stop(context: Context) {
            context.stopService(Intent(context, ComputerAccessService::class.java))
        }

        /** Made once and kept encrypted; [renew] locks out every computer that knew the old one. */
        fun token(prefs: SecurePrefs, renew: Boolean = false): String {
            if (!renew) prefs.loadEncryptedBlob(TOKEN)?.takeIf { it.length >= 32 }?.let { return it }
            val bytes = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).also { prefs.saveEncryptedBlob(TOKEN, it) }
        }

        private const val TOKEN = "enc_mcp_token_v1"
    }
}
