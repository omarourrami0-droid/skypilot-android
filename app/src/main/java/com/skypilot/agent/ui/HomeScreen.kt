package com.skypilot.agent.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.i18n.DeckCopy
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.i18n.Suggestion
import com.skypilot.agent.live.AgentPhase
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.PlanStep
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.DeckButton
import com.skypilot.agent.ui.components.DeckComposer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/** Home: one question while idle, one full-colour field while SkyPilot works or waits for you. */
@Composable
fun HomeScreen(
    uiState: SessionUiState,
    missingSetupCount: Int,
    actions: SkyPilotActions,
    onOpenSetup: () -> Unit,
    onOpenTrust: () -> Unit
) {
    val reduced = LocalReducedMotion.current
    AnimatedContent(
        targetState = uiState.isRunning,
        transitionSpec = {
            fadeIn(tween(if (reduced) 0 else 220, easing = CockpitMotion.EaseOut)) togetherWith
                fadeOut(tween(if (reduced) 0 else 120, easing = CockpitMotion.EaseOut))
        },
        label = "homeMode"
    ) { running ->
        if (running) WorkingScreen(uiState, actions)
        else IdleScreen(uiState, missingSetupCount, actions, onOpenSetup, onOpenTrust)
    }
}

@Composable
private fun IdleScreen(
    uiState: SessionUiState,
    missingSetupCount: Int,
    actions: SkyPilotActions,
    onOpenSetup: () -> Unit,
    onOpenTrust: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current
    val copy = remember(str.langCode) { DeckCopy.forCode(str.langCode) }
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        val t = text.trim()
        if (t.isNotEmpty()) {
            text = ""
            actions.onSendText(t)
        }
    }

    Box(Modifier.fillMaxSize().background(scheme.background).imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("SkyPilot", style = MaterialTheme.typography.titleMedium, color = scheme.onBackground)
                Spacer(Modifier.weight(1f))
                val setup = missingSetupCount > 0
                Box(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = if (setup) onOpenSetup else onOpenTrust),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (setup) copy.setupLeft(missingSetupCount) else copy.trustChip.getValue(uiState.trustLevel),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (setup) semantic.onHold else scheme.onSurface,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (setup) semantic.hold else semantic.surface2)
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    )
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // With the keyboard open there is no room for the character; the question and the field matter then.
                val roomy = maxHeight > 420.dp
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                    if (roomy) {
                        Spacer(Modifier.height(20.dp))
                        Pointer(
                            mood = if (uiState.lastError != null) PointerMood.TROUBLE else PointerMood.IDLE,
                            size = 190.dp,
                            line = if (scheme.primary == semantic.go) Color.Transparent else scheme.onBackground,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(
                        copy.question,
                        style = MaterialTheme.typography.displaySmall,
                        color = scheme.onBackground,
                        modifier = Modifier.semantics { heading() }
                    )
                    uiState.lastError?.let { error ->
                        Text(
                            error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onErrorContainer,
                            modifier = Modifier
                                .padding(top = 16.dp)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(scheme.errorContainer)
                                .padding(16.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    copy.suggestions.forEachIndexed { i, s ->
                        SuggestionRow(s) { actions.onSendText(s.text) }
                        if (i < copy.suggestions.lastIndex) HorizontalDivider(color = semantic.hairline)
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }

            DeckComposer(
                text = text,
                onTextChange = { text = it },
                hint = copy.composerHint,
                onSend = send,
                onMic = actions::onStartOrStop,
                micDescription = copy.talk,
                sendDescription = str.sendDesc,
                container = semantic.surface1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun SuggestionRow(suggestion: Suggestion, onClick: () -> Unit) {
    val icon: ImageVector = when (suggestion.kind) {
        Suggestion.Kind.MESSAGES -> Icons.Rounded.ChatBubbleOutline
        Suggestion.Kind.MEDIA -> Icons.Outlined.PlayArrow
        Suggestion.Kind.SCHEDULE -> Icons.Rounded.Alarm
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(suggestion.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun WorkingScreen(uiState: SessionUiState, actions: SkyPilotActions) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current
    val copy = remember(str.langCode) { DeckCopy.forCode(str.langCode) }
    val reduced = LocalReducedMotion.current
    var text by rememberSaveable { mutableStateOf("") }

    val fieldTarget = when {
        uiState.handedOver -> scheme.background
        uiState.needsUser -> semantic.hold
        else -> semantic.go
    }
    val field by animateColorAsState(fieldTarget, tween(if (reduced) 0 else 260, easing = CockpitMotion.EaseInOut), label = "field")
    val ink = when {
        uiState.handedOver -> scheme.onBackground
        uiState.needsUser -> semantic.onHold
        else -> semantic.onGo
    }
    val muted = when {
        uiState.handedOver -> scheme.onSurfaceVariant
        uiState.needsUser -> semantic.onHold
        else -> semantic.onGoMuted
    }
    val phase = uiState.phase
    val headline = when {
        uiState.handedOver -> copy.yourTurn
        uiState.isCallPaused -> str.callPausedBanner
        uiState.networkStatusNote.isNotBlank() -> uiState.networkStatusNote
        uiState.needsUser -> copy.waitingForYou
        phase == AgentPhase.LISTENING -> copy.listening
        else -> uiState.currentActionBanner.ifBlank { com.skypilot.agent.i18n.AppStrings.phaseLabel(phase, str.langCode) }.trimEnd('.', '…')
    }
    val activeStep = uiState.planSteps.indexOfFirst { it.status == PlanStep.Status.ACTIVE }
    val under = when {
        uiState.handedOver -> copy.yourTurnSub
        uiState.liveCaption.isNotBlank() -> uiState.liveCaption
        else -> ""
    }
    val stepLine = when {
        uiState.handedOver || phase == AgentPhase.LISTENING -> ""
        activeStep >= 0 -> copy.stepOf(activeStep + 1, uiState.planSteps.size)
        uiState.stepCount > 0 -> copy.step(uiState.stepCount)
        else -> ""
    }

    Box(Modifier.fillMaxSize().background(field).imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("SkyPilot", style = MaterialTheme.typography.titleMedium, color = ink)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = actions::onToggleVision, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (uiState.isVisionStreaming) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        contentDescription = str.hudVisionDesc, tint = ink, modifier = Modifier.size(22.dp)
                    )
                }
                Box(Modifier.clip(CircleShape).background(ink.copy(alpha = 0.1f)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    SessionClock(uiState.sessionStartedAtMs, ink)
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val stage = (maxHeight - 190.dp).coerceIn(0.dp, 430.dp)
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
                    if (stage > 130.dp) {
                        Box(Modifier.fillMaxWidth().height(stage).padding(top = 12.dp), contentAlignment = Alignment.Center) {
                            val view = rememberLiveView()
                            if (view != null && !uiState.handedOver && !uiState.needsUser && phase != AgentPhase.LISTENING) {
                                LiveViewFrame(view, copy.seesThis, ink)
                            } else {
                                Pointer(
                                    mood = when {
                                        uiState.handedOver -> PointerMood.RESTING
                                        uiState.needsUser -> PointerMood.WAITING
                                        else -> PointerMood.of(phase)
                                    },
                                    size = 230.dp,
                                    fill = if (uiState.handedOver) semantic.go else Color.White,
                                    line = if (uiState.handedOver && scheme.primary == semantic.go) Color.Transparent else Color(SkyPilotPalette.Light.text),
                                    level = { AgentStateStore.audioEnergy.value }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        headline,
                        style = MaterialTheme.typography.headlineMedium,
                        color = ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    if (stepLine.isNotEmpty()) {
                        Text(stepLine, style = MaterialTheme.typography.bodyLarge.tabular(), color = muted, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (under.isNotEmpty()) {
                        Text(under, style = MaterialTheme.typography.bodyLarge, color = muted, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (!uiState.handedOver) PlanList(uiState.planSteps, ink, muted, field)
                    Spacer(Modifier.height(14.dp))
                }
            }

            val duplex = uiState.activeModel == LiveModel.GEMINI_LIVE_DUPLEX_1
            DeckComposer(
                text = text,
                onTextChange = { text = it },
                hint = if (duplex) str.duplexPlaceholder else copy.composerRunningHint,
                onSend = {
                    val t = text.trim()
                    if (t.isNotEmpty()) {
                        text = ""
                        actions.onSendText(t)
                    }
                },
                onMic = actions::onToggleMute,
                micDescription = if (uiState.isMuted) copy.micOff else copy.micOn,
                sendDescription = str.sendDesc,
                container = semantic.surface1,
                micMuted = uiState.isMuted,
                textEnabled = !duplex,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val busy = phase == AgentPhase.ACTING || phase == AgentPhase.THINKING
                if (uiState.handedOver) {
                    DeckButton(copy.carryOn, actions::onCarryOn, scheme.primary, scheme.onPrimary, Modifier.weight(1.3f), Icons.Rounded.PlayArrow)
                } else if (busy) {
                    DeckButton(copy.takeOver, actions::onTakeOver, ink.copy(alpha = 0.1f), ink, Modifier.weight(1.3f), Icons.Rounded.PanTool)
                }
                val solid = if (uiState.handedOver) semantic.surface2 else ink
                val onSolid = if (uiState.handedOver) scheme.onSurface else Color.White
                DeckButton(copy.stop, actions::onStartOrStop, solid, onSolid, Modifier.weight(1f), Icons.Rounded.Stop, iconTint = semantic.hold)
            }
        }
    }
}

@Composable
private fun PlanList(steps: List<PlanStep>, ink: Color, muted: Color, field: Color) {
    if (steps.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        steps.forEach { step ->
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                val done = step.status == PlanStep.Status.DONE
                val active = step.status == PlanStep.Status.ACTIVE
                Box(
                    Modifier.size(22.dp).clip(CircleShape).background(if (done || active) ink else ink.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (done) Icon(Icons.Rounded.Check, null, tint = field, modifier = Modifier.size(15.dp))
                    if (active) Box(Modifier.size(9.dp).clip(CircleShape).background(field))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    step.title,
                    style = if (active) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                    color = if (active) ink else muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun rememberLiveView(): Bitmap? {
    val jpeg by AgentStateStore.liveView.collectAsState()
    val bitmap by produceState<Bitmap?>(null, jpeg) {
        value = jpeg?.let { withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) } }
    }
    return bitmap
}

/** The exact picture the model received last, including the numbers it uses to name controls. */
@Composable
private fun LiveViewFrame(view: Bitmap, description: String, ink: Color) {
    Image(
        bitmap = view.asImageBitmap(),
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxHeight()
            .aspectRatio(view.width / view.height.toFloat(), matchHeightConstraintsFirst = true)
            .clip(RoundedCornerShape(20.dp))
            .background(ink)
            .padding(3.dp)
            .clip(RoundedCornerShape(17.dp))
    )
}

@Composable
private fun SessionClock(startedAtMs: Long, color: Color) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val s = if (startedAtMs > 0) ((now - startedAtMs) / 1000).coerceAtLeast(0) else 0
    Text(String.format(Locale.US, "%d:%02d", s / 60, s % 60), style = MaterialTheme.typography.labelLarge.tabular(), color = color)
}
