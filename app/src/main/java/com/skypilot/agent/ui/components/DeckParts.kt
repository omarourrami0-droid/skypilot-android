package com.skypilot.agent.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.live.MissionOutcome
import com.skypilot.agent.ui.LocalCockpitColors
import com.skypilot.agent.ui.cockpitPressScale
import com.skypilot.agent.ui.rememberCockpitHaptics

/** The one big button shape of the app. */
@Composable
fun DeckButton(
    text: String,
    onClick: () -> Unit,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = content,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberCockpitHaptics()
    Row(
        modifier
            .heightIn(min = 56.dp)
            .cockpitPressScale(interaction, enabled)
            .clip(CircleShape)
            .background(if (enabled) container else container.copy(alpha = 0.35f))
            .clickable(interaction, null, enabled, role = Role.Button) {
                haptics.tap()
                onClick()
            }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium, color = content, textAlign = TextAlign.Center)
    }
}

/** Text field with a round trailing button: talk while empty, send once there is text. */
@Composable
fun DeckComposer(
    text: String,
    onTextChange: (String) -> Unit,
    hint: String,
    onSend: () -> Unit,
    onMic: () -> Unit,
    micDescription: String,
    sendDescription: String,
    container: Color,
    modifier: Modifier = Modifier,
    micMuted: Boolean = false,
    textEnabled: Boolean = true
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberCockpitHaptics()
    val hasText = text.isNotBlank()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .clip(RoundedCornerShape(31.dp))
            .background(container)
            .padding(start = 22.dp, end = 7.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.weight(1f).padding(end = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) {
                Text(hint, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                enabled = textEnabled,
                maxLines = 4,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.onSurface),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (hasText) onSend() }),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Box(
            Modifier
                .size(48.dp)
                .cockpitPressScale(interaction)
                .clip(CircleShape)
                .background(if (micMuted && !hasText) scheme.errorContainer else scheme.primary)
                .clickable(interaction, null, role = Role.Button) {
                    haptics.confirm()
                    if (hasText) onSend() else onMic()
                }
                .semantics { contentDescription = if (hasText) sendDescription else micDescription },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = when {
                    hasText -> Icons.AutoMirrored.Rounded.Send
                    micMuted -> Icons.Rounded.MicOff
                    else -> Icons.Rounded.Mic
                },
                contentDescription = null,
                tint = when {
                    micMuted && !hasText -> scheme.onErrorContainer
                    scheme.primary == semantic.go -> scheme.onPrimary
                    else -> semantic.go
                },
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

/** Round mark for how a mission ended. Shape and colour both differ, so it never relies on colour alone. */
@Composable
fun OutcomeMark(outcomeKey: String, modifier: Modifier = Modifier) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (outcomeKey) {
        MissionOutcome.DONE -> semantic.go to semantic.onGo
        MissionOutcome.STOPPED -> semantic.surface3 to scheme.onSurface
        else -> semantic.hold to semantic.onHold
    }
    Box(modifier.size(28.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
        when (outcomeKey) {
            MissionOutcome.DONE -> Icon(Icons.Rounded.Check, null, tint = content, modifier = Modifier.size(18.dp))
            MissionOutcome.STOPPED -> Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.5.dp)).background(content))
            else -> Icon(Icons.Rounded.PriorityHigh, null, tint = content, modifier = Modifier.size(17.dp))
        }
    }
}

/** Title row of an inner page, with a back button that follows the reading direction. */
@Composable
fun DeckPageHeader(title: String, backDescription: String, onBack: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = backDescription, tint = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}
