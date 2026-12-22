package com.skypilot.agent

import java.util.UUID
import com.skypilot.agent.record.Films
import com.skypilot.agent.i18n.DeckCopy
import com.skypilot.agent.i18n.AutomationStrings
import com.skypilot.agent.automation.AutomationTrigger
import com.skypilot.agent.automation.Automation
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.automation.AutomationScheduler
import com.skypilot.agent.automation.AutomationStore
import com.skypilot.agent.compat.DeviceCompatibility
import com.skypilot.agent.config.ScreenPrivacy
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.DevicePowerUnlockManager
import com.skypilot.agent.control.DocumentAnalyzer
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.LogEntry
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.PermissionSnapshot
import com.skypilot.agent.live.SavedRoutine
import com.skypilot.agent.notifications.SkyPilotNotificationService
import com.skypilot.agent.service.SkyPilotForegroundService
import com.skypilot.agent.shizuku.ShizukuBridge
import com.skypilot.agent.storage.MissionHistoryStore
import com.skypilot.agent.ui.SkyPilotActions
import com.skypilot.agent.ui.SkyPilotRootScreen
import com.skypilot.agent.ui.SkyPilotTheme
import com.skypilot.agent.widget.SkyPilotWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import java.lang.ref.WeakReference

class MainActivity : FragmentActivity(), SkyPilotActions {

    private lateinit var prefs: SecurePrefs
    private lateinit var historyStore: MissionHistoryStore
    private var uiRevision by mutableIntStateOf(0)

    private fun currentStrings() = AppStrings.forCode(prefs.uiLanguage)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissions()
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == ShizukuBridge.REQUEST_CODE_SHIZUKU) {
            val ok = grantResult == PackageManager.PERMISSION_GRANTED
            if (ok) ShizukuBridge.ensureUserServiceBound()
            refreshPermissions()
            val s = currentStrings()
            Toast.makeText(
                this,
                if (ok) s.shizukuGrantedToast else s.shizukuDeniedToast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Security H5: prevent screenshots, screen-recorders, and Recents thumbnails from exposing API keys or unlock settings
        window.setFlags(ScreenPrivacy.secureFlag(this), WindowManager.LayoutParams.FLAG_SECURE)
        prefs = SecurePrefs(this)
        historyStore = MissionHistoryStore(this, prefs)
        applyEdgeToEdgeForTheme(isDark = prefs.themeMode != "light")

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {}

        ShizukuBridge.setStateListener {
            runOnUiThread { refreshPermissions() }
        }

        if (ShizukuBridge.isReady()) {
            ShizukuBridge.ensureUserServiceBound()
        }

        loadPersistedState()
        handleIncomingIntent(intent)
        refreshPermissions()

        setContent {
            val uiState by AgentStateStore.state.collectAsState()
            val systemDark = isSystemInDarkTheme()
            @Suppress("UNUSED_VARIABLE")
            val rev = uiRevision
            val useDark = when (prefs.themeMode) {
                "light" -> false
                "dark" -> true
                else -> systemDark
            }
            val useDynamic = prefs.dynamicColorEnabled
            val strings = AppStrings.forCode(prefs.uiLanguage)
            val layoutDir = if (strings.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

            SideEffect {
                applyEdgeToEdgeForTheme(isDark = useDark)
            }

            SkyPilotTheme(darkTheme = useDark, dynamicColor = useDynamic, isArabic = strings.isRtl) {
                CompositionLocalProvider(
                    LocalStrings provides strings,
                    LocalLayoutDirection provides layoutDir
                ) {
                    SkyPilotRootScreen(
                        uiState = uiState,
                        prefs = prefs,
                        actions = this@MainActivity
                    )
                }
            }
        }
    }

    private fun loadPersistedState() {
        lifecycleScope.launch(Dispatchers.IO) {
            historyStore.pruneExpired()
            val missions = historyStore.loadMissions()
            val routines = historyStore.loadRoutines()
            val automations = AutomationStore(prefs).load()
            // Force-stopping the app drops its alarms, so restore them on launch.
            automations.forEach { AutomationScheduler.sync(applicationContext, it) }
            val notes = prefs.getAllNotes()
            AgentStateStore.update {
                it.copy(
                    missions = missions,
                    routines = routines,
                    automations = automations,
                    memoryNotes = notes,
                    trustLevel = prefs.trustLevel
                )
            }
        }
    }

    private fun applyEdgeToEdgeForTheme(isDark: Boolean) {
        val barStyle = if (isDark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        coveredByOtherApp = WeakReference(this)
    }

    override fun onResume() {
        super.onResume()
        coveredByOtherApp = null
        window.setFlags(ScreenPrivacy.secureFlag(this), WindowManager.LayoutParams.FLAG_SECURE)
        refreshPermissions()
    }

    override fun onDestroy() {
        ShizukuBridge.setStateListener(null)
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val s = currentStrings()

        if (intent.action == Intent.ACTION_SEND) {
            val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (streamUri != null) {
                // Security C2: validate content:// URI, block own FileProvider, allowlist MIME, never auto-upload silently
                val ownAuthority = "$packageName.fileprovider"
                val schemeOk = streamUri.scheme.equals("content", ignoreCase = true)
                val notSelf = !streamUri.authority.equals(ownAuthority, ignoreCase = true)
                val mime = intent.type.orEmpty().ifBlank { contentResolver.getType(streamUri).orEmpty() }
                if (schemeOk && notSelf && DocumentAnalyzer.isAllowedMimeType(mime)) {
                    val name = resolveDisplayName(streamUri)
                    DocumentAnalyzer.rememberShared(streamUri, mime, name)
                    AgentStateStore.appendLog(LogEntry.Role.SYSTEM, String.format(s.sharedDocReceivedFmt, name))
                    Toast.makeText(this, String.format(s.sharedDocReceivedFmt, name), Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        // Security C1: ACTION_ASSIST brings Cockpit into view without auto-starting live control silently;
        // external intent extras (such as API keys or auto_start) are never accepted from third-party callers.
    }

    private fun resolveDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        } ?: uri.lastPathSegment ?: "Shared file"
    }

    private fun refreshPermissions() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val snap = PermissionSnapshot(
            accessibilityEnabled = SkyPilotAccessibilityService.isConnected(),
            overlayGranted = Settings.canDrawOverlays(this),
            microphoneGranted = mic,
            notificationsListenerEnabled = SkyPilotNotificationService.isConnected(),
            shizukuRunning = ShizukuBridge.isBinderAlive(),
            shizukuGranted = ShizukuBridge.isReady(),
            shizukuUserServiceActive = ShizukuBridge.isUserServiceBound(),
            batteryOptimizationIgnored = pm.isIgnoringBatteryOptimizations(packageName)
        )
        AgentStateStore.update {
            it.copy(
                permissions = snap,
                activeModel = prefs.model,
                thinkingLevel = prefs.thinkingLevel,
                trustLevel = prefs.trustLevel
            )
        }
    }

    // ---- SkyPilotActions ----

    override fun onStartOrStop() {
        val s = currentStrings()
        if (AgentStateStore.state.value.isRunning) {
            SkyPilotForegroundService.stop(this)
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                onRequestRuntimePermissions()
                Toast.makeText(this, s.micPermissionNeededToast, Toast.LENGTH_SHORT).show()
                return
            }
            SkyPilotForegroundService.start(this)
        }
    }

    override fun onToggleMute() = SkyPilotForegroundService.toggleMute(this)

    override fun onToggleVision() = SkyPilotForegroundService.toggleVision(this)

    override fun onSendText(text: String) = sendTextWithDisplay(text, text)

    private fun sendTextWithDisplay(modelText: String, displayText: String) {
        SkyPilotForegroundService.sendText(this, modelText, displayText)
    }

    override fun onSelectTrustLevel(level: TrustLevel, onResult: (String) -> Unit) {
        val s = currentStrings()
        val levelLabel = AppStrings.trustTitle(level, s.langCode)
        val current = prefs.trustLevel
        if (level == current) return

        val needsBiometric = level.level > current.level && level.level >= TrustLevel.AUTONOMOUS.level
        if (!needsBiometric) {
            prefs.trustLevel = level
            AgentStateStore.update { it.copy(trustLevel = level) }
            onResult(String.format(s.trustUpdatedFmt, levelLabel))
            return
        }

        authenticateWithCryptoGate(
            subtitle = String.format(s.biometricSubtitleFmt, levelLabel),
            onApproved = {
                prefs.trustLevel = level
                AgentStateStore.update { it.copy(trustLevel = level) }
                onResult(String.format(s.biometricSuccessFmt, levelLabel))
            },
            onDenied = { onResult(s.biometricCancelled) }
        )
    }

    private fun getOrCreateBiometricGateKey(forceRecreate: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (forceRecreate && ks.containsAlias(BIOMETRIC_GATE_KEY_ALIAS)) {
            ks.deleteEntry(BIOMETRIC_GATE_KEY_ALIAS)
        }
        if (!ks.containsAlias(BIOMETRIC_GATE_KEY_ALIAS)) {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                BIOMETRIC_GATE_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(
                    0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                )
                .setInvalidatedByBiometricEnrollment(true)
                .build()
            kg.init(spec)
            kg.generateKey()
        }
        return ks.getKey(BIOMETRIC_GATE_KEY_ALIAS, null) as SecretKey
    }

    private fun createBiometricCryptoObject(): BiometricPrompt.CryptoObject? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateBiometricGateKey(forceRecreate = false))
            BiometricPrompt.CryptoObject(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateBiometricGateKey(forceRecreate = true))
                BiometricPrompt.CryptoObject(cipher)
            } catch (_: Throwable) {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun authenticateWithCryptoGate(
        subtitle: String,
        onApproved: () -> Unit,
        onDenied: (String) -> Unit
    ) {
        val s = currentStrings()
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) {
            // Only allow without prompt when the device literally has no screen lock / biometric enrolled
            onApproved()
            return
        }
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // Fail CLOSED on biometric hardware/update errors rather than silently elevating trust
            onDenied(s.biometricCancelled)
            return
        }

        val cryptoObject = createBiometricCryptoObject()
        if (cryptoObject == null) {
            onDenied(s.biometricCancelled)
            return
        }

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val unlockedCipher = result.cryptoObject?.cipher
                    val verified = try {
                        unlockedCipher != null &&
                            unlockedCipher.doFinal("skypilot_auth_gate".toByteArray(Charsets.UTF_8)).isNotEmpty()
                    } catch (_: Throwable) {
                        false
                    }
                    if (verified) {
                        onApproved()
                    } else {
                        onDenied(s.biometricCancelled)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onDenied(s.biometricCancelled)
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(s.biometricTitle)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info, cryptoObject)
    }

    override fun onSaveMissionAsRoutine(mission: MissionRecord, onResult: (String) -> Unit) {
        val s = currentStrings()
        lifecycleScope.launch(Dispatchers.IO) {
            val updated = historyStore.saveRoutineFromMission(mission)
            AgentStateStore.update { it.copy(routines = updated) }
            withContext(Dispatchers.Main) {
                onResult(s.routineSavedMsg)
            }
        }
    }

    override fun onRunRoutine(routine: SavedRoutine) {
        val cleanPrompt = AppStrings.cleanMissionPrompt(routine.prompt)
        val hintSteps = routine.steps.take(6).mapIndexed { i, st ->
            "${i + 1}) ${st.toolName}(${st.targetLabel.ifBlank { st.arabicLabel }})"
        }.joinToString(" -> ")
        // The semantic hint guides the model only; history, log and caption keep the clean prompt.
        val modelPrompt = if (hintSteps.isNotBlank()) {
            "$cleanPrompt\n[Saved semantic routine hint: $hintSteps]"
        } else {
            cleanPrompt
        }
        sendTextWithDisplay(modelPrompt, cleanPrompt)
    }

    override fun onDeleteRoutine(routineId: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val updated = historyStore.deleteRoutine(routineId)
            AgentStateStore.update { it.copy(routines = updated) }
        }
    }

    override fun onSetAutomationEnabled(automationId: String, enabled: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val store = AutomationStore(prefs)
            store.update(automationId) { it.copy(enabled = enabled) }
            store.load().firstOrNull { it.id == automationId }
                ?.let { AutomationScheduler.sync(applicationContext, it) }
        }
    }

    override fun onDeleteAutomation(automationId: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            AutomationStore(prefs).delete(automationId)
            AutomationScheduler.cancel(applicationContext, automationId)
        }
    }

    override fun onShareFilm(filmId: String) {
        val film = Films.of(this, filmId) ?: return
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", film)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }

    override fun onTakeOver() = SkyPilotForegroundService.takeOver(this)

    override fun onCarryOn() = SkyPilotForegroundService.carryOn(this)

    /** Tapping the button in the app is the owner's approval, so no confirmation card is needed here. */
    override fun onScheduleDaily(prompt: String, hour: Int, minute: Int, onResult: (String) -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            val automation = Automation("auto_${UUID.randomUUID().toString().take(8)}", prompt, AutomationTrigger.AtTime(hour, minute))
            val saved = AutomationStore(prefs).save(automation)
            if (saved) AutomationScheduler.sync(applicationContext, automation)
            withContext(Dispatchers.Main) {
                val copy = DeckCopy.forCode(prefs.uiLanguage)
                val when_ = AutomationStrings.forCode(prefs.uiLanguage).describe(automation.trigger)
                onResult(if (saved) copy.scheduled(when_) else copy.notFinished)
            }
        }
    }

    override fun onDeleteMission(missionId: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val film = historyStore.loadMissions().firstOrNull { it.id == missionId }?.filmId.orEmpty()
            val updated = historyStore.deleteMission(missionId)
            if (film.isNotEmpty() && updated.none { it.filmId == film }) Films.delete(applicationContext, film)
            AgentStateStore.update { it.copy(missions = updated) }
        }
    }

    override fun onClearAllMissions() {
        lifecycleScope.launch(Dispatchers.IO) {
            historyStore.clearAllMissions()
            Films.deleteAll(applicationContext)
            AgentStateStore.update { it.copy(missions = emptyList()) }
        }
    }

    override fun onExportMission(mission: MissionRecord) {
        val s = currentStrings()
        val exportText = historyStore.formatMissionExportText(mission, prefs.uiLanguage)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, mission.prompt.take(64).ifBlank { s.topTitlePilot })
            putExtra(Intent.EXTRA_TEXT, exportText)
        }
        startActivity(Intent.createChooser(sendIntent, s.exportMissionDesc))
    }

    override fun onSaveMemoryNote(key: String, value: String) {
        prefs.saveNote(key, value)
        AgentStateStore.update { it.copy(memoryNotes = prefs.getAllNotes()) }
    }

    override fun onDeleteMemoryNote(key: String) {
        prefs.deleteNote(key)
        AgentStateStore.update { it.copy(memoryNotes = prefs.getAllNotes()) }
    }

    override fun onLoadThumbnail(thumbnailId: String): Bitmap? {
        return historyStore.loadThumbnailBitmap(thumbnailId)
    }

    override fun onOpenDefaultAssistantSettings() {
        try {
            startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    override fun onOpenAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    override fun onOpenOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    override fun onOpenNotificationSettings() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    override fun onRequestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    override fun onRequestShizukuPermission() {
        val s = currentStrings()
        if (!ShizukuBridge.isBinderAlive()) {
            Toast.makeText(this, s.shizukuNotActiveToast, Toast.LENGTH_LONG).show()
            return
        }
        if (ShizukuBridge.isPermissionGranted()) {
            ShizukuBridge.ensureUserServiceBound()
            Toast.makeText(this, s.shizukuAlreadyGrantedToast, Toast.LENGTH_SHORT).show()
        } else {
            ShizukuBridge.requestPermission()
        }
        refreshPermissions()
    }

    @SuppressLint("BatteryLife")
    override fun onRequestIgnoreBattery() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    override fun onAuthenticateSensitiveAction(
        reason: String,
        onApproved: () -> Unit,
        onDenied: (String) -> Unit
    ) {
        authenticateWithCryptoGate(
            subtitle = reason,
            onApproved = onApproved,
            onDenied = onDenied
        )
    }

    override fun onOpenAppInfo() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    override fun onOpenOemCompatibilitySettings() {
        DeviceCompatibility.openOemOptimizationSettings(this)
    }

    override fun onTestUnlockNow(onResult: (String) -> Unit) {
        val s = currentStrings()
        onAuthenticateSensitiveAction(
            reason = s.grpPin,
            onApproved = {
                lifecycleScope.launch {
                    val (_, msg) = DevicePowerUnlockManager(this@MainActivity, prefs).wakeAndUnlock()
                    onResult(msg)
                }
            },
            onDenied = onResult
        )
    }

    override fun onTestShizukuNow(onResult: (String) -> Unit) {
        val s = currentStrings()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { ShizukuBridge.selfTest() }
            refreshPermissions()
            val msg = if (res.isSuccess) {
                String.format(s.shizukuTestOkFmt, res.stdout.replace('\n', ' ').take(90))
            } else {
                String.format(s.shizukuTestFailFmt, res.exitCode, res.stderr.take(90))
            }
            onResult(msg)
        }
    }

    override fun onSettingsChanged() {
        refreshPermissions()
        SkyPilotWidgetProvider.updateAllWidgets(this)
    }

    override fun onThemeChanged() {
        uiRevision++
    }

    override fun onLanguageChanged() {
        uiRevision++
        AgentStateStore.update { it.copy(currentActionBanner = "") }
        SkyPilotWidgetProvider.updateAllWidgets(this)
    }

    companion object {
        private var coveredByOtherApp: WeakReference<MainActivity>? = null

        /**
         * Puts SkyPilot behind the home screen while it works in another app. Otherwise "back" out of that app shows SkyPilot
         * again, and the task goes wrong from there.
         */
        fun stepAside() {
            val covered = coveredByOtherApp?.get() ?: return
            coveredByOtherApp = null
            covered.runOnUiThread { if (!covered.isFinishing) covered.moveTaskToBack(true) }
        }

        private const val BIOMETRIC_GATE_KEY_ALIAS = "skypilot_biometric_gate_v1"
    }
}
