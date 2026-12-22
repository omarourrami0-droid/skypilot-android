package com.skypilot.agent.ui

import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import com.skypilot.agent.i18n.DeckCopy
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.SavedRoutine
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.CockpitNavBar
import com.skypilot.agent.ui.components.CockpitNavRail
import com.skypilot.agent.ui.components.NavDestinationItem
import kotlinx.coroutines.launch

interface SkyPilotActions {
    fun onStartOrStop()
    fun onToggleMute()
    fun onToggleVision()
    fun onSendText(text: String)
    fun onSelectTrustLevel(level: TrustLevel, onResult: (String) -> Unit)
    fun onSaveMissionAsRoutine(mission: MissionRecord, onResult: (String) -> Unit)
    fun onRunRoutine(routine: SavedRoutine)
    fun onDeleteRoutine(routineId: String)
    fun onSetAutomationEnabled(automationId: String, enabled: Boolean)
    fun onDeleteAutomation(automationId: String)
    fun onScheduleDaily(prompt: String, hour: Int, minute: Int, onResult: (String) -> Unit)
    fun onTakeOver()
    fun onShareFilm(filmId: String)
    fun onCarryOn()
    fun onDeleteMission(missionId: String)
    fun onClearAllMissions()
    fun onExportMission(mission: MissionRecord)
    fun onSaveMemoryNote(key: String, value: String)
    fun onDeleteMemoryNote(key: String)
    fun onLoadThumbnail(thumbnailId: String): Bitmap?
    fun onOpenDefaultAssistantSettings()
    fun onOpenAccessibilitySettings()
    fun onOpenOverlaySettings()
    fun onOpenNotificationSettings()
    fun onRequestRuntimePermissions()
    fun onRequestShizukuPermission()
    fun onRequestIgnoreBattery()
    fun onAuthenticateSensitiveAction(reason: String, onApproved: () -> Unit, onDenied: (String) -> Unit)
    fun onOpenOemCompatibilitySettings()
    fun onOpenAppInfo()
    fun onTestUnlockNow(onResult: (String) -> Unit)
    fun onTestShizukuNow(onResult: (String) -> Unit)
    fun onSettingsChanged()
    fun onThemeChanged()
    fun onLanguageChanged()
}

/** Root: first-run setup, then Home, Activity and Settings. The bar disappears while SkyPilot works. */
@Composable
fun SkyPilotRootScreen(
    uiState: SessionUiState,
    prefs: SecurePrefs,
    actions: SkyPilotActions
) {
    // People who already use the app have consented before and never see the first-run setup.
    var setupDone by remember { mutableStateOf(prefs.setupDone || prefs.privacyConsentVersion >= SecurePrefs.CURRENT_PRIVACY_CONSENT_VERSION) }
    if (!setupDone) {
        Onboarding(uiState, prefs, actions) {
            prefs.setupDone = true
            setupDone = true
        }
        return
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showPrivacyConsentDialog by remember { mutableStateOf(false) }
    var pendingConsentAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val isExpandedWidth = LocalConfiguration.current.screenWidthDp >= 600
    val str = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current

    val gatedActions = remember(actions, prefs) {
        object : SkyPilotActions by actions {
            private fun runWithConsent(block: () -> Unit) {
                if (prefs.privacyConsentVersion >= SecurePrefs.CURRENT_PRIVACY_CONSENT_VERSION) {
                    block()
                } else {
                    pendingConsentAction = block
                    showPrivacyConsentDialog = true
                }
            }
            override fun onStartOrStop() {
                if (uiState.isRunning) actions.onStartOrStop()
                else runWithConsent { actions.onStartOrStop() }
            }
            override fun onSendText(text: String) {
                if (uiState.isRunning) actions.onSendText(text)
                else runWithConsent { actions.onSendText(text) }
            }
            override fun onRunRoutine(routine: SavedRoutine) {
                if (uiState.isRunning) actions.onRunRoutine(routine)
                else runWithConsent { actions.onRunRoutine(routine) }
            }
        }
    }

    // Starting something from Activity shows it at work.
    val homeActions = remember(gatedActions) {
        object : SkyPilotActions by gatedActions {
            override fun onSendText(text: String) {
                selectedTab = 0
                gatedActions.onSendText(text)
            }

            override fun onRunRoutine(routine: SavedRoutine) {
                selectedTab = 0
                gatedActions.onRunRoutine(routine)
            }
        }
    }

    BackHandler(enabled = selectedTab != 0) {
        if (selectedTab == 2 && settingsPage != SettingsPage.HOME) settingsPage = SettingsPage.HOME else selectedTab = 0
    }

    val hasCreds = prefs.hasCredentialsFor(uiState.activeModel)
    val missingSetupCount = remember(uiState.permissions, hasCreds) {
        var c = 0
        if (!hasCreds) c++
        if (!uiState.permissions.accessibilityEnabled) c++
        if (!uiState.permissions.microphoneGranted) c++
        c
    }

    val copy = remember(str.langCode) { DeckCopy.forCode(str.langCode) }
    val navItems = remember(str.langCode, missingSetupCount) {
        listOf(
            NavDestinationItem(label = copy.navHome, icon = Icons.Outlined.Home),
            NavDestinationItem(label = copy.navActivity, icon = Icons.AutoMirrored.Rounded.FormatListBulleted),
            NavDestinationItem(label = copy.navSettings, icon = Icons.Rounded.Tune, badgeCount = missingSetupCount)
        )
    }

    val showFeedback: (String) -> Unit = { msg ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (isExpandedWidth) {
            CockpitNavRail(
                items = navItems,
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it }
            )
        }

        Scaffold(
            modifier = Modifier.weight(1f),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!isExpandedWidth && !(selectedTab == 0 && uiState.isRunning)) {
                    CockpitNavBar(
                        items = navItems,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it; settingsPage = SettingsPage.HOME }
                    )
                }
            }
        ) { innerPadding ->
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val enterDur = if (reducedMotion) 0 else CockpitMotion.TabTransitionMs
                    val exitDur = if (reducedMotion) 0 else CockpitMotion.TabExitMs
                    fadeIn(tween(enterDur, easing = CockpitMotion.EaseOut)) togetherWith
                        fadeOut(tween(exitDur, easing = CockpitMotion.EaseOut))
                },
                label = "flightDeckTab",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) { tab ->
                when (tab) {
                    0 -> HomeScreen(
                        uiState = uiState,
                        missingSetupCount = missingSetupCount,
                        actions = gatedActions,
                        onOpenSetup = {
                            settingsPage = if (hasCreds) SettingsPage.ACCESS else SettingsPage.MODEL
                            selectedTab = 2
                        },
                        onOpenTrust = {
                            settingsPage = SettingsPage.HOME
                            selectedTab = 2
                        }
                    )

                    1 -> ActivityScreen(uiState, homeActions, showFeedback)

                    else -> SettingsScreen(
                        page = settingsPage,
                        onPage = { settingsPage = it },
                        onOpenModelSheet = { showModelSheet = true },
                        uiState = uiState,
                        prefs = prefs,
                        actions = gatedActions,
                        onFeedback = showFeedback
                    )
                }
            }
        }
    }

    if (showModelSheet) {
        ModelQuickPickerSheet(
            prefs = prefs,
            isSessionRunning = uiState.isRunning,
            onDismiss = { showModelSheet = false },
            onChanged = { msg ->
                actions.onSettingsChanged()
                showFeedback(msg)
            }
        )
    }

    if (showPrivacyConsentDialog) {
        val title = copy.privacyTitle
        val body = copy.privacyBody(uiState.activeModel.provider.displayName)
        val acceptLbl = copy.agree
        val cancelLbl = str.confirmCancelBtn
        AlertDialog(
            onDismissRequest = {
                showPrivacyConsentDialog = false
                pendingConsentAction = null
            },
            title = { Text(title, style = MaterialTheme.typography.titleLarge) },
            text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(onClick = {
                    prefs.privacyConsentVersion = SecurePrefs.CURRENT_PRIVACY_CONSENT_VERSION
                    showPrivacyConsentDialog = false
                    val next = pendingConsentAction
                    pendingConsentAction = null
                    next?.invoke()
                }) {
                    Text(acceptLbl)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPrivacyConsentDialog = false
                    pendingConsentAction = null
                }) {
                    Text(cancelLbl)
                }
            }
        )
    }
}
