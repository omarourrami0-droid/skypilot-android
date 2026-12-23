package com.skypilot.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.i18n.AppLanguage
import com.skypilot.agent.config.KeyTester
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.DeckCopy
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.i18n.describe
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.DeckButton
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SlidingSegmentedControl
import kotlinx.coroutines.launch

private const val GEMINI_KEY_PAGE = "https://aistudio.google.com/apikey"

private enum class SetupStep { WELCOME, PRIVACY, KEY, TOUCH, MIC, BATTERY, READY }

/** First run: one idea per screen, each permission asked where its reason is explained, everything skippable but consent. */
@Composable
fun Onboarding(uiState: SessionUiState, prefs: SecurePrefs, actions: SkyPilotActions, onDone: () -> Unit) {
    val str = LocalStrings.current
    val copy = remember(str.langCode) { DeckCopy.forCode(str.langCode) }
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val reduced = LocalReducedMotion.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var index by rememberSaveable { mutableIntStateOf(0) }
    var key by remember { mutableStateOf("") }
    var keyMessage by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val step = SetupStep.entries[index]
    val permissions = uiState.permissions
    val next = { if (index < SetupStep.entries.lastIndex) index++ }

    BackHandler(enabled = index > 0) { index-- }

    val field = if (step == SetupStep.WELCOME || step == SetupStep.READY) semantic.go else scheme.background
    val onField = if (field == semantic.go) semantic.onGo else scheme.onBackground
    val onFieldMuted = if (field == semantic.go) semantic.onGoMuted else scheme.onSurfaceVariant

    Box(Modifier.fillMaxSize().background(field).imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
            AnimatedContent(
                targetState = step,
                transitionSpec = { fadeIn(tween(if (reduced) 0 else 220)) togetherWith fadeOut(tween(if (reduced) 0 else 100)) },
                label = "setup",
                modifier = Modifier.weight(1f)
            ) { s ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    if (s == SetupStep.WELCOME) {
                        val codes = listOf(AppLanguage.ENGLISH.code, AppLanguage.ARABIC.code, AppLanguage.FRENCH.code)
                        Spacer(Modifier.height(16.dp))
                        SlidingSegmentedControl(
                            items = listOf(SegmentItem("English"), SegmentItem("العربية"), SegmentItem("Français")),
                            selectedIndex = codes.indexOf(str.langCode).coerceAtLeast(0),
                            onSelect = { prefs.uiLanguage = codes[it]; actions.onLanguageChanged() },
                            trackColor = onField.copy(alpha = 0.1f), thumbColor = onField, selectedContentColor = semantic.go
                        )
                    }
                    Spacer(Modifier.height(if (s == SetupStep.WELCOME) 44.dp else 56.dp))
                    Pointer(
                        mood = when (s) {
                            SetupStep.WELCOME, SetupStep.READY -> PointerMood.HAPPY
                            SetupStep.PRIVACY -> PointerMood.WAITING
                            SetupStep.KEY -> PointerMood.THINKING
                            SetupStep.TOUCH -> PointerMood.ACTING
                            SetupStep.MIC -> PointerMood.LISTENING
                            SetupStep.BATTERY -> PointerMood.RESTING
                        },
                        size = 200.dp,
                        fill = if (field == semantic.go) androidx.compose.ui.graphics.Color.White else semantic.go,
                        line = if (field != semantic.go && scheme.primary == semantic.go) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color(SkyPilotPalette.Light.text),
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                    Spacer(Modifier.height(32.dp))
                    val (title, body) = when (s) {
                        SetupStep.WELCOME -> copy.welcomeTitle to copy.welcomeBody
                        SetupStep.PRIVACY -> copy.privacyTitle to copy.privacyBody(uiState.activeModel.provider.displayName)
                        SetupStep.KEY -> copy.keyTitle to copy.keyBody
                        SetupStep.TOUCH -> copy.touchTitle to copy.touchBody
                        SetupStep.MIC -> copy.micTitle to copy.micBody
                        SetupStep.BATTERY -> copy.batteryTitle to copy.batteryBody
                        SetupStep.READY -> copy.readyTitle to copy.readyBody
                    }
                    Text(title, style = MaterialTheme.typography.displaySmall, color = onField, modifier = Modifier.semantics { heading() })
                    Text(body, style = MaterialTheme.typography.bodyLarge, color = onFieldMuted, modifier = Modifier.padding(top = 10.dp))
                    if (s == SetupStep.TOUCH && !permissions.accessibilityEnabled) {
                        Text(copy.touchBlocked, style = MaterialTheme.typography.bodyMedium, color = onFieldMuted, modifier = Modifier.padding(top = 16.dp))
                        TextButton(onClick = actions::onOpenAppInfo) { Text(copy.openAppInfo, color = onField) }
                    }
                    if (s == SetupStep.KEY) {
                        TextButton(onClick = { uri.openUri(GEMINI_KEY_PAGE) }, modifier = Modifier.padding(top = 6.dp)) { Text(copy.getKey, color = onField) }
                        KeyField(key, copy.keyField) { key = it; keyMessage = "" }
                        if (keyMessage.isNotEmpty()) {
                            Text(keyMessage, style = MaterialTheme.typography.bodyMedium, color = onField, modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            val granted = when (step) {
                SetupStep.KEY -> prefs.hasCredentialsFor(uiState.activeModel) && key.isBlank()
                SetupStep.TOUCH -> permissions.accessibilityEnabled
                SetupStep.MIC -> permissions.microphoneGranted
                SetupStep.BATTERY -> permissions.batteryOptimizationIgnored
                else -> true
            }
            val main = when {
                step == SetupStep.PRIVACY -> copy.agree
                step == SetupStep.READY -> copy.start
                granted -> copy.next
                step == SetupStep.KEY -> if (testing) copy.testingKey else copy.saveAndTest
                else -> copy.allow
            }
            DeckButton(
                text = main,
                enabled = !testing && !(step == SetupStep.KEY && !granted && key.isBlank()),
                onClick = {
                    when {
                        step == SetupStep.PRIVACY -> {
                            prefs.privacyConsentVersion = SecurePrefs.CURRENT_PRIVACY_CONSENT_VERSION
                            next()
                        }
                        step == SetupStep.READY -> onDone()
                        granted -> next()
                        step == SetupStep.KEY -> {
                            testing = true
                            scope.launch {
                                val result = KeyTester.test(AiProvider.GEMINI, key)
                                keyMessage = copy.describe(result)
                                testing = false
                                if (result == KeyTester.Result.Works) {
                                    prefs.setApiKeyFor(AiProvider.GEMINI, key.trim())
                                    key = ""
                                    actions.onSettingsChanged()
                                }
                            }
                        }
                        step == SetupStep.TOUCH -> actions.onOpenAccessibilitySettings()
                        step == SetupStep.MIC -> actions.onRequestRuntimePermissions()
                        else -> actions.onRequestIgnoreBattery()
                    }
                },
                container = onField,
                content = if (field == semantic.go) semantic.go else scheme.background,
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!granted) {
                    TextButton(onClick = next, modifier = Modifier.weight(1f)) { Text(copy.later, color = onFieldMuted, textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun KeyField(value: String, hint: String, onChange: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(RoundedCornerShape(18.dp)).background(LocalCockpitColors.current.surface1).padding(horizontal = 18.dp, vertical = 16.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
        BasicTextField(value, onChange, singleLine = true, visualTransformation = PasswordVisualTransformation(), textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.onSurface), modifier = Modifier.fillMaxWidth())
    }
}
