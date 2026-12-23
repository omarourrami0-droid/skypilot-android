package com.skypilot.agent.skills

import android.content.Context
import com.skypilot.agent.config.SecurePrefs
import java.io.File

/** Skills that come with the app and those the user has added. New ones stay off until the user has switched them on. */
class SkillStore(private val context: Context, private val prefs: SecurePrefs) {
    data class Entry(val skill: Skill, val builtIn: Boolean, val enabled: Boolean)

    private val dir get() = File(context.filesDir, "skills")

    fun all(): List<Entry> {
        val changed = prefs.changedSkills
        val own = dir.listFiles { f -> f.extension == "md" }.orEmpty().mapNotNull { Skill.parse(it.readText()) }
        val shipped = context.assets.list("skills").orEmpty().filter { it.endsWith(".md") }
            .mapNotNull { name -> Skill.parse(context.assets.open("skills/$name").bufferedReader().use { it.readText() }) }
            .filter { s -> own.none { it.name == s.name } }
        return (shipped.map { Entry(it, true, it.name !in changed) } + own.map { Entry(it, false, it.name in changed) }).sortedBy { it.skill.name }
    }

    fun enabled(): List<Skill> = all().filter { it.enabled }.map { it.skill }

    fun setEnabled(entry: Entry, on: Boolean) {
        val differs = on != entry.builtIn
        prefs.changedSkills = if (differs) prefs.changedSkills + entry.skill.name else prefs.changedSkills - entry.skill.name
    }

    /** Returns the added skill, switched off, or null when the text is not a skill. */
    fun add(source: String): Skill? {
        val skill = Skill.parse(source) ?: return null
        prefs.changedSkills = prefs.changedSkills - skill.name
        dir.mkdirs()
        File(dir, "${skill.name}.md").writeText(source)
        return skill
    }

    fun delete(name: String) {
        File(dir, "$name.md").delete()
        prefs.changedSkills = prefs.changedSkills - name
    }
}
