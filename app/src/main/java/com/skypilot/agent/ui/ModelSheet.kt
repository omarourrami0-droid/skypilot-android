package com.skypilot.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.security.SecureHttpClient
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SlidingSegmentedControl
import com.skypilot.agent.ui.components.orFallback

/**
 * Flight Deck Multi-Provider Model & Thinking Sheet:
 * Supports Google Gemini Live, OpenAI Realtime, Anthropic Claude, OpenRouter, and Local/Custom servers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelQuickPickerSheet(
    prefs: SecurePrefs,
    isSessionRunning: Boolean,
    onDismiss: () -> Unit,
    onChanged: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedModel by remember { mutableStateOf(prefs.model) }
    var selectedProvider by remember { mutableStateOf(prefs.model.provider) }
    var selectedThinking by remember { mutableStateOf(prefs.thinkingLevel) }
    var openRouterModel by remember { mutableStateOf(prefs.openRouterModelId) }
    var customBaseUrl by remember { mutableStateOf(prefs.customBaseUrl) }
    var customModel by remember { mutableStateOf(prefs.customModelId) }

    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val haptics = rememberCockpitHaptics()

    val providerModels = remember(selectedProvider) {
        LiveModel.entries.filter { it.provider == selectedProvider }
    }
    val providerTabs = AiProvider.entries
    val selectedProviderIdx = providerTabs.indexOf(selectedProvider).coerceAtLeast(0)

    val allowedThinkingLevels = remember(selectedModel) {
        if (selectedModel == LiveModel.GEMINI_LIVE_DUPLEX_1) {
            ThinkingLevel.entries.filter { it != ThinkingLevel.MINIMAL }
        } else {
            ThinkingLevel.entries.toList()
        }
    }
    val effectiveThinkingIndex = allowedThinkingLevels
        .indexOf(selectedThinking.effectiveFor(selectedModel))
        .coerceAtLeast(0)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = semantic.surface2.orFallback(scheme.surfaceContainerHigh),
        contentColor = scheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = str.modelSheetTitle,
                style = MaterialTheme.typography.titleLarge,
                color = scheme.onSurface
            )
            if (isSessionRunning) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = str.modelSheetStopHint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = semantic.warning
                )
            }

            Spacer(Modifier.height(12.dp))

            SlidingSegmentedControl(
                items = providerTabs.map { p ->
                    val short = when (p) {
                        AiProvider.GEMINI -> "Gemini"
                        AiProvider.OPENAI -> "OpenAI"
                        AiProvider.ANTHROPIC -> "Claude"
                        AiProvider.OPENROUTER -> "Router"
                        AiProvider.LOCAL_COMPAT -> "Local"
                    }
                    SegmentItem(label = short)
                },
                selectedIndex = selectedProviderIdx,
                onSelect = { idx ->
                    val chosen = providerTabs.getOrNull(idx) ?: return@SlidingSegmentedControl
                    selectedProvider = chosen
                    val firstModel = LiveModel.entries.firstOrNull { it.provider == chosen }
                    if (firstModel != null && selectedModel.provider != chosen) {
                        selectedModel = firstModel
                        prefs.model = firstModel
                        onChanged(String.format(str.modelSelectedFmt, firstModel.displayName))
                    }
                },
                trackColor = semantic.surface1.orFallback(scheme.surfaceContainerLow),
                compactWhenCrowded = true
            )

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(semantic.surface1.orFallback(scheme.surfaceContainerLow))
            ) {
                providerModels.forEachIndexed { idx, model ->
                    val selected = selectedModel == model
                    val hasCreds = prefs.hasCredentialsFor(model)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .clickable(role = Role.RadioButton) {
                                haptics.segmentTick()
                                selectedModel = model
                                prefs.model = model
                                if (model == LiveModel.GEMINI_LIVE_DUPLEX_1 && selectedThinking == ThinkingLevel.MINIMAL) {
                                    selectedThinking = ThinkingLevel.LOW
                                    prefs.thinkingLevel = ThinkingLevel.LOW
                                }
                                onChanged(String.format(str.modelSelectedFmt, model.displayName))
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioDot(selected = selected)
                        Spacer(Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = model.displayName,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = scheme.onSurface,
                                    modifier = Modifier.weight(1f, fill = false),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (hasCreds) semantic.success else semantic.warning)
                                )
                            }
                            Text(
                                text = AppStrings.modelSubtitle(model, str.langCode),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                    if (idx < providerModels.lastIndex) {
                        GroupedDivider(startInset = 48.dp)
                    }
                }
            }

            if (selectedModel == LiveModel.OPENROUTER_VISION) {
                Spacer(Modifier.height(14.dp))
                SheetCompactInput(
                    label = "OpenRouter Model ID",
                    value = openRouterModel,
                    placeholder = SecurePrefs.DEFAULT_OPENROUTER_MODEL,
                    onValueChange = {
                        openRouterModel = it
                        prefs.openRouterModelId = it
                    }
                )
            } else if (selectedModel == LiveModel.LOCAL_COMPAT_VISION) {
                Spacer(Modifier.height(14.dp))
                val (urlOk, urlMsg) = SecureHttpClient.validateEndpointUrl(customBaseUrl)
                SheetCompactInput(
                    label = "OpenAI-Compatible Base URL (HTTPS or Local LAN)",
                    value = customBaseUrl,
                    placeholder = SecurePrefs.DEFAULT_LOCAL_BASE_URL,
                    onValueChange = {
                        customBaseUrl = it
                        prefs.customBaseUrl = it
                    }
                )
                if (!urlOk) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = urlMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error
                    )
                }
                Spacer(Modifier.height(10.dp))
                SheetCompactInput(
                    label = "Model ID (Ollama / vLLM / Groq / DeepSeek)",
                    value = customModel,
                    placeholder = SecurePrefs.DEFAULT_LOCAL_MODEL,
                    onValueChange = {
                        customModel = it
                        prefs.customModelId = it
                    }
                )
            }

            if (selectedProvider == AiProvider.GEMINI) {
                Spacer(Modifier.height(20.dp))
                Text(
                    text = str.modelThinkingHint,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                SlidingSegmentedControl(
                    items = allowedThinkingLevels.map { lvl ->
                        SegmentItem(label = AppStrings.thinkingLabel(lvl, str.langCode))
                    },
                    selectedIndex = effectiveThinkingIndex,
                    onSelect = { index ->
                        val chosen = allowedThinkingLevels.getOrNull(index) ?: return@SlidingSegmentedControl
                        selectedThinking = chosen
                        prefs.thinkingLevel = chosen
                        onChanged(
                            String.format(
                                str.thinkingSelectedFmt,
                                AppStrings.thinkingLabel(chosen, str.langCode)
                            )
                        )
                    },
                    trackColor = semantic.surface1.orFallback(scheme.surfaceContainerLow),
                    compactWhenCrowded = true
                )
            }
        }
    }
}

@Composable
private fun SheetCompactInput(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(semantic.surface1.orFallback(scheme.surfaceContainerLow))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun RadioDot(selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 2.dp else 1.5.dp,
                color = if (selected) scheme.primary else scheme.outline,
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(scheme.primary)
            )
        }
    }
}
