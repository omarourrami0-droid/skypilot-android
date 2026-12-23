package com.skypilot.agent.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.MissionStepSummary
import com.skypilot.agent.live.SavedRoutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Encrypted Local Black-Box Mission Store & Semantic Routine Engine:
 * - Persists Mission Cards + step thumbnails encrypted with Android Keystore AES-256-GCM
 * - Auto-prunes black-box entries & thumbnails older than 7 days
 * - Saves reusable semantic Routines ("احفظها روتيناً") anchored to resource IDs/labels rather than brittle coordinates
 */
class MissionHistoryStore(
    private val context: Context,
    private val prefs: SecurePrefs
) {
    private val lock = Any()
    private val thumbnailCache = LruCache<String, Bitmap>(24)

    private val thumbDir: File by lazy {
        File(context.filesDir, "blackbox_thumbs").apply { mkdirs() }
    }

    fun pruneExpired() = synchronized(lock) {
        val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
        try {
            thumbDir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) {
                    thumbnailCache.remove(f.nameWithoutExtension)
                    f.delete()
                }
            }
        } catch (_: Throwable) {}

        val kept = loadMissionsLocked().filter { it.startedAtMs >= cutoff }
        saveMissionsLocked(kept)
    }

    fun saveEncryptedThumbnail(jpegBytes: ByteArray): String = synchronized(lock) {
        val id = "th_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        return@synchronized try {
            val enc = prefs.encryptBytes(jpegBytes)
            File(thumbDir, "$id.enc").writeBytes(enc)
            id
        } catch (_: Throwable) {
            ""
        }
    }

    fun loadThumbnailBitmap(thumbnailId: String): Bitmap? {
        if (thumbnailId.isBlank()) return null
        synchronized(lock) {
            thumbnailCache.get(thumbnailId)?.takeIf { !it.isRecycled }?.let { return it }
            val file = File(thumbDir, "$thumbnailId.enc")
            if (!file.exists()) return null
            return try {
                val plain = prefs.decryptBytes(file.readBytes()) ?: return null
                val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size)
                if (bmp != null) {
                    thumbnailCache.put(thumbnailId, bmp)
                }
                bmp
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun recordMission(mission: MissionRecord): List<MissionRecord> = synchronized(lock) {
        val current = loadMissionsLocked().filterNot { it.id == mission.id }.toMutableList()
        current.add(0, mission)
        val trimmed = current.take(MAX_MISSIONS)
        saveMissionsLocked(trimmed)
        trimmed
    }

    fun deleteMission(missionId: String): List<MissionRecord> = synchronized(lock) {
        val existing = loadMissionsLocked()
        existing.firstOrNull { it.id == missionId }?.steps?.forEach { step ->
            if (step.thumbnailId.isNotBlank()) {
                thumbnailCache.remove(step.thumbnailId)
                try {
                    File(thumbDir, "${step.thumbnailId}.enc").delete()
                } catch (_: Throwable) {}
            }
        }
        val remaining = existing.filterNot { it.id == missionId }
        saveMissionsLocked(remaining)
        remaining
    }

    fun loadMissions(): List<MissionRecord> = synchronized(lock) {
        loadMissionsLocked()
    }

    private fun loadMissionsLocked(): List<MissionRecord> {
        val raw = prefs.loadEncryptedBlob(SecurePrefs.BLOB_MISSIONS) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<MissionRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    MissionRecord(
                        id = o.optString("id"),
                        startedAtMs = o.optLong("ts"),
                        prompt = o.optString("prompt"),
                        outcomeLabel = o.optString("outcome"),
                        success = o.optBoolean("ok", true),
                        steps = parseSteps(o.optJSONArray("steps")),
                        // Absent on pre-Flight-Deck records; display code derives it from the label.
                        outcomeKey = o.optString("outcomeKey"),
                        result = o.optString("result"),
                        filmId = o.optString("film"),
                        filmAtMs = o.optInt("filmAt")
                    )
                )
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun saveMissionsLocked(missions: List<MissionRecord>) {
        val arr = JSONArray()
        missions.forEach { m ->
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("ts", m.startedAtMs)
                    .put("prompt", m.prompt)
                    .put("outcome", m.outcomeLabel)
                    .put("outcomeKey", m.outcomeKey)
                    .put("result", m.result)
                    .put("film", m.filmId)
                    .put("filmAt", m.filmAtMs)
                    .put("ok", m.success)
                    .put("steps", serializeSteps(m.steps))
            )
        }
        prefs.saveEncryptedBlob(SecurePrefs.BLOB_MISSIONS, arr.toString())
    }

    fun clearAllMissions() = synchronized(lock) {
        prefs.saveEncryptedBlob(SecurePrefs.BLOB_MISSIONS, "")
        thumbnailCache.evictAll()
        try { thumbDir.listFiles()?.forEach { it.delete() } } catch (_: Throwable) {}
    }

    fun formatMissionExportText(mission: MissionRecord, langCode: String): String {
        val eff = AppStrings.resolveEffectiveCode(langCode)
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(mission.startedAtMs))
        val prompt = AppStrings.cleanMissionPrompt(mission.prompt)
        val outcome = AppStrings.localizedOutcome(mission, eff)
        return buildString {
            when (eff) {
                "ar" -> {
                    appendLine("SkyPilot — تقرير المهمة")
                    appendLine("التاريخ: $dateStr")
                    appendLine("الأمر: $prompt")
                    appendLine("النتيجة: $outcome (${if (mission.success) "ناجحة" else "متوقفة"})")
                    if (mission.steps.isNotEmpty()) {
                        appendLine("الخطوات (${mission.steps.size}):")
                        mission.steps.forEachIndexed { idx, s ->
                            val mark = if (s.verified) "✓" else "•"
                            appendLine("${idx + 1}. [$mark] ${AppStrings.localizedStepLabel(s, eff)}")
                        }
                    }
                }
                "fr" -> {
                    appendLine("SkyPilot — Rapport de mission")
                    appendLine("Date : $dateStr")
                    appendLine("Commande : $prompt")
                    appendLine("Résultat : $outcome (${if (mission.success) "Réussie" else "Interrompue"})")
                    if (mission.steps.isNotEmpty()) {
                        appendLine("Étapes (${mission.steps.size}) :")
                        mission.steps.forEachIndexed { idx, s ->
                            val mark = if (s.verified) "✓" else "•"
                            appendLine("${idx + 1}. [$mark] ${AppStrings.localizedStepLabel(s, eff)}")
                        }
                    }
                }
                else -> {
                    appendLine("SkyPilot — Mission Report")
                    appendLine("Date: $dateStr")
                    appendLine("Prompt: $prompt")
                    appendLine("Outcome: $outcome (${if (mission.success) "Success" else "Stopped"})")
                    if (mission.steps.isNotEmpty()) {
                        appendLine("Steps (${mission.steps.size}):")
                        mission.steps.forEachIndexed { idx, s ->
                            val mark = if (s.verified) "✓" else "•"
                            appendLine("${idx + 1}. [$mark] ${AppStrings.localizedStepLabel(s, eff)}")
                        }
                    }
                }
            }
        }.trim()
    }

    // ---- Semantic Routines ("احفظها روتيناً") ----

    fun loadRoutines(): List<SavedRoutine> = synchronized(lock) {
        loadRoutinesLocked()
    }

    private fun loadRoutinesLocked(): List<SavedRoutine> {
        val raw = prefs.loadEncryptedBlob(SecurePrefs.BLOB_ROUTINES) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<SavedRoutine>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    SavedRoutine(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        prompt = o.optString("prompt"),
                        createdAtMs = o.optLong("created"),
                        steps = parseSteps(o.optJSONArray("steps"))
                    )
                )
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveRoutineFromMission(mission: MissionRecord, customName: String = ""): List<SavedRoutine> = synchronized(lock) {
        // Legacy missions may carry the model-only routine hint inside the prompt; never copy it into a routine.
        val cleanPrompt = AppStrings.cleanMissionPrompt(mission.prompt)
        val name = customName.ifBlank { cleanPrompt.take(36) }.ifBlank { "Saved Routine" }
        val routine = SavedRoutine(
            id = "rt_${UUID.randomUUID().toString().take(8)}",
            name = name,
            prompt = cleanPrompt,
            steps = mission.steps,
            createdAtMs = System.currentTimeMillis()
        )
        val list = loadRoutinesLocked().toMutableList()
        list.add(0, routine)
        val trimmed = list.take(25)
        persistRoutinesLocked(trimmed)
        trimmed
    }

    fun deleteRoutine(id: String): List<SavedRoutine> = synchronized(lock) {
        val list = loadRoutinesLocked().filterNot { it.id == id }
        persistRoutinesLocked(list)
        list
    }

    private fun persistRoutinesLocked(routines: List<SavedRoutine>) {
        val arr = JSONArray()
        routines.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("prompt", r.prompt)
                    .put("created", r.createdAtMs)
                    .put("steps", serializeSteps(r.steps))
            )
        }
        prefs.saveEncryptedBlob(SecurePrefs.BLOB_ROUTINES, arr.toString())
    }

    private fun serializeSteps(steps: List<MissionStepSummary>): JSONArray {
        val arr = JSONArray()
        steps.take(20).forEach { s ->
            arr.put(
                JSONObject()
                    .put("tool", s.toolName)
                    .put("label", s.arabicLabel)
                    .put("res", s.targetResId)
                    .put("tLabel", s.targetLabel)
                    .put("args", s.argsJson)
                    .put("v", s.verified)
                    .put("th", s.thumbnailId)
            )
        }
        return arr
    }

    private fun parseSteps(arr: JSONArray?): List<MissionStepSummary> {
        if (arr == null) return emptyList()
        val list = ArrayList<MissionStepSummary>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                MissionStepSummary(
                    toolName = o.optString("tool"),
                    arabicLabel = o.optString("label"),
                    targetResId = o.optString("res"),
                    targetLabel = o.optString("tLabel"),
                    argsJson = o.optString("args"),
                    verified = o.optBoolean("v", true),
                    thumbnailId = o.optString("th")
                )
            )
        }
        return list
    }

    companion object {
        private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
        private const val MAX_MISSIONS = 30
    }
}
