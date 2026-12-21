package com.skypilot.agent.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.LogEntry
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.SavedRoutine
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SlidingSegmentedControl
import com.skypilot.agent.ui.components.orFallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Flight Deck Missions, Routines & Log screen:
 * - Zero container borders; rows live directly on canvas with inset 1dp hairlines.
 * - Single overflow menu in top bar for destructive Clear missions / Clear log (with confirmation dialogs).
 * - 3-part sliding segmented control (Missions · Routines · Log); Tools-only filter inside Log.
 * - All persisted prompts, outcomes, and step summaries are cleaned and localized at display time.
 */
@Composable
fun MissionsScreen(
    uiState: SessionUiState,
    actions: SkyPilotActions,
    onFeedback: (String) -> Unit
) {
    var selectedSegment by rememberSaveable { mutableIntStateOf(0) } // 0=Missions, 1=Routines, 2=Log
    var toolsOnly by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }
    var expandedMissionId by rememberSaveable { mutableStateOf<String?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var confirmClearMissions by remember { mutableStateOf(false) }
    var confirmClearLog by remember { mutableStateOf(false) }

    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val haptics = rememberCockpitHaptics()
    val clipboard = LocalClipboardManager.current
    val logListState = rememberLazyListState()
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val dateFormatter = remember { SimpleDateFormat("dd/MM HH:mm", Locale.US) }

    val normalizedQuery = remember(searchQuery) { searchQuery.trim().lowercase(Locale.getDefault()) }

    val filteredMissions = remember(uiState.missions, normalizedQuery, str.langCode) {
        if (normalizedQuery.isEmpty()) uiState.missions
        else uiState.missions.filter { m ->
            AppStrings.cleanMissionPrompt(m.prompt).lowercase(Locale.getDefault()).contains(normalizedQuery) ||
                AppStrings.localizedOutcome(m, str.langCode).lowercase(Locale.getDefault()).contains(normalizedQuery) ||
                m.steps.any { s ->
                    AppStrings.localizedStepLabel(s, str.langCode).lowercase(Locale.getDefault()).contains(normalizedQuery) ||
                        s.toolName.lowercase(Locale.getDefault()).contains(normalizedQuery)
                }
        }
    }

    val filteredRoutines = remember(uiState.routines, normalizedQuery) {
        if (normalizedQuery.isEmpty()) uiState.routines
        else uiState.routines.filter { rt ->
            AppStrings.cleanMissionPrompt(rt.name).lowercase(Locale.getDefault()).contains(normalizedQuery) ||
                AppStrings.cleanMissionPrompt(rt.prompt).lowercase(Locale.getDefault()).contains(normalizedQuery)
        }
    }

    val filteredLogs = remember(uiState.logs, toolsOnly, normalizedQuery) {
        val base = if (toolsOnly) uiState.logs.filter { it.role == LogEntry.Role.TOOL } else uiState.logs
        if (normalizedQuery.isEmpty()) base
        else base.filter { entry ->
            entry.text.lowercase(Locale.getDefault()).contains(normalizedQuery) ||
                entry.detail.lowercase(Locale.getDefault()).contains(normalizedQuery)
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
                .widthIn(max = 680.dp)
                .fillMaxSize()
        ) {
            // Top bar: display title + single overflow menu for Clear missions / Clear log
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = str.navMissions,
                    style = MaterialTheme.typography.headlineLarge,
                    color = scheme.onBackground,
                    maxLines = 1
                )

                Box {
                    IconButton(
                        onClick = {
                            haptics.tap()
                            menuExpanded = true
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = fd.moreActionsDesc,
                            tint = scheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = semantic.surface2.orFallback(scheme.surfaceContainerHigh)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = fd.clearMissions,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (uiState.missions.isNotEmpty()) scheme.error else scheme.onSurfaceVariant
                                )
                            },
                            enabled = uiState.missions.isNotEmpty(),
                            onClick = {
                                menuExpanded = false
                                confirmClearMissions = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = fd.clearLog,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (uiState.logs.isNotEmpty()) scheme.error else scheme.onSurfaceVariant
                                )
                            },
                            enabled = uiState.logs.isNotEmpty(),
                            onClick = {
                                menuExpanded = false
                                confirmClearLog = true
                            }
                        )
                    }
                }
            }

            // 3-part sliding segmented control
            SlidingSegmentedControl(
                items = listOf(
                    SegmentItem(fd.segMissions),
                    SegmentItem(fd.segRoutines),
                    SegmentItem(fd.segLog)
                ),
                selectedIndex = selectedSegment,
                onSelect = { selectedSegment = it },
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Spacer(Modifier.height(10.dp))

            // Borderless tonal search input (hairline only while focused)
            val searchShape = RoundedCornerShape(16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
                    .clip(searchShape)
                    .background(semantic.surface2.orFallback(scheme.surfaceContainer))
                    .then(
                        if (searchFocused) Modifier.border(1.dp, scheme.primary, searchShape) else Modifier
                    )
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = str.searchMissionsHint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { searchFocused = it.isFocused }
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            haptics.tap()
                            searchQuery = ""
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = str.clearLogsDesc,
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (selectedSegment == 2) {
                val filterInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (toolsOnly) scheme.primaryContainer
                                else semantic.surface2.orFallback(scheme.surfaceContainer)
                            )
                            .cockpitPressScale(filterInteraction)
                            .clickable(
                                interactionSource = filterInteraction,
                                indication = null,
                                role = Role.Checkbox
                            ) {
                                haptics.toggle(!toolsOnly)
                                toolsOnly = !toolsOnly
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (toolsOnly) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = scheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = fd.toolsOnly,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (toolsOnly) scheme.onPrimaryContainer else scheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(6.dp))
            }

            // Content per segment
            when (selectedSegment) {
                0 -> {
                    if (filteredMissions.isEmpty()) {
                        FlightDeckEmptyState(str.emptyMissionsTitle, str.emptyMissionsSubtitle)
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(
                                items = filteredMissions,
                                key = { _, m -> m.id },
                                contentType = { _, _ -> "missionRow" }
                            ) { index, mission ->
                                val cleanPrompt = AppStrings.cleanMissionPrompt(mission.prompt)
                                MissionCanvasRow(
                                    mission = mission,
                                    cleanPrompt = cleanPrompt,
                                    timeText = dateFormatter.format(Date(mission.startedAtMs)),
                                    expanded = expandedMissionId == mission.id,
                                    fd = fd,
                                    onToggleExpand = {
                                        haptics.tap()
                                        expandedMissionId = if (expandedMissionId == mission.id) null else mission.id
                                    },
                                    onLoadThumb = actions::onLoadThumbnail,
                                    onReplay = {
                                        haptics.confirm()
                                        actions.onSendText(cleanPrompt)
                                    },
                                    onSaveRoutine = {
                                        haptics.tap()
                                        actions.onSaveMissionAsRoutine(mission, onFeedback)
                                    },
                                    onExport = {
                                        haptics.tap()
                                        actions.onExportMission(mission)
                                    },
                                    onDelete = {
                                        haptics.reject()
                                        actions.onDeleteMission(mission.id)
                                    }
                                )
                                if (index < filteredMissions.lastIndex) {
                                    GroupedDivider(startInset = 70.dp)
                                }
                            }
                        }
                    }
                }

                1 -> {
                    if (filteredRoutines.isEmpty()) {
                        FlightDeckEmptyState(str.emptyRoutinesTitle, str.emptyRoutinesSubtitle)
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(
                                items = filteredRoutines,
                                key = { _, rt -> rt.id },
                                contentType = { _, _ -> "routineRow" }
                            ) { index, routine ->
                                RoutineCanvasRow(
                                    routine = routine,
                                    onRun = {
                                        haptics.confirm()
                                        actions.onRunRoutine(routine)
                                    },
                                    onDelete = {
                                        haptics.reject()
                                        actions.onDeleteRoutine(routine.id)
                                        onFeedback(str.routineDeletedMsg)
                                    }
                                )
                                if (index < filteredRoutines.lastIndex) {
                                    GroupedDivider(startInset = 16.dp)
                                }
                            }
                        }
                    }
                }

                else -> {
                    if (filteredLogs.isEmpty()) {
                        FlightDeckEmptyState(str.emptyLogsTitle, str.emptyLogsSubtitle)
                    } else {
                        LazyColumn(
                            state = logListState,
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(
                                items = filteredLogs,
                                key = { _, e -> e.id },
                                contentType = { _, e -> e.role }
                            ) { index, entry ->
                                LogCanvasRow(
                                    entry = entry,
                                    timeText = timeFormatter.format(Date(entry.timestampMs)),
                                    onCopy = {
                                        haptics.tap()
                                        clipboard.setText(AnnotatedString(entry.text))
                                        onFeedback(str.copiedMsg)
                                    }
                                )
                                if (index < filteredLogs.lastIndex) {
                                    GroupedDivider(startInset = 16.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClearMissions) {
        AlertDialog(
            onDismissRequest = { confirmClearMissions = false },
            containerColor = semantic.surface2.orFallback(scheme.surfaceContainerHigh),
            title = { Text(fd.clearMissions) },
            text = { Text(str.clearMissionsConfirm) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearMissions = false
                        haptics.reject()
                        actions.onClearAllMissions()
                        onFeedback(str.missionsClearedMsg)
                    },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(fd.clearMissions, color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearMissions = false },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(str.confirmCancelBtn)
                }
            }
        )
    }

    if (confirmClearLog) {
        AlertDialog(
            onDismissRequest = { confirmClearLog = false },
            containerColor = semantic.surface2.orFallback(scheme.surfaceContainerHigh),
            title = { Text(fd.clearLog) },
            text = { Text(fd.clearLogConfirm) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearLog = false
                        haptics.reject()
                        AgentStateStore.clearLogs()
                        onFeedback(str.logsCleared)
                    },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(fd.clearLog, color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearLog = false },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(str.confirmCancelBtn)
                }
            }
        )
    }
}

@Composable
private fun MissionCanvasRow(
    mission: MissionRecord,
    cleanPrompt: String,
    timeText: String,
    expanded: Boolean,
    fd: FlightDeckStrings,
    onToggleExpand: () -> Unit,
    onLoadThumb: (String) -> Bitmap?,
    onReplay: () -> Unit,
    onSaveRoutine: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(if (reducedMotion) 0 else 180, easing = CockpitMotion.EaseOut),
        label = "missionChevron"
    )
    val thumbIds = remember(mission.steps) {
        mission.steps.map { it.thumbnailId }.filter { it.isNotBlank() }.take(3)
    }
    val metaLine = remember(mission.id, mission.outcomeKey, mission.outcomeLabel, mission.steps.size, timeText, str.langCode) {
        val stepsText = AppStrings.stepsMeta(mission.steps.size, str.langCode)
        val outcomeText = AppStrings.localizedOutcome(mission, str.langCode)
        "$timeText · $stepsText · $outcomeText"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) fd.collapseDesc else fd.expandDesc,
                    onClick = onToggleExpand
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (mission.success) semantic.successContainer else scheme.errorContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (mission.success) Icons.Rounded.Check else Icons.Rounded.PriorityHigh,
                    contentDescription = null,
                    tint = if (mission.success) semantic.success else scheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = cleanPrompt.ifBlank { str.navMissions },
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                    maxLines = if (expanded) 4 else 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = if (mission.success) scheme.onSurfaceVariant else scheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 70.dp, end = 16.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (mission.steps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        mission.steps.take(6).forEachIndexed { i, step ->
                            val stepText = AppStrings.localizedStepLabel(step, str.langCode)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${i + 1}.",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = scheme.onSurfaceVariant,
                                    modifier = Modifier.width(22.dp)
                                )
                                Text(
                                    text = stepText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (thumbIds.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        thumbIds.forEach { tid ->
                            EncryptedThumbnailPreview(tid, onLoadThumb)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val replayInteraction = remember { MutableInteractionSource() }
                    Button(
                        onClick = onReplay,
                        interactionSource = replayInteraction,
                        modifier = Modifier
                            .sizeIn(minHeight = 48.dp)
                            .cockpitPressScale(replayInteraction)
                    ) {
                        Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(str.replayBtn, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                    TextButton(
                        onClick = onSaveRoutine,
                        modifier = Modifier.sizeIn(minHeight = 48.dp)
                    ) {
                        Text(
                            text = str.saveRoutineBtn,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onExport, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = str.exportMissionDesc,
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = str.deleteMissionDesc,
                            tint = scheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EncryptedThumbnailPreview(
    thumbnailId: String,
    onLoadThumb: (String) -> Bitmap?
) {
    var bmp by remember(thumbnailId) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(thumbnailId) {
        bmp = withContext(Dispatchers.IO) { onLoadThumb(thumbnailId) }
    }
    val loaded = bmp
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(width = 64.dp, height = 104.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    }
}

@Composable
private fun RoutineCanvasRow(
    routine: SavedRoutine,
    onRun: () -> Unit,
    onDelete: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val cleanName = remember(routine.name, routine.prompt) {
        AppStrings.cleanMissionPrompt(routine.name).ifBlank { AppStrings.cleanMissionPrompt(routine.prompt) }
    }
    val cleanPrompt = remember(routine.prompt) { AppStrings.cleanMissionPrompt(routine.prompt) }
    val runInteraction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = cleanName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (cleanPrompt.isNotBlank() && cleanPrompt != cleanName) {
                Text(
                    text = cleanPrompt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = str.deleteDesc,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(48.dp)
                .cockpitPressScale(runInteraction)
                .clickable(
                    interactionSource = runInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onRun
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = str.runRoutineDesc,
                    tint = scheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun LogCanvasRow(
    entry: LogEntry,
    timeText: String,
    onCopy: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current

    val (accent, roleTitle) = when (entry.role) {
        LogEntry.Role.USER -> scheme.primary to str.roleUser
        LogEntry.Role.MODEL -> scheme.secondary to str.roleModel
        LogEntry.Role.TOOL -> semantic.success to str.roleTool
        LogEntry.Role.ERROR -> scheme.error to str.roleAlert
        LogEntry.Role.SYSTEM -> scheme.onSurfaceVariant to str.roleSystem
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = roleTitle,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = accent
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = scheme.onSurfaceVariant
                )
                if (entry.detail.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "· ${entry.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = onCopy, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = str.copyDesc,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Text(
            text = entry.text,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurface,
            modifier = Modifier.padding(end = 10.dp)
        )
    }
}

@Composable
private fun FlightDeckEmptyState(
    title: String,
    subtitle: String
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(36.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
