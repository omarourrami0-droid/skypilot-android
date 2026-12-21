package com.skypilot.agent.ui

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
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Radar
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
    fun onTestUnlockNow(onResult: (String) -> Unit)
    fun onTestShizukuNow(onResult: (String) -> Unit)
    fun onSettingsChanged()
    fun onThemeChanged()
    fun onLanguageChanged()
}

/**
 * Flight Deck Root Shell:
 * - Compact widths: borderless 64dp [CockpitNavBar] with spring-sliding indicator pill.
 * - Expanded widths (>= 600dp): [CockpitNavRail] with vertical spring indicator.
 * - Asymmetric tab fade transitions (180ms enter / 120ms exit, instant in reduced motion).
 */
@Composable
fun SkyPilotRootScreen(
    uiState: SessionUiState,
    prefs: SecurePrefs,
    actions: SkyPilotActions
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0=Pilot, 1=Missions, 2=Authority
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

    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    val hasCreds = prefs.hasCredentialsFor(uiState.activeModel)
    val missingSetupCount = remember(uiState.permissions, hasCreds) {
        var c = 0
        if (!hasCreds) c++
        if (!uiState.permissions.accessibilityEnabled) c++
        if (!uiState.permissions.microphoneGranted) c++
        c
    }

    val navItems = remember(str.langCode, missingSetupCount) {
        listOf(
            NavDestinationItem(label = str.navPilot, icon = Icons.Rounded.Radar),
            NavDestinationItem(label = str.navMissions, icon = Icons.Rounded.History),
            NavDestinationItem(label = str.navAuthority, icon = Icons.Rounded.Tune, badgeCount = missingSetupCount)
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
                if (!isExpandedWidth) {
                    CockpitNavBar(
                        items = navItems,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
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
                    0 -> PilotScreen(
                        uiState = uiState,
                        missingSetupCount = missingSetupCount,
                        actions = gatedActions,
                        onOpenModelSheet = { showModelSheet = true },
                        onNavigateSettings = { selectedTab = 2 },
                        onNavigateTimeline = { selectedTab = 1 }
                    )

                    1 -> MissionsScreen(
                        uiState = uiState,
                        actions = gatedActions,
                        onFeedback = showFeedback
                    )

                    else -> AuthorityScreen(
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
        val effLang = com.skypilot.agent.i18n.AppStrings.resolveEffectiveCode(str.langCode)
        val (title, body, acceptLbl, cancelLbl) = when (effLang) {
            "ar" -> listOf(
                "شفافية الخصوصية والاتصال السحابي",
                "لتحكم SkyPilot بهاتفك صوتياً وبصرياً، يرسل لقطات الشاشة (المُنقّاة) والصوت إلى مزوّد الذكاء الاصطناعي الذي اخترته (${uiState.activeModel.provider.displayName}).\n\n• تطبيقات البنوك والمصادقة الثنائية ومديري كلمات المرور محمية تلقائياً ولا تُلتقط.\n• جميع مفاتيح API وأكواد القفل مشفّرة محلياً داخل Android Keystore ولا تغادر جهازك.\n• يمكنك الإيقاف فوراً في أي لحظة بزر الطوارئ أو بقول «توقف».",
                "أوافق وأبدأ",
                "إلغاء"
            )
            "fr" -> listOf(
                "Confidentialité & Envoi IA",
                "Pour contrôler votre téléphone, SkyPilot envoie les captures d'écran (masquées) et la voix au fournisseur choisi (${uiState.activeModel.provider.displayName}).\n\n• Banques, 2FA et gestionnaires de mots de passe sont bloqués par le Bouclier.\n• Vos clés API et codes restent chiffrés localement dans Android Keystore.\n• Arrêt instantané via le bouton rouge ou en disant « Stop ».",
                "Accepter et continuer",
                "Annuler"
            )
            else -> listOf(
                "Privacy & AI Data Disclosure",
                "To control your phone, SkyPilot sends redacted screen frames and voice to your selected AI provider (${uiState.activeModel.provider.displayName}).\n\n• Banking, 2FA authenticators, and password managers are automatically shielded.\n• All API keys and unlock credentials stay encrypted locally in Android Keystore.\n• Stop instantly anytime via the red kill switch or by saying \"Stop\".",
                "Accept & Continue",
                "Cancel"
            )
        }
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
