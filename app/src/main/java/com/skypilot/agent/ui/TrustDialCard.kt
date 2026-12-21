package com.skypilot.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skypilot.agent.compat.DeviceCompatibility
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.PermissionSnapshot
import com.skypilot.agent.ui.components.ActionRow
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.ReadinessStatusRow
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SettingsSection
import com.skypilot.agent.ui.components.SlidingSegmentedControl

/**
 * Flight Deck Autonomy selector (decoupled from system readiness — no conflated 6/6 ring):
 * - Tier name in semantic tier colour + 1-line animated description.
 * - 4-part sliding segmented control (Read · Confirm · Auto · Full) with tier-tinted thumb
 *   and 14dp fingerprint indicator on higher tiers requiring biometric confirmation.
 */
@Composable
fun AutonomySection(
    currentTrust: TrustLevel,
    onSelectTrust: (TrustLevel) -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val reducedMotion = LocalReducedMotion.current
    val isLight = scheme.background.luminance() > 0.5f

    val targetTierColor = when (currentTrust) {
        TrustLevel.READ_ONLY -> scheme.onSurfaceVariant
        TrustLevel.INTERACTIVE -> scheme.primary
        TrustLevel.AUTONOMOUS -> semantic.warning
        TrustLevel.FULL_AUTHORITY -> semantic.success
    }

    val tierColor by animateColorAsState(
        targetValue = targetTierColor,
        animationSpec = if (reducedMotion) snap() else tween(220, easing = CockpitMotion.EaseInOut),
        label = "autonomyTierColor"
    )

    val levels = TrustLevel.entries
    val selectedIdx = levels.indexOf(currentTrust).coerceAtLeast(0)

    val segments = remember(currentTrust, str.langCode) {
        levels.map { lvl ->
            val label = when (lvl) {
                TrustLevel.READ_ONLY -> str.trustShortRead
                TrustLevel.INTERACTIVE -> str.trustShortInteractive
                TrustLevel.AUTONOMOUS -> str.trustShortAuto
                TrustLevel.FULL_AUTHORITY -> str.trustShortFull
            }
            val needsBio = lvl.level > currentTrust.level && lvl.level >= TrustLevel.AUTONOMOUS.level
            SegmentItem(
                label = label,
                icon = if (needsBio) Icons.Rounded.Fingerprint else null,
                iconDescription = if (needsBio) str.biometricRequiredDesc else null
            )
        }
    }

    SettingsSection(title = null, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = fd.autonomyTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = scheme.onSurface
                )
                Text(
                    text = AppStrings.trustTitle(currentTrust, str.langCode),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = tierColor
                )
            }

            Spacer(Modifier.height(4.dp))

            AnimatedContent(
                targetState = AppStrings.trustSubtitle(currentTrust, str.langCode),
                transitionSpec = {
                    val dur = if (reducedMotion) 0 else CockpitMotion.ShortTransitionMs
                    fadeIn(tween(dur, easing = CockpitMotion.EaseOut)) togetherWith
                        fadeOut(tween(dur / 2, easing = CockpitMotion.EaseOut))
                },
                label = "autonomySubtitle"
            ) { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(14.dp))

            SlidingSegmentedControl(
                items = segments,
                selectedIndex = selectedIdx,
                onSelect = { idx ->
                    levels.getOrNull(idx)?.let(onSelectTrust)
                },
                thumbColor = if (isLight) {
                    androidx.compose.ui.graphics.lerp(scheme.surfaceContainerLowest, tierColor, 0.16f)
                } else {
                    tierColor.copy(alpha = 0.22f)
                },
                selectedContentColor = scheme.onSurface,
                compactWhenCrowded = true
            )
        }
    }
}

/**
 * Flight Deck collapsible System Readiness group:
 * - Collapsed summary row: "● Ready · 6 of 6" (Runway) or "● Needs attention · X of 6" (Beacon).
 * - Expanded rows show quiet "✓ On" when granted and a single tonal "Enable" action only when missing.
 */
@Composable
fun ReadinessSection(
    permissions: PermissionSnapshot,
    actions: SkyPilotActions,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberCockpitHaptics()

    val readyScore = listOf(
        permissions.accessibilityEnabled,
        permissions.overlayGranted,
        permissions.microphoneGranted,
        permissions.notificationsListenerEnabled,
        permissions.shizukuGranted,
        permissions.batteryOptimizationIgnored
    ).count { it }
    val allReady = readyScore == 6

    var expanded by rememberSaveable { mutableStateOf(!allReady) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(if (reducedMotion) 0 else 180, easing = CockpitMotion.EaseOut),
        label = "readinessChevron"
    )

    SettingsSection(title = fd.readinessTitle, modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) fd.collapseDesc else fd.expandDesc
                ) {
                    haptics.tap()
                    expanded = !expanded
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (allReady) semantic.success else semantic.warning)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = String.format(
                    if (allReady) fd.readinessReadyFmt else fd.readinessPendingFmt,
                    readyScore,
                    6
                ),
                style = MaterialTheme.typography.bodyLarge.tabular().copy(fontWeight = FontWeight.Medium),
                color = scheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) fd.collapseDesc else fd.expandDesc,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = chevronRotation }
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) fadeIn(tween(0)) else fadeIn(tween(220, easing = CockpitMotion.EaseOut)) +
                expandVertically(tween(220, easing = CockpitMotion.EaseOut)),
            exit = if (reducedMotion) fadeOut(tween(0)) else fadeOut(tween(160, easing = CockpitMotion.EaseOut)) +
                shrinkVertically(tween(160, easing = CockpitMotion.EaseOut))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                GroupedDivider()
                ReadinessStatusRow(
                    title = str.permA11yTitle,
                    subtitle = str.permA11ySub,
                    ready = permissions.accessibilityEnabled,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onOpenAccessibilitySettings
                )
                GroupedDivider(startInset = 52.dp)
                ReadinessStatusRow(
                    title = str.permShizukuTitle,
                    subtitle = when {
                        permissions.shizukuUserServiceActive -> str.shizukuFastActive
                        permissions.shizukuGranted -> str.shizukuConnected
                        permissions.shizukuRunning -> str.permShizukuRunningSub
                        else -> str.permShizukuStoppedSub
                    },
                    ready = permissions.shizukuGranted,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onRequestShizukuPermission
                )
                GroupedDivider(startInset = 52.dp)
                ReadinessStatusRow(
                    title = str.permRuntimeTitle,
                    subtitle = str.permRuntimeSub,
                    ready = permissions.microphoneGranted,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onRequestRuntimePermissions
                )
                GroupedDivider(startInset = 52.dp)
                ReadinessStatusRow(
                    title = str.permNotifTitle,
                    subtitle = str.permNotifSub,
                    ready = permissions.notificationsListenerEnabled,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onOpenNotificationSettings
                )
                GroupedDivider(startInset = 52.dp)
                ReadinessStatusRow(
                    title = str.permOverlayTitle,
                    subtitle = str.permOverlaySub,
                    ready = permissions.overlayGranted,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onOpenOverlaySettings
                )
                GroupedDivider(startInset = 52.dp)
                ReadinessStatusRow(
                    title = str.permBatteryTitle,
                    subtitle = str.permBatterySub,
                    ready = permissions.batteryOptimizationIgnored,
                    statusOnLabel = fd.statusOn,
                    actionLabel = fd.enableAction,
                    onAction = actions::onRequestIgnoreBattery
                )

                GroupedDivider()
                if (permissions.shizukuGranted) {
                    ActionRow(
                        title = str.testShizukuBtn,
                        subtitle = if (permissions.shizukuUserServiceActive) str.shizukuFastActive else str.shizukuConnected,
                        onClick = { actions.onTestShizukuNow(onFeedback) },
                        leadingIcon = Icons.Rounded.Terminal,
                        leadingTint = semantic.success,
                        showChevron = false
                    )
                } else {
                    ActionRow(
                        title = str.permShizukuTitle,
                        subtitle = if (permissions.shizukuRunning) str.shizukuTapToGrant else str.shizukuAutoDoctorStopped,
                        onClick = actions::onRequestShizukuPermission,
                        leadingIcon = Icons.Rounded.Warning,
                        leadingTint = semantic.warning,
                        showChevron = true
                    )
                }

                GroupedDivider()
                ActionRow(
                    title = str.btnDefaultAssistant,
                    subtitle = null,
                    onClick = actions::onOpenDefaultAssistantSettings,
                    leadingIcon = Icons.Rounded.Assistant,
                    leadingTint = scheme.primary,
                    showChevron = true
                )

                val oemAdvice = remember(str.langCode) { DeviceCompatibility.adviceFor(str.langCode) }
                GroupedDivider()
                ActionRow(
                    title = oemAdvice.headline,
                    subtitle = oemAdvice.steps.joinToString("\n"),
                    onClick = actions::onOpenOemCompatibilitySettings,
                    leadingIcon = Icons.Rounded.Build,
                    leadingTint = semantic.warning,
                    showChevron = true
                )
            }
        }
    }
}
