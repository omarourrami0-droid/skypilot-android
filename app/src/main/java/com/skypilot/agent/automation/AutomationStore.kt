package com.skypilot.agent.automation

import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.live.AgentStateStore
import org.json.JSONArray

/** Keystore-encrypted list of automations. All writers go through one lock because the UI, tools and receivers share it. */
class AutomationStore(private val prefs: SecurePrefs) {

    fun load(): List<Automation> = synchronized(LOCK) { read() }

    /** Adds or replaces by id. Returns false when the list is full. */
    fun save(automation: Automation): Boolean = synchronized(LOCK) {
        val others = read().filterNot { it.id == automation.id }
        if (others.size >= Automation.MAX_AUTOMATIONS) return false
        write(listOf(automation) + others)
        true
    }

    fun update(id: String, transform: (Automation) -> Automation) = synchronized(LOCK) {
        write(read().map { if (it.id == id) transform(it) else it })
    }

    /** Returns false when no automation has this id. */
    fun delete(id: String): Boolean = synchronized(LOCK) {
        val current = read()
        val remaining = current.filterNot { it.id == id }
        if (remaining.size == current.size) return false
        write(remaining)
        true
    }

    private fun read(): List<Automation> {
        val raw = prefs.loadEncryptedBlob(SecurePrefs.BLOB_AUTOMATIONS)
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(Automation::fromJson) }
        } catch (_: org.json.JSONException) {
            emptyList()
        }
    }

    private fun write(list: List<Automation>) {
        prefs.saveEncryptedBlob(SecurePrefs.BLOB_AUTOMATIONS, JSONArray(list.map { it.toJson() }).toString())
        AgentStateStore.update { it.copy(automations = list) }
    }

    private companion object {
        val LOCK = Any()
    }
}
