package com.skypilot.agent.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.automation.Automation
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.AutomationStrings
import com.skypilot.agent.i18n.DeckCopy
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.LogEntry
import com.skypilot.agent.live.MissionOutcome
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.SavedRoutine
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.record.Films
import com.skypilot.agent.ui.components.DeckButton
import com.skypilot.agent.ui.components.DeckPageHeader
import com.skypilot.agent.ui.components.OutcomeMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private fun MissionRecord.outcome(): String = outcomeKey.ifBlank { AppStrings.outcomeKeyFor(outcomeLabel, success) }

/** The sentence under a mission: what it achieved, or in plain words why not. */
private fun MissionRecord.resultLine(copy: DeckCopy): String {
    val said = result.trim()
    return when (outcome()) {
        MissionOutcome.DONE -> said
        MissionOutcome.STOPPED -> copy.youStopped(steps.size)
        MissionOutcome.UNSURE -> if (said.isEmpty()) copy.notConfirmed else "${copy.notConfirmed}: $said"
        else -> if (said.isEmpty()) copy.notFinished else "${copy.notFinished}: $said"
    }
}

/** Everything SkyPilot did and will do: scheduled tasks first, then missions by day with their real outcome. */
@Composable
fun ActivityScreen(uiState: SessionUiState, actions: SkyPilotActions, onFeedback: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val copy = remember(str.langCode) { DeckCopy.forCode(str.langCode) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    val open = uiState.missions.firstOrNull { it.id == openId }

    BackHandler(enabled = open != null || showLog) {
        openId = null
        showLog = false
    }

    Box(Modifier.fillMaxSize().background(scheme.background).imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().statusBarsPadding()) {
            when {
                open != null -> MissionPage(open, copy, actions, onFeedback) { openId = null }
                showLog -> LogPage(uiState.logs, copy, onFeedback) { showLog = false }
                else -> ActivityList(uiState, copy, actions, onFeedback, onOpen = { openId = it }, onOpenLog = { showLog = true })
            }
        }
    }
}

@Composable
private fun ActivityList(
    uiState: SessionUiState,
    copy: DeckCopy,
    actions: SkyPilotActions,
    onFeedback: (String) -> Unit,
    onOpen: (String) -> Unit,
    onOpenLog: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val auto = remember(str.langCode) { AutomationStrings.forCode(str.langCode) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    val q = query.trim().lowercase(Locale.getDefault())
    val missions = remember(uiState.missions, q) {
        if (q.isEmpty()) uiState.missions
        else uiState.missions.filter { (it.prompt + " " + it.result).lowercase(Locale.getDefault()).contains(q) }
    }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val days = remember(missions, today) {
        missions.groupBy {
            when (Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate()) {
                today -> 0
                today.minusDays(1) -> 1
                else -> 2
            }
        }.toSortedMap()
    }
    val time = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val dayTime = remember { SimpleDateFormat("dd/MM HH:mm", Locale.US) }

    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(copy.navActivity, style = MaterialTheme.typography.displaySmall, color = scheme.onBackground, modifier = Modifier.weight(1f).semantics { heading() })
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = copy.more, tint = scheme.onBackground)
            }
            DropdownMenu(menu, { menu = false }, containerColor = semantic.surface1) {
                DropdownMenuItem(text = { Text(copy.technicalLog) }, onClick = { menu = false; onOpenLog() })
                DropdownMenuItem(
                    text = { Text(fd.clearMissions, color = if (uiState.missions.isEmpty()) scheme.onSurfaceVariant else scheme.error) },
                    enabled = uiState.missions.isNotEmpty(),
                    onClick = { menu = false; confirmClear = true }
                )
            }
        }
    }

    if (uiState.missions.isEmpty() && uiState.automations.isEmpty() && uiState.routines.isEmpty()) {
        EmptyActivity(copy)
    } else {
        LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
            if (uiState.missions.size > 8) item(key = "search") { SearchField(query, str.searchMissionsHint, str.clearLogsDesc) { query = it } }
            if (q.isEmpty() && uiState.automations.isNotEmpty()) {
                item(key = "h_auto") { DayHeader(copy.comingUp) }
                items(uiState.automations, key = { it.id }) { a ->
                    ScheduledRow(a, auto.describe(a.trigger), str.deleteDesc,
                        onEnabled = { actions.onSetAutomationEnabled(a.id, it) },
                        onDelete = { actions.onDeleteAutomation(a.id); onFeedback(auto.deleted) })
                    HorizontalDivider(color = semantic.hairline)
                }
            }
            if (q.isEmpty() && uiState.routines.isNotEmpty()) {
                item(key = "h_saved") { DayHeader(copy.saved) }
                items(uiState.routines, key = { it.id }) { r ->
                    SavedRow(r, str.runRoutineDesc, str.deleteDesc,
                        onRun = { actions.onRunRoutine(r) },
                        onDelete = { actions.onDeleteRoutine(r.id); onFeedback(str.routineDeletedMsg) })
                    HorizontalDivider(color = semantic.hairline)
                }
            }
            days.forEach { (day, list) ->
                item(key = "h_$day") { DayHeader(listOf(copy.today, copy.yesterday, copy.earlier)[day]) }
                items(list, key = { it.id }) { m ->
                    val at = (if (day == 2) dayTime else time).format(Date(m.startedAtMs))
                    MissionRow(m, m.resultLine(copy), at) { onOpen(m.id) }
                    HorizontalDivider(color = semantic.hairline)
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = semantic.surface1,
            title = { Text(fd.clearMissions) },
            text = { Text(str.clearMissionsConfirm) },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; actions.onClearAllMissions(); onFeedback(str.missionsClearedMsg) }) {
                    Text(fd.clearMissions, color = scheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(str.confirmCancelBtn) } }
        )
    }
}

@Composable
private fun DayHeader(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() }
    )
}

@Composable
private fun MissionRow(mission: MissionRecord, line: String, at: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 14.dp)) {
        OutcomeMark(mission.outcome())
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(AppStrings.cleanMissionPrompt(mission.prompt), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = scheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (line.isNotBlank()) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(at, style = MaterialTheme.typography.bodySmall.tabular(), color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun ScheduledRow(automation: Automation, schedule: String, deleteDescription: String, onEnabled: (Boolean) -> Unit, onDelete: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(automation.prompt, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = scheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(schedule, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.DeleteOutline, deleteDescription, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Switch(automation.enabled, onEnabled, Modifier.semantics { contentDescription = automation.prompt })
    }
}

@Composable
private fun SavedRow(routine: SavedRoutine, runDescription: String, deleteDescription: String, onRun: () -> Unit, onDelete: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val name = AppStrings.cleanMissionPrompt(routine.name).ifBlank { AppStrings.cleanMissionPrompt(routine.prompt) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = scheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.DeleteOutline, deleteDescription, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Box(Modifier.size(44.dp).clip(CircleShape).background(semantic.go).clickable(role = Role.Button, onClickLabel = runDescription, onClick = onRun), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, runDescription, tint = semantic.onGo)
        }
    }
}

@Composable
private fun SearchField(query: String, hint: String, clearDescription: String, onChange: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp).clip(CircleShape).background(LocalCockpitColors.current.surface1).padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(query, onChange, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.onSurface), modifier = Modifier.fillMaxWidth())
        }
        if (query.isNotEmpty()) IconButton(onClick = { onChange("") }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, clearDescription, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
private fun EmptyActivity(copy: DeckCopy) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Pointer(PointerMood.RESTING, 150.dp, line = if (scheme.primary == LocalCockpitColors.current.go) Color.Transparent else scheme.onBackground)
        Spacer(Modifier.height(20.dp))
        Text(copy.emptyActivity, style = MaterialTheme.typography.titleLarge, color = scheme.onBackground, textAlign = TextAlign.Center)
        Text(copy.emptyActivitySub, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).widthIn(max = 300.dp))
    }
}

/** One mission as a receipt: the result first, then the proof (screen and steps), then what to do next. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MissionPage(mission: MissionRecord, copy: DeckCopy, actions: SkyPilotActions, onFeedback: (String) -> Unit, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current
    val prompt = remember(mission.id) { AppStrings.cleanMissionPrompt(mission.prompt) }
    var picking by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    DeckPageHeader("", copy.back, onBack) {
        IconButton(onClick = { actions.onExportMission(mission) }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Share, str.exportMissionDesc, tint = scheme.onBackground, modifier = Modifier.size(21.dp)) }
        IconButton(onClick = { actions.onDeleteMission(mission.id); onBack() }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.DeleteOutline, str.deleteMissionDesc, tint = scheme.onBackground, modifier = Modifier.size(22.dp)) }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            OutcomeMark(mission.outcome(), Modifier.padding(top = 4.dp, bottom = 14.dp))
            Text(mission.resultLine(copy).ifBlank { prompt }, style = MaterialTheme.typography.headlineMedium, color = scheme.onBackground, modifier = Modifier.semantics { heading() })
            Text(prompt, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            val film = remember(mission.id) { mission.filmId.ifBlank { null }?.let { Films.of(context, it) } }
            if (film != null) FilmPlayer(film, mission.filmAtMs, copy.shareFilm) { actions.onShareFilm(mission.filmId) }
            val lastShot = if (film != null) null else remember(mission.id) { mission.steps.lastOrNull { it.thumbnailId.isNotBlank() }?.thumbnailId }
            if (lastShot != null) {
                val shot by produceState<Bitmap?>(null, lastShot) { value = withContext(Dispatchers.IO) { actions.onLoadThumbnail(lastShot) } }
                shot?.let {
                    Image(it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.padding(top = 20.dp).heightIn(max = 340.dp).clip(RoundedCornerShape(18.dp)))
                }
            }
            Spacer(Modifier.height(16.dp))
            mission.steps.forEach { step ->
                Row(Modifier.fillMaxWidth().heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(if (step.verified) scheme.onBackground else semantic.surface3), contentAlignment = Alignment.Center) {
                        if (step.verified) Icon(Icons.Rounded.Check, null, tint = if (scheme.background == scheme.onBackground) scheme.primary else scheme.background, modifier = Modifier.size(15.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(AppStrings.localizedStepLabel(step, str.langCode).trimEnd('.', '…'), style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = { actions.onSaveMissionAsRoutine(mission, onFeedback) }, modifier = Modifier.padding(vertical = 8.dp)) {
                Text(str.saveRoutineBtn, color = scheme.onBackground)
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DeckButton(copy.doDaily, { picking = true }, semantic.surface2, scheme.onSurface, Modifier.weight(1f))
            DeckButton(copy.doAgain, { onBack(); actions.onSendText(prompt) }, scheme.primary, scheme.onPrimary, Modifier.weight(1f))
        }
    }

    if (picking) {
        val state = rememberTimePickerState(initialHour = 8, initialMinute = 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false },
            containerColor = semantic.surface1,
            title = { Text(copy.doDaily) },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    actions.onScheduleDaily(prompt, state.hour, state.minute) { onFeedback(it) }
                }) { Text(copy.doDaily) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(str.confirmCancelBtn) } }
        )
    }
}

/** Dark in both themes: films begin with a page in the app's light green. */
private val FILM_BUTTON = Color(0xE614181A)

/** The film of the mission: a touch on it plays or pauses, the line below moves through it. */
@Composable
private fun FilmPlayer(film: java.io.File, startAtMs: Int, shareLabel: String, onShare: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var player by remember(film) { mutableStateOf<android.widget.VideoView?>(null) }
    var playing by remember(film) { mutableStateOf(false) }
    var at by remember(film) { mutableStateOf(0f) }
    var length by remember(film) { mutableStateOf(1f) }
    LaunchedEffect(player) {
        while (true) {
            player?.let { v ->
                playing = v.isPlaying
                if (v.duration > 0) { length = v.duration.toFloat(); at = v.currentPosition.toFloat().coerceIn(0f, length) }
            }
            kotlinx.coroutines.delay(200)
        }
    }
    // The system's own controls lay over the buttons at the bottom of this page.
    Slider(
        value = at, valueRange = 0f..length, onValueChange = { at = it; player?.seekTo(it.toInt()) },
        colors = SliderDefaults.colors(thumbColor = scheme.primary, activeTrackColor = scheme.primary),
        modifier = Modifier.padding(top = 12.dp).fillMaxWidth()
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().height(520.dp).clip(RoundedCornerShape(18.dp))) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    // Otherwise the first touch only moves the focus here and plays nothing.
                    isFocusable = false
                    isFocusableInTouchMode = false
                    setVideoPath(film.path)
                    setOnPreparedListener { seekTo(startAtMs.coerceAtLeast(1)) } // the moment this task began
                    setOnClickListener { if (isPlaying) pause() else start() }
                    player = this
                }
            },
            onRelease = { player = null; it.stopPlayback() },
            modifier = Modifier.fillMaxSize()
        )
        if (!playing) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(76.dp).clip(CircleShape).background(FILM_BUTTON).clickable { player?.start() }) {
                Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(44.dp))
            }
        }
    }
    TextButton(onClick = onShare) { Text(shareLabel, color = scheme.onBackground) }
}

@Composable
private fun LogPage(logs: List<LogEntry>, copy: DeckCopy, onFeedback: (String) -> Unit, onBack: () -> Unit) {
    val str = LocalStrings.current
    val clipboard = LocalClipboardManager.current
    val time = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    DeckPageHeader(copy.technicalLog, copy.back, onBack) {
        IconButton(onClick = { AgentStateStore.clearLogs(); onFeedback(str.logsCleared) }, enabled = logs.isNotEmpty(), modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.DeleteOutline, str.clearLogsDesc, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp), modifier = Modifier.fillMaxSize()) {
        items(logs.asReversed(), key = { it.id }) { entry ->
            LogCanvasRow(entry, time.format(Date(entry.timestampMs))) {
                clipboard.setText(AnnotatedString(entry.text))
                onFeedback(str.copiedMsg)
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
