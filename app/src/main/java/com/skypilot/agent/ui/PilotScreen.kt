package com.skypilot.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.LogEntry
import com.skypilot.agent.live.PlanStep
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.orFallback
import kotlinx.coroutines.delay
import java.util.Locale

private data class IntentChipItem(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit
)

/**
 * Flight Deck Pilot screen:
 * - Zero container borders on the canvas or dock (hairline only on focused input).
 * - Sculpted AGSL orb as the single bold visual focal point.
 * - Live timer & caption isolated in leaf composables so the screen never recomposes at 1Hz/20Hz.
 * - Thumb-zone dock holds the deduplicated Intent Rail, command composer, model picker, and live controls.
 */
@Composable
fun PilotScreen(
    uiState: SessionUiState,
    missingSetupCount: Int,
    actions: SkyPilotActions,
    onOpenModelSheet: () -> Unit,
    onNavigateSettings: () -> Unit,
    onNavigateTimeline: () -> Unit
) {
    var textCommand by rememberSaveable { mutableStateOf("") }
    var composerFocused by remember { mutableStateOf(false) }

    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val haptics = rememberCockpitHaptics()
    val reducedMotion = LocalReducedMotion.current

    val latestMission = uiState.missions.firstOrNull()
    val latestModelOrTool = remember(uiState.logs) {
        uiState.logs.lastOrNull {
            it.role == LogEntry.Role.MODEL || it.role == LogEntry.Role.TOOL || it.role == LogEntry.Role.ERROR
        }
    }

    val intentRailItems = remember(
        latestMission?.id,
        latestMission?.prompt,
        uiState.routines,
        str.langCode
    ) {
        buildList {
            val seenPrompts = HashSet<String>()
            if (latestMission != null) {
                val cleaned = AppStrings.cleanMissionPrompt(latestMission.prompt)
                if (cleaned.isNotBlank()) {
                    seenPrompts.add(cleaned.lowercase(Locale.ROOT))
                    add(
                        IntentChipItem(
                            key = "last_${latestMission.id}",
                            label = cleaned,
                            icon = Icons.Rounded.Replay,
                            onClick = { actions.onSendText(cleaned) }
                        )
                    )
                }
            }
            uiState.routines.take(5).forEach { rt ->
                val cleanedPrompt = AppStrings.cleanMissionPrompt(rt.prompt)
                val cleanedName = AppStrings.cleanMissionPrompt(rt.name).ifBlank { cleanedPrompt }
                val dedupeKey = cleanedPrompt.lowercase(Locale.ROOT)
                if (cleanedName.isNotBlank() && seenPrompts.add(dedupeKey)) {
                    add(
                        IntentChipItem(
                            key = "rt_${rt.id}",
                            label = cleanedName,
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { actions.onRunRoutine(rt) }
                        )
                    )
                }
            }
            add(IntentChipItem("qm_screen", str.qmSeeScreenTitle, Icons.Rounded.Visibility) { actions.onSendText(str.qmSeeScreenPrompt) })
            add(IntentChipItem("qm_notif", str.qmNotificationsTitle, Icons.Rounded.NotificationsActive) { actions.onSendText(str.qmNotificationsPrompt) })
            add(IntentChipItem("qm_status", str.qmStatusTitle, Icons.Rounded.BatteryChargingFull) { actions.onSendText(str.qmStatusPrompt) })
            add(IntentChipItem("qm_wa", str.qmWhatsAppTitle, Icons.Rounded.PhoneAndroid) { actions.onSendText(str.qmWhatsAppPrompt) })
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
        ) {
            // 1. Calm top bar: wordmark on start, live timer or quiet authority indicator on end.
            PilotTopBar(
                appName = fd.appName,
                uiState = uiState,
                missingSetupCount = missingSetupCount,
                fd = fd,
                onNavigateSettings = onNavigateSettings
            )

            // 2. Hero stage: sculpted orb + crisp status line + borderless live caption/plan stage.
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                val adaptiveOrbSize = when {
                    maxHeight < 330.dp -> 168.dp
                    maxHeight < 420.dp -> 204.dp
                    else -> 232.dp
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = maxHeight)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    LiveOrb(
                        phase = uiState.phase,
                        isRunning = uiState.isRunning,
                        audioEnergyProvider = { AgentStateStore.audioEnergy.value },
                        inputLevelProvider = { AgentStateStore.audioLevels.value.input },
                        outputLevelProvider = { AgentStateStore.audioLevels.value.output },
                        onClick = actions::onStartOrStop,
                        orbSize = adaptiveOrbSize
                    )

                    Spacer(Modifier.height(16.dp))

                    val isAlertBanner = uiState.isCallPaused || uiState.networkStatusNote.isNotBlank()
                    val statusHeadline = when {
                        uiState.isCallPaused -> str.callPausedBanner
                        uiState.networkStatusNote.isNotBlank() -> uiState.networkStatusNote
                        uiState.isRunning && uiState.stepCount > 0 -> {
                            val actionText = uiState.currentActionBanner.ifBlank {
                                AppStrings.phaseLabel(uiState.phase, str.langCode)
                            }
                            String.format(fd.stepStatusFmt, uiState.stepCount, actionText)
                        }
                        uiState.isRunning -> uiState.currentActionBanner.ifBlank {
                            AppStrings.phaseLabel(uiState.phase, str.langCode)
                        }
                        else -> AppStrings.phaseLabel(uiState.phase, str.langCode)
                    }

                    AnimatedContent(
                        targetState = statusHeadline,
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            } else {
                                (fadeIn(tween(160, easing = CockpitMotion.EaseOut)) +
                                    slideInVertically(tween(160, easing = CockpitMotion.EaseOut)) { (it * 0.18f).toInt() }) togetherWith
                                    fadeOut(tween(110, easing = CockpitMotion.EaseOut))
                            }
                        },
                        label = "pilotStatusHeadline"
                    ) { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.headlineSmall.tabular(),
                            color = if (isAlertBanner) semantic.warning else scheme.onBackground,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (!uiState.isRunning && uiState.lastError == null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = fd.tapOrType,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }

                    if (uiState.lastError != null) {
                        Spacer(Modifier.height(12.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(scheme.errorContainer)
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = uiState.lastError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onErrorContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (uiState.isRunning) {
                        LiveStageContent(
                            caption = uiState.liveCaption.ifBlank { latestModelOrTool?.text.orEmpty() },
                            planSteps = uiState.planSteps,
                            onOpenTimeline = onNavigateTimeline,
                            modifier = Modifier.padding(top = 14.dp)
                        )
                    }
                }
            }

            // 3. Bottom Flight Deck Dock (surface-1, radius 28 top, zero border).
            val dockShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(dockShape)
                    .background(semantic.dock.orFallback(scheme.surfaceContainerLow))
                    .padding(top = 12.dp, bottom = 8.dp)
            ) {
                if (missingSetupCount > 0) {
                    val setupInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(semantic.warningContainer)
                            .cockpitPressScale(setupInteraction)
                            .clickable(
                                interactionSource = setupInteraction,
                                indication = null,
                                role = Role.Button
                            ) {
                                haptics.tap()
                                onNavigateSettings()
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(semantic.warning)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = String.format(fd.finishSetupFmt, missingSetupCount),
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = semantic.warning,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                } else if (uiState.activeModel != LiveModel.GEMINI_LIVE_DUPLEX_1) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(
                            items = intentRailItems,
                            key = { it.key },
                            contentType = { "intentChip" }
                        ) { chip ->
                            IntentRailChip(
                                item = chip,
                                onClick = {
                                    haptics.confirm()
                                    chip.onClick()
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                // Tonal command composer (hairline border ONLY while focused).
                val isDuplex = uiState.activeModel == LiveModel.GEMINI_LIVE_DUPLEX_1
                val sendEnabled = textCommand.isNotBlank() && !isDuplex
                val sendInteraction = remember { MutableInteractionSource() }
                val composerShape = RoundedCornerShape(26.dp)
                val composerBg = semantic.surface2.orFallback(scheme.surfaceContainer)

                fun submitCommand() {
                    val trimmed = textCommand.trim()
                    if (trimmed.isNotEmpty() && !isDuplex) {
                        haptics.confirm()
                        actions.onSendText(trimmed)
                        textCommand = ""
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .heightIn(min = 52.dp)
                        .clip(composerShape)
                        .background(composerBg)
                        .then(
                            if (composerFocused) {
                                Modifier.border(1.dp, scheme.primary, composerShape)
                            } else {
                                Modifier
                            }
                        )
                        .padding(start = 18.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (textCommand.isEmpty()) {
                            Text(
                                text = if (isDuplex) str.duplexPlaceholder else str.inputPlaceholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = textCommand,
                            onValueChange = { textCommand = it },
                            enabled = !isDuplex,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                            cursorBrush = SolidColor(scheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { composerFocused = it.isFocused }
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .cockpitPressScale(sendInteraction, enabled = sendEnabled)
                            .clickable(
                                interactionSource = sendInteraction,
                                indication = null,
                                enabled = sendEnabled,
                                role = Role.Button,
                                onClick = ::submitCommand
                            )
                            .semantics { contentDescription = str.sendDesc },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (sendEnabled) scheme.primary else semantic.surface3.orFallback(scheme.surfaceContainerHighest)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                tint = if (sendEnabled) scheme.onPrimary else scheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                // Bottom utility row (thumb zone): Model · Thinking picker on start; Mic & Vision ONLY while live.
                val effectiveThink = uiState.thinkingLevel.effectiveFor(uiState.activeModel)
                val modelLabel = String.format(
                    fd.modelThinkingFmt,
                    uiState.activeModel.displayName.removePrefix("Gemini "),
                    AppStrings.thinkingLabel(effectiveThink, str.langCode)
                )
                val modelInteraction = remember { MutableInteractionSource() }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .cockpitPressScale(modelInteraction)
                            .clickable(
                                interactionSource = modelInteraction,
                                indication = null,
                                role = Role.Button
                            ) {
                                haptics.tap()
                                onOpenModelSheet()
                            }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = modelLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = str.selectModelDesc,
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    if (uiState.isRunning) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DockToggleButton(
                                icon = if (uiState.isVisionStreaming) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                description = str.hudVisionDesc,
                                active = uiState.isVisionStreaming,
                                activeContainer = scheme.primaryContainer,
                                activeContent = scheme.onPrimaryContainer,
                                onClick = {
                                    haptics.toggle(!uiState.isVisionStreaming)
                                    actions.onToggleVision()
                                }
                            )
                            DockToggleButton(
                                icon = if (uiState.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                description = if (uiState.isMuted) str.mutedLabel else str.micLabel,
                                active = !uiState.isMuted,
                                activeContainer = scheme.primaryContainer,
                                activeContent = scheme.onPrimaryContainer,
                                inactiveContainer = scheme.errorContainer,
                                inactiveContent = scheme.onErrorContainer,
                                onClick = {
                                    haptics.toggle(uiState.isMuted)
                                    actions.onToggleMute()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PilotTopBar(
    appName: String,
    uiState: SessionUiState,
    missingSetupCount: Int,
    fd: FlightDeckStrings,
    onNavigateSettings: () -> Unit
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val haptics = rememberCockpitHaptics()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = appName,
            style = MaterialTheme.typography.titleLarge,
            color = scheme.onBackground,
            maxLines = 1
        )

        if (uiState.isRunning) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (uiState.untrustedTaintActive) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(semantic.warningContainer)
                            .semantics { contentDescription = str.taintGuardBadge },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = semantic.warning,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                LiveSessionTimerPill(
                    startedAtMs = uiState.sessionStartedAtMs,
                    format = fd.liveTimerFmt
                )
            }
        } else {
            val statusInteraction = remember { MutableInteractionSource() }
            val dotColor = when {
                missingSetupCount > 0 -> semantic.warning
                uiState.permissions.shizukuGranted -> semantic.success
                uiState.permissions.accessibilityEnabled -> scheme.primary
                else -> semantic.warning
            }
            val label = AppStrings.trustTitle(uiState.trustLevel, str.langCode)
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .cockpitPressScale(statusInteraction)
                    .clickable(
                        interactionSource = statusInteraction,
                        indication = null,
                        role = Role.Button
                    ) {
                        haptics.tap()
                        onNavigateSettings()
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Isolated leaf composable for the 1Hz live session clock so ticking never recomposes [PilotScreen].
 */
@Composable
private fun LiveSessionTimerPill(
    startedAtMs: Long,
    format: String
) {
    var elapsedSec by remember(startedAtMs) { mutableLongStateOf(0L) }
    val reducedMotion = LocalReducedMotion.current
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(startedAtMs) {
        if (startedAtMs == 0L) {
            elapsedSec = 0L
            return@LaunchedEffect
        }
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    val dotAlphaState = if (!reducedMotion) {
        val transition = rememberInfiniteTransition(label = "liveTimerPulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = CockpitMotion.EaseInOut),
                repeatMode = RepeatMode.Reverse
            ),
            label = "liveTimerDotAlpha"
        )
    } else {
        null
    }

    val timerText = String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(semantic.surface2.orFallback(scheme.surfaceContainer))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .graphicsLayer { alpha = dotAlphaState?.value ?: 1f }
                .clip(CircleShape)
                .background(semantic.liveActive)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = String.format(format, timerText),
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = scheme.onSurface,
            maxLines = 1
        )
    }
}

/**
 * Isolated leaf composable for live spoken caption and active plan progress — borderless on canvas.
 */
@Composable
private fun LiveStageContent(
    caption: String,
    planSteps: List<PlanStep>,
    onOpenTimeline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberCockpitHaptics()

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (caption.isNotBlank()) {
            AnimatedContent(
                targetState = caption,
                transitionSpec = {
                    val dur = if (reducedMotion) 0 else 160
                    fadeIn(tween(dur, easing = CockpitMotion.EaseOut)) togetherWith
                        fadeOut(tween(dur / 2, easing = CockpitMotion.EaseOut))
                },
                label = "liveCaptionFade"
            ) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface.copy(alpha = 0.88f),
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable {
                            haptics.tap()
                            onOpenTimeline()
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        if (planSteps.isNotEmpty()) {
            val doneCount = planSteps.count { it.status == PlanStep.Status.DONE }
            val progress by animateFloatAsState(
                targetValue = (doneCount.toFloat() / planSteps.size.toFloat()).coerceIn(0f, 1f),
                animationSpec = if (reducedMotion) snap() else tween(240, easing = CockpitMotion.EaseOut),
                label = "livePlanProgress"
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = semantic.success,
                    trackColor = semantic.surface2.orFallback(scheme.surfaceContainerHighest),
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
                planSteps.take(4).forEach { step ->
                    val (icon, tint) = when (step.status) {
                        PlanStep.Status.DONE -> Icons.Rounded.CheckCircle to semantic.success
                        PlanStep.Status.ACTIVE -> Icons.Rounded.PlayArrow to scheme.primary
                        PlanStep.Status.PENDING -> Icons.Rounded.RadioButtonUnchecked to scheme.onSurfaceVariant
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = step.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (step.status == PlanStep.Status.PENDING) scheme.onSurfaceVariant else scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IntentRailChip(
    item: IntentChipItem,
    onClick: () -> Unit
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(semantic.surface2.orFallback(scheme.surfaceContainer))
            .cockpitPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = null,
            tint = scheme.primary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = item.label,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DockToggleButton(
    icon: ImageVector,
    description: String,
    active: Boolean,
    activeContainer: Color,
    activeContent: Color,
    inactiveContainer: Color = LocalCockpitColors.current.surface2.orFallback(MaterialTheme.colorScheme.surfaceContainer),
    inactiveContent: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(48.dp)
            .cockpitPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (active) activeContainer else inactiveContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) activeContent else inactiveContent,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
