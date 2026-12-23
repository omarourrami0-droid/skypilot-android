package com.skypilot.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.DeveloperCopy
import com.skypilot.agent.mcp.ComputerAccessService
import com.skypilot.agent.mcp.McpServer
import com.skypilot.agent.skills.Skill
import com.skypilot.agent.skills.SkillStore
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.SettingsSection
import com.skypilot.agent.ui.components.ToggleRow
import java.io.IOException

/** Skills with a switch each. Touching a name opens its whole text, because an added skill has to be read before it is used. */
@Composable
fun SkillsPage(prefs: SecurePrefs, dev: DeveloperCopy, onFeedback: (String) -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val store = remember { SkillStore(context.applicationContext, prefs) }
    var entries by remember { mutableStateOf(store.all()) }
    var opened by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = ByteArray(Skill.MAX_TEXT * 4)
                var size = 0
                while (size < bytes.size) size += input.read(bytes, size, bytes.size - size).takeIf { it > 0 } ?: break
                String(bytes, 0, size)
            }.orEmpty()
        } catch (_: IOException) {
            ""
        }
        val added = store.add(text)
        if (added == null) onFeedback(dev.badSkill) else opened = added.name
        entries = store.all()
    }
    Text(dev.skillsInfo, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
    SettingsSection(title = null) {
        entries.forEachIndexed { i, entry ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { opened = if (opened == entry.skill.name) "" else entry.skill.name }.padding(vertical = 12.dp)) {
                    Text(entry.skill.name, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                    Text(entry.skill.description, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
                Switch(checked = entry.enabled, onCheckedChange = { store.setEnabled(entry, it); entries = store.all() })
            }
            if (opened == entry.skill.name) {
                Text(entry.skill.text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
                if (!entry.builtIn) TextButton(onClick = { store.delete(entry.skill.name); entries = store.all() }, modifier = Modifier.padding(start = 8.dp)) { Text(dev.delete, color = scheme.error) }
            }
            if (i < entries.lastIndex) GroupedDivider()
        }
    }
    TextButton(onClick = { pick.launch(arrayOf("text/*", "application/octet-stream")) }) { Text(dev.addSkill, color = scheme.onBackground) }
}

/** The switch for other AI programs, and the two commands that connect them. */
@Composable
fun ComputerPage(prefs: SecurePrefs, dev: DeveloperCopy, onFeedback: (String) -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val on by ComputerAccessService.isRunning.collectAsState()
    var token by remember { mutableStateOf(ComputerAccessService.token(prefs)) }
    SettingsSection(title = null) {
        ToggleRow(dev.computerToggle.first, dev.computerToggle.second, on, onCheckedChange = {
            if (it) ComputerAccessService.start(context) else ComputerAccessService.stop(context)
        })
    }
    if (on) {
        Command(dev.step1, "adb forward tcp:${McpServer.PORT} tcp:${McpServer.PORT}", dev, onFeedback)
        Command(dev.step2, "claude mcp add --transport http phone http://127.0.0.1:${McpServer.PORT}/mcp --header \"Authorization: Bearer $token\"", dev, onFeedback)
        TextButton(onClick = {
            token = ComputerAccessService.token(prefs, renew = true)
            ComputerAccessService.stop(context) // a running server still accepts the old one
        }) { Text(dev.renew, color = scheme.onBackground) }
    }
    Text(dev.limits, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun Command(title: String, command: String, dev: DeveloperCopy, onFeedback: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = scheme.onBackground, modifier = Modifier.padding(horizontal = 16.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(scheme.surfaceContainerLow).padding(16.dp)) {
            Text(command, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr), color = scheme.onSurface)
            TextButton(onClick = { clipboard.setText(AnnotatedString(command)); onFeedback(dev.copied) }, modifier = Modifier.align(Alignment.End)) { Text(dev.copy, color = scheme.onSurface) }
        }
    }
}
