package com.skypilot.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.i18n.DeckCopy
import com.skypilot.agent.i18n.DeveloperCopy
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.i18n.SettingsCopy
import com.skypilot.agent.live.PermissionSnapshot
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.ActionRow
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.ReadinessStatusRow
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SettingsSection
import com.skypilot.agent.ui.components.SlidingSegmentedControl

/** "Ask me before": the one setting that decides how much SkyPilot does alone, explained in one sentence. */
@Composable
fun TrustCard(current: TrustLevel, copy: DeckCopy, onSelect: (TrustLevel) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val levels = TrustLevel.entries
    SettingsSection(title = null) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(copy.askMeBefore, style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(copy.trustExplained.getValue(current), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            SlidingSegmentedControl(
                items = levels.map { lvl ->
                    val guarded = lvl.level > current.level && lvl.level >= TrustLevel.AUTONOMOUS.level
                    SegmentItem(copy.trustShort.getValue(lvl), if (guarded) Icons.Rounded.Fingerprint else null, if (guarded) str.biometricRequiredDesc else null)
                },
                selectedIndex = levels.indexOf(current).coerceAtLeast(0),
                onSelect = { levels.getOrNull(it)?.let(onSelect) },
                trackColor = scheme.background,
                thumbColor = scheme.primary,
                selectedContentColor = scheme.onPrimary,
                compactWhenCrowded = true
            )
        }
    }
}

fun PermissionSnapshot.missingCount(): Int =
    listOf(accessibilityEnabled, microphoneGranted, notificationsListenerEnabled, overlayGranted, batteryOptimizationIgnored).count { !it }

@Composable
fun SettingsHome(uiState: SessionUiState, prefs: SecurePrefs, copy: DeckCopy, onPage: (SettingsPage) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val missing = uiState.permissions.missingCount()
    val dev = DeveloperCopy.forCode(prefs.uiLanguage)
    val rows: List<Triple<SettingsPage, ImageVector, Pair<String, String>>> = listOf(
        Triple(SettingsPage.ACCESS, Icons.Rounded.PhonelinkSetup, copy.phoneAccess to if (missing == 0) copy.phoneAccessAll else copy.phoneAccessMissing(missing)),
        Triple(SettingsPage.MODEL, Icons.Rounded.Memory, copy.aiModel to if (prefs.hasCredentialsFor(uiState.activeModel)) uiState.activeModel.displayName else copy.keyMissing),
        Triple(SettingsPage.VOICE, Icons.Rounded.GraphicEq, copy.voiceLanguage to prefs.voiceName),
        Triple(SettingsPage.SCREEN, Icons.Rounded.PictureInPictureAlt, copy.onScreen to copy.onScreenSub),
        Triple(SettingsPage.SKILLS, Icons.Rounded.AutoStories, dev.skills to dev.skillsSub),
        Triple(SettingsPage.PRIVACY, Icons.Outlined.Shield, copy.privacy to copy.privacySub),
        Triple(SettingsPage.LOOK, Icons.Outlined.Palette, copy.lookLanguage to ""),
        Triple(SettingsPage.COMPUTER, Icons.Rounded.Laptop, dev.computer to dev.computerSub),
        Triple(SettingsPage.ADVANCED, Icons.Rounded.Tune, copy.advanced to copy.advancedSub)
    )
    Column {
        rows.forEachIndexed { i, (page, icon, texts) ->
            val alert = (page == SettingsPage.ACCESS && missing > 0) || (page == SettingsPage.MODEL && !prefs.hasCredentialsFor(uiState.activeModel))
            ActionRow(
                title = texts.first,
                subtitle = texts.second,
                onClick = { onPage(page) },
                leadingIcon = icon,
                leadingTint = if (alert) semantic.warning else scheme.onBackground
            )
            if (i < rows.lastIndex) GroupedDivider(startInset = 52.dp)
        }
    }
}

@Composable
fun AccessList(permissions: PermissionSnapshot, copy: DeckCopy, sc: SettingsCopy, actions: SkyPilotActions) {
    val scheme = MaterialTheme.colorScheme
    val rows = listOf(
        Triple(sc.touch, permissions.accessibilityEnabled, actions::onOpenAccessibilitySettings),
        Triple(sc.mic, permissions.microphoneGranted, actions::onRequestRuntimePermissions),
        Triple(sc.overlay, permissions.overlayGranted, actions::onOpenOverlaySettings),
        Triple(sc.notifications, permissions.notificationsListenerEnabled, actions::onOpenNotificationSettings),
        Triple(sc.battery, permissions.batteryOptimizationIgnored, actions::onRequestIgnoreBattery)
    )
    SettingsSection(title = null) {
        rows.forEachIndexed { i, (texts, ready, action) ->
            ReadinessStatusRow(texts.first, texts.second, ready, sc.on, sc.turnOn, action)
            if (i < rows.lastIndex) GroupedDivider(startInset = 52.dp)
        }
    }
    if (!permissions.accessibilityEnabled) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text(copy.touchBlocked, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            TextButton(onClick = actions::onOpenAppInfo) { Text(copy.openAppInfo, color = scheme.onBackground) }
        }
    }
}

@Composable
fun ShizukuRow(permissions: PermissionSnapshot, sc: SettingsCopy, actions: SkyPilotActions, onFeedback: (String) -> Unit) {
    val str = LocalStrings.current
    if (permissions.shizukuGranted) {
        ActionRow(sc.shizuku.first, str.shizukuConnected, { actions.onTestShizukuNow(onFeedback) }, trailingText = sc.on, showChevron = false)
    } else {
        ReadinessStatusRow(sc.shizuku.first, sc.shizuku.second, false, sc.on, sc.turnOn, actions::onRequestShizukuPermission)
    }
}
