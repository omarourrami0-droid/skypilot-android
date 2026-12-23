package com.skypilot.agent.config

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.skypilot.agent.security.SecureHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AiProvider(val id: String, val displayName: String, val supportsRealtimeAudio: Boolean) {
    GEMINI("gemini", "Google Gemini", true),
    OPENAI("openai", "OpenAI", true),
    ANTHROPIC("anthropic", "Anthropic Claude", false),
    OPENROUTER("openrouter", "OpenRouter", false),
    LOCAL_COMPAT("local_compat", "Local / Custom", false);

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GEMINI
    }
}

/** "priority" is OpenAI's Fast mode at twice the normal price; "ultrafast" costs more again. */
data class OpenAiLiveSettings(val backend: String = "gpt-6.2-sol", val tier: String = "priority", val effort: String = "low")

enum class LockType(val id: String) {
    NONE("none"),
    SWIPE("swipe"),
    PIN("pin"),
    PASSWORD("password"),
    PATTERN("pattern");

    companion object {
        fun fromId(id: String?): LockType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PIN
    }
}

enum class LiveModel(
    val id: String,
    val displayName: String,
    val protocol: Protocol,
    val subtitle: String,
    val provider: AiProvider = AiProvider.GEMINI
) {
    GEMINI_LIVE_1(
        id = "gemini-live-1",
        displayName = "Gemini Live 1",
        protocol = Protocol.LIVE_INTERACTIONS,
        subtitle = "الأفضل للعربية والدارجة وتنفيذ الأدوات متعددة الخطوات (مجاني + مدفوع)",
        provider = AiProvider.GEMINI
    ),
    GEMINI_LIVE_DUPLEX_1(
        id = "gemini-live-duplex-1",
        displayName = "Gemini Live Duplex 1",
        protocol = Protocol.LIVE_INTERACTIONS,
        subtitle = "محادثة ورؤية 1 FPS مزدوجة (الأدوات تحتاج تفكيراً خلفياً وقد تتطلب باقة مدفوعة)",
        provider = AiProvider.GEMINI
    ),
    GEMINI_4_LIVE(
        id = "gemini-4-live",
        displayName = "Gemini 4 Live",
        protocol = Protocol.BIDI_GENERATE_CONTENT,
        subtitle = "فيديو استباقي + 70 لغة + استئناف الجلسات الطويلة",
        provider = AiProvider.GEMINI
    ),
    OPENAI_GPT_LIVE_1_2(
        id = "gpt-live-1.2",
        displayName = "GPT Live 1.2",
        protocol = Protocol.OPENAI_LIVE,
        subtitle = "أحدث صوت من OpenAI، ويفكر معه GPT-6.2 Sol وينفّذ (مدفوع)",
        provider = AiProvider.OPENAI
    ),
    OPENAI_GPT_REALTIME(
        id = "gpt-realtime",
        displayName = "OpenAI GPT Realtime",
        protocol = Protocol.OPENAI_REALTIME,
        subtitle = "صوت فوري مزدوج الاتجاه + رؤية الشاشة والأدوات عبر OpenAI Realtime WebSocket",
        provider = AiProvider.OPENAI
    ),
    OPENAI_GPT_REALTIME_MINI(
        id = "gpt-realtime-mini",
        displayName = "OpenAI GPT Realtime Mini",
        protocol = Protocol.OPENAI_REALTIME,
        subtitle = "نسخة أسرع وأوفر من OpenAI Realtime للصوت والتحكم المباشر",
        provider = AiProvider.OPENAI
    ),
    CLAUDE_SONNET(
        id = "claude-sonnet-4-6",
        displayName = "Claude Sonnet 4.6",
        protocol = Protocol.ANTHROPIC_VISION,
        subtitle = "دقة تخطيط ورؤية عالية جداً من Anthropic عبر الصوت المحلي والأدوات",
        provider = AiProvider.ANTHROPIC
    ),
    CLAUDE_HAIKU(
        id = "claude-haiku-4-5",
        displayName = "Claude Haiku 4.5",
        protocol = Protocol.ANTHROPIC_VISION,
        subtitle = "نموذج سريع وخفيف من Anthropic للتحكم البصري اليومي",
        provider = AiProvider.ANTHROPIC
    ),
    OPENROUTER_VISION(
        id = "openrouter-custom",
        displayName = "OpenRouter (Any Vision Model)",
        protocol = Protocol.OPENAI_COMPAT_VISION,
        subtitle = "الوصول لمئات نماذج الرؤية (Claude / GPT / Gemini / Qwen) بمفتاح واحد",
        provider = AiProvider.OPENROUTER
    ),
    LOCAL_COMPAT_VISION(
        id = "local-compat",
        displayName = "Local / Custom (Ollama · vLLM · Groq)",
        protocol = Protocol.OPENAI_COMPAT_VISION,
        subtitle = "خصوصية 100% محلياً عبر Ollama أو vLLM أو أي خادم متوافق مع OpenAI",
        provider = AiProvider.LOCAL_COMPAT
    );

    enum class Protocol {
        LIVE_INTERACTIONS,
        BIDI_GENERATE_CONTENT,
        OPENAI_REALTIME,
        OPENAI_LIVE,
        ANTHROPIC_VISION,
        OPENAI_COMPAT_VISION
    }

    companion object {
        fun fromId(id: String?): LiveModel =
            entries.firstOrNull { it.id == id } ?: GEMINI_LIVE_1
    }
}

enum class ThinkingLevel(val wireValue: String, val label: String) {
    MINIMAL("minimal", "سريع جداً"),
    LOW("low", "منخفض"),
    MEDIUM("medium", "متوازن"),
    HIGH("high", "عميق");

    fun effectiveFor(model: LiveModel): ThinkingLevel =
        if (model == LiveModel.GEMINI_LIVE_DUPLEX_1 && this == MINIMAL) LOW else this

    companion object {
        fun fromWire(value: String?): ThinkingLevel =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: MINIMAL
    }
}

/**
 * Trust Dial levels enforced directly inside SafetyGuard (not merely via prompt instructions).
 * Raising the trust level above INTERACTIVE requires biometric authentication in the UI.
 */
enum class TrustLevel(val level: Int, val id: String, val arabicTitle: String, val subtitle: String) {
    READ_ONLY(
        level = 0,
        id = "read_only",
        arabicTitle = "قراءة فقط",
        subtitle = "يرى الشاشة ويقرأ الإشعارات ويجيبك صوتياً دون لمس أي زر"
    ),
    INTERACTIVE(
        level = 1,
        id = "interactive",
        arabicTitle = "تفاعلي مع تأكيد",
        subtitle = "ينفّذ التنقل العادي، ويطلب تأكيدك قبل الإرسال أو الاتصال أو أوامر النظام"
    ),
    AUTONOMOUS(
        level = 2,
        id = "autonomous",
        arabicTitle = "قيادة ذاتية",
        subtitle = "ينفّذ معظم المهام تلقائياً مع تأكيد الإجراءات الحساسة وحماية التطبيقات المالية"
    ),
    FULL_AUTHORITY(
        level = 3,
        id = "full_authority",
        arabicTitle = "سلطة كاملة",
        subtitle = "صلاحية قصوى شاملة مع إبقاء التأكيد الإلزامي قبل الحذف النهائي والمال وحقن الأوامر"
    );

    companion object {
        fun fromId(id: String?): TrustLevel =
            entries.firstOrNull { it.id == id } ?: INTERACTIVE
    }
}

/**
 * Hardware-backed Android Keystore encrypted preferences:
 * - Uses StrongBox Keymaster when available on device, with transparent TEE fallback.
 * - Isolates general API secrets (`skypilot_secrets_v2`) from lockscreen unlock credentials (`skypilot_unlock_v2`),
 *   while transparently reading legacy v1 blobs so existing installations upgrade without losing keys.
 * - Encrypts ALL provider keys, lock credentials, custom instructions, personal memory notes, and missions.
 */
class SecurePrefs(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val hasStrongBox: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            try {
                appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            } catch (_: Throwable) {
                false
            }
    }

    // ---- Multi-Provider Encrypted API Keys ----

    /** Gemini API key (primary property retained as `apiKey` for backward compatibility). */
    var apiKey: String
        get() = decryptSecret(prefs.getString(KEY_API_KEY, null)).orEmpty()
        set(value) = storeEncrypted(KEY_API_KEY, cleanApiKey(value), KEY_ALIAS_SECRETS_V2)

    var openaiApiKey: String
        get() = decryptSecret(prefs.getString(KEY_OPENAI_API_KEY, null)).orEmpty()
        set(value) = storeEncrypted(KEY_OPENAI_API_KEY, cleanApiKey(value), KEY_ALIAS_SECRETS_V2)

    var anthropicApiKey: String
        get() = decryptSecret(prefs.getString(KEY_ANTHROPIC_API_KEY, null)).orEmpty()
        set(value) = storeEncrypted(KEY_ANTHROPIC_API_KEY, cleanApiKey(value), KEY_ALIAS_SECRETS_V2)

    var openRouterApiKey: String
        get() = decryptSecret(prefs.getString(KEY_OPENROUTER_API_KEY, null)).orEmpty()
        set(value) = storeEncrypted(KEY_OPENROUTER_API_KEY, cleanApiKey(value), KEY_ALIAS_SECRETS_V2)

    var customApiKey: String
        get() = decryptSecret(prefs.getString(KEY_CUSTOM_API_KEY, null)).orEmpty()
        set(value) = storeEncrypted(KEY_CUSTOM_API_KEY, cleanApiKey(value), KEY_ALIAS_SECRETS_V2)

    var openRouterModelId: String
        get() = prefs.getString(KEY_OPENROUTER_MODEL, DEFAULT_OPENROUTER_MODEL)
            ?.ifBlank { DEFAULT_OPENROUTER_MODEL } ?: DEFAULT_OPENROUTER_MODEL
        set(value) = prefs.edit().putString(KEY_OPENROUTER_MODEL, value.trim().ifBlank { DEFAULT_OPENROUTER_MODEL }).apply()

    var customBaseUrl: String
        get() = prefs.getString(KEY_CUSTOM_BASE_URL, DEFAULT_LOCAL_BASE_URL)
            ?.ifBlank { DEFAULT_LOCAL_BASE_URL } ?: DEFAULT_LOCAL_BASE_URL
        set(value) = prefs.edit().putString(KEY_CUSTOM_BASE_URL, value.trim().ifBlank { DEFAULT_LOCAL_BASE_URL }).apply()

    var customModelId: String
        get() = prefs.getString(KEY_CUSTOM_MODEL, DEFAULT_LOCAL_MODEL)
            ?.ifBlank { DEFAULT_LOCAL_MODEL } ?: DEFAULT_LOCAL_MODEL
        set(value) = prefs.edit().putString(KEY_CUSTOM_MODEL, value.trim().ifBlank { DEFAULT_LOCAL_MODEL }).apply()

    fun apiKeyFor(provider: AiProvider): String = when (provider) {
        AiProvider.GEMINI -> apiKey
        AiProvider.OPENAI -> openaiApiKey
        AiProvider.ANTHROPIC -> anthropicApiKey
        AiProvider.OPENROUTER -> openRouterApiKey
        AiProvider.LOCAL_COMPAT -> customApiKey
    }

    fun setApiKeyFor(provider: AiProvider, key: String) {
        when (provider) {
            AiProvider.GEMINI -> apiKey = key
            AiProvider.OPENAI -> openaiApiKey = key
            AiProvider.ANTHROPIC -> anthropicApiKey = key
            AiProvider.OPENROUTER -> openRouterApiKey = key
            AiProvider.LOCAL_COMPAT -> customApiKey = key
        }
    }

    fun activeApiKeyFor(targetModel: LiveModel = model): String = apiKeyFor(targetModel.provider)

    /**
     * Returns true if the selected model has valid credentials — or points to a local/LAN server
     * (e.g. Ollama / LM Studio / vLLM) where an API key is optional.
     */
    fun hasCredentialsFor(targetModel: LiveModel = model): Boolean {
        if (activeApiKeyFor(targetModel).isNotBlank()) return true
        if (targetModel.provider == AiProvider.LOCAL_COMPAT) {
            val (ok, clean) = SecureHttpClient.validateEndpointUrl(customBaseUrl)
            if (ok) {
                val host = try { URI(clean).host } catch (_: Throwable) { null }
                return SecureHttpClient.isLocalOrPrivateHost(host)
            }
        }
        return false
    }

    /** Returns every currently saved API key strictly for in-memory secret scrubbing by SecretRedactor. */
    fun allConfiguredSecrets(): List<String> = listOf(
        apiKey, openaiApiKey, anthropicApiKey, openRouterApiKey, customApiKey
    ).filter { it.length >= 8 }

    // ---- Universal Lock Screen Credential (Hardware Keystore Isolated) ----

    var lockType: LockType
        get() = LockType.fromId(prefs.getString(KEY_LOCK_TYPE, LockType.PIN.id))
        set(value) = prefs.edit().putString(KEY_LOCK_TYPE, value.id).apply()

    /**
     * Stores PIN, Password, or 3x3 Pattern ("1-2-5-8-9") under an isolated Keystore alias.
     * Kept aliased with `unlockPin` for seamless upgrade of existing installations.
     */
    var unlockCredential: String
        get() = decryptUnlock(prefs.getString(KEY_UNLOCK_PIN, null)).orEmpty()
        set(value) {
            storeEncrypted(KEY_UNLOCK_PIN, value, KEY_ALIAS_UNLOCK_V2)
            failedUnlockAttempts = 0
        }

    var unlockPin: String
        get() = unlockCredential
        set(value) {
            unlockCredential = value
        }

    var failedUnlockAttempts: Int
        get() = prefs.getInt(KEY_FAILED_UNLOCK_ATTEMPTS, 0)
        set(value) = prefs.edit().putInt(KEY_FAILED_UNLOCK_ATTEMPTS, value.coerceAtLeast(0)).apply()

    // ---- Model, Voice, Privacy & Controls ----

    var model: LiveModel
        get() = LiveModel.fromId(prefs.getString(KEY_MODEL, LiveModel.GEMINI_LIVE_1.id))
        set(value) = prefs.edit().putString(KEY_MODEL, value.id).apply()

    var thinkingLevel: ThinkingLevel
        get() = ThinkingLevel.fromWire(prefs.getString(KEY_THINKING, ThinkingLevel.MINIMAL.wireValue))
        set(value) = prefs.edit().putString(KEY_THINKING, value.wireValue).apply()

    var trustLevel: TrustLevel
        get() {
            val saved = prefs.getString(KEY_TRUST_LEVEL, null)
            if (saved != null) return TrustLevel.fromId(saved)
            return if (prefs.getBoolean(KEY_FULL_AUTHORITY, false)) TrustLevel.FULL_AUTHORITY else TrustLevel.INTERACTIVE
        }
        set(value) {
            prefs.edit()
                .putString(KEY_TRUST_LEVEL, value.id)
                .putBoolean(KEY_FULL_AUTHORITY, value == TrustLevel.FULL_AUTHORITY)
                .apply()
        }

    var voiceName: String
        get() = prefs.getString(KEY_VOICE, "Kore") ?: "Kore"
        set(value) = prefs.edit().putString(KEY_VOICE, value).apply()

    /** Which model works behind GPT Live, how fast OpenAI serves it, and how long it thinks. */
    var openaiLive: OpenAiLiveSettings
        get() = OpenAiLiveSettings().let { d ->
            OpenAiLiveSettings(prefs.getString("openai_live_backend", null) ?: d.backend, prefs.getString("openai_live_tier", null) ?: d.tier, prefs.getString("openai_live_effort", null) ?: d.effort)
        }
        set(value) = prefs.edit().putString("openai_live_backend", value.backend).putString("openai_live_tier", value.tier).putString("openai_live_effort", value.effort).apply()

    var openaiVoiceName: String
        get() = prefs.getString(KEY_OPENAI_VOICE, "marin") ?: "marin"
        set(value) = prefs.edit().putString(KEY_OPENAI_VOICE, value).apply()

    var languageCode: String
        get() = prefs.getString(KEY_LANGUAGE, "auto") ?: "auto"
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var turnTakingMode: Boolean
        get() = prefs.getBoolean(KEY_TURN_TAKING, true)
        set(value) = prefs.edit().putBoolean(KEY_TURN_TAKING, value).apply()

    var liveScreenStream: Boolean
        get() = prefs.getBoolean(KEY_LIVE_STREAM, true)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_STREAM, value).apply()

    var setOfMarksOverlay: Boolean
        get() = prefs.getBoolean(KEY_SOM_OVERLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_SOM_OVERLAY, value).apply()

    var privacyBlurEnabled: Boolean
        get() = prefs.getBoolean(KEY_PRIVACY_BLUR, true)
        set(value) = prefs.edit().putBoolean(KEY_PRIVACY_BLUR, value).apply()

    var edgeGlowEnabled: Boolean
        get() = prefs.getBoolean(KEY_EDGE_GLOW, true)
        set(value) = prefs.edit().putBoolean(KEY_EDGE_GLOW, value).apply()

    /** Names of skills whose switch differs from its default: built-in ones are on, added ones are off. */
    var changedSkills: Set<String>
        get() = prefs.getStringSet("changed_skills", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("changed_skills", value).apply()

    /** Films every mission into the app's private storage. */
    var filmMissions: Boolean
        get() = prefs.getBoolean("film_missions", true)
        set(value) = prefs.edit().putBoolean("film_missions", value).apply()

    /** The floating bar as a small round button that opens when touched, instead of the full bar. */
    var smallBar: Boolean
        get() = prefs.getBoolean("small_bar", true)
        set(value) = prefs.edit().putBoolean("small_bar", value).apply()

    /** How long the pointer flies to a control before it taps, in milliseconds. */
    var pointerTravelMs: Long
        get() = prefs.getLong("pointer_travel_ms", 110L).coerceIn(80L, 900L)
        set(value) = prefs.edit().putLong("pointer_travel_ms", value).apply()

    /** How late the stopwatch of [app] starts counting, learned from its own display. */
    fun clockLagMs(app: String): Long = prefs.getLong("clock_lag_$app", 0L)

    fun setClockLagMs(app: String, ms: Long) = prefs.edit().putLong("clock_lag_$app", ms).apply()

    var aimReticleEnabled: Boolean
        get() = prefs.getBoolean(KEY_AIM_RETICLE, true)
        set(value) = prefs.edit().putBoolean(KEY_AIM_RETICLE, value).apply()

    var volumeComboTriggerEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOL_COMBO, true)
        set(value) = prefs.edit().putBoolean(KEY_VOL_COMBO, value).apply()

    var proactiveVideo: Boolean
        get() = prefs.getBoolean(KEY_PROACTIVE_VIDEO, false)
        set(value) = prefs.edit().putBoolean(KEY_PROACTIVE_VIDEO, value).apply()

    var googleSearchEnabled: Boolean
        get() = prefs.getBoolean(KEY_GOOGLE_SEARCH, false)
        set(value) = prefs.edit().putBoolean(KEY_GOOGLE_SEARCH, value).apply()

    var fullAuthorityMode: Boolean
        get() = trustLevel == TrustLevel.FULL_AUTHORITY
        set(value) {
            trustLevel = if (value) TrustLevel.FULL_AUTHORITY else TrustLevel.INTERACTIVE
        }

    var preferShizuku: Boolean
        get() = prefs.getBoolean(KEY_PREFER_SHIZUKU, true)
        set(value) = prefs.edit().putBoolean(KEY_PREFER_SHIZUKU, value).apply()

    var floatingHudEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_HUD, true)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_HUD, value).apply()

    var customInstructions: String
        get() {
            val enc = prefs.getString(KEY_CUSTOM_PROMPT_ENC, null)
            if (!enc.isNullOrBlank()) return decryptSecret(enc).orEmpty()
            val legacy = prefs.getString(KEY_CUSTOM_PROMPT, "").orEmpty()
            if (legacy.isNotBlank()) {
                storeEncrypted(KEY_CUSTOM_PROMPT_ENC, legacy, KEY_ALIAS_SECRETS_V2)
                prefs.edit().remove(KEY_CUSTOM_PROMPT).apply()
            }
            return legacy
        }
        set(value) {
            prefs.edit().remove(KEY_CUSTOM_PROMPT).apply()
            storeEncrypted(KEY_CUSTOM_PROMPT_ENC, value, KEY_ALIAS_SECRETS_V2)
        }

    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, "system") ?: "system"
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    /** Interface language: "en" (default), "ar", "fr", or "system". */
    var uiLanguage: String
        get() = prefs.getString(KEY_UI_LANGUAGE, "en") ?: "en"
        set(value) = prefs.edit().putString(KEY_UI_LANGUAGE, value).apply()

    var dynamicColorEnabled: Boolean
        get() = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()

    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(value) = prefs.edit().putBoolean("setup_done", value).apply()

    var privacyConsentVersion: Int
        get() = prefs.getInt(KEY_PRIVACY_CONSENT_VER, 0)
        set(value) = prefs.edit().putInt(KEY_PRIVACY_CONSENT_VER, value).apply()

    var sendMemoryNotesToCloud: Boolean
        get() = prefs.getBoolean(KEY_SEND_NOTES_TO_CLOUD, true)
        set(value) = prefs.edit().putBoolean(KEY_SEND_NOTES_TO_CLOUD, value).apply()

    var spokenStopWordEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPOKEN_STOP, true)
        set(value) = prefs.edit().putBoolean(KEY_SPOKEN_STOP, value).apply()

    var instantCommandsEnabled: Boolean
        get() = prefs.getBoolean(KEY_INSTANT_COMMANDS, true)
        set(value) = prefs.edit().putBoolean(KEY_INSTANT_COMMANDS, value).apply()

    /** User-configured package names that SkyPilot must never capture or control. */
    var customProtectedPackages: Set<String>
        get() {
            val raw = prefs.getString(KEY_CUSTOM_PROTECTED_PKGS, null) ?: return emptySet()
            return try {
                val arr = JSONArray(raw)
                val out = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().lowercase().takeIf { it.isNotEmpty() }?.let { out.add(it) }
                }
                out
            } catch (_: Throwable) {
                emptySet()
            }
        }
        set(value) {
            val arr = JSONArray()
            value.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().forEach { arr.put(it) }
            prefs.edit().putString(KEY_CUSTOM_PROTECTED_PKGS, arr.toString()).apply()
        }

    // ---- Encrypted Persistent Memory (AES-256-GCM inside Android Keystore) ----

    fun saveNote(key: String, value: String) {
        val k = key.trim()
        val v = value.trim()
        if (k.isEmpty() || v.isEmpty()) return
        val notes = getAllNotes().toMutableMap()
        notes[k] = v
        persistEncryptedNotes(notes)
    }

    fun deleteNote(key: String) {
        val notes = getAllNotes().toMutableMap()
        if (notes.remove(key.trim()) != null) {
            persistEncryptedNotes(notes)
        }
    }

    fun getAllNotes(): Map<String, String> {
        val legacy = prefs.getString(KEY_NOTES_LEGACY, null)
        if (!legacy.isNullOrBlank()) {
            val migrated = LinkedHashMap<String, String>()
            legacy.lines().forEach { line ->
                val idx = line.indexOf("::=")
                if (idx > 0) migrated[line.substring(0, idx)] = line.substring(idx + 3)
            }
            if (migrated.isNotEmpty()) {
                persistEncryptedNotes(migrated)
            }
            prefs.edit().remove(KEY_NOTES_LEGACY).apply()
            return migrated
        }

        val enc = prefs.getString(KEY_NOTES_ENC, null) ?: return emptyMap()
        val plain = decryptSecret(enc) ?: return emptyMap()
        return try {
            val obj = JSONObject(plain)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k)
            }
            map
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun persistEncryptedNotes(notes: Map<String, String>) {
        val obj = JSONObject()
        notes.forEach { (k, v) -> obj.put(k, v) }
        storeEncrypted(KEY_NOTES_ENC, obj.toString(), KEY_ALIAS_SECRETS_V2)
    }

    fun saveEncryptedBlob(slotKey: String, jsonText: String) {
        storeEncrypted(slotKey, jsonText, KEY_ALIAS_SECRETS_V2)
    }

    fun loadEncryptedBlob(slotKey: String): String? {
        return decryptSecret(prefs.getString(slotKey, null))
    }

    fun encryptBytes(plain: ByteArray): ByteArray = encryptBytesWithAlias(plain, KEY_ALIAS_SECRETS_V2)

    fun decryptBytes(combined: ByteArray): ByteArray? =
        decryptBytesWithAlias(combined, KEY_ALIAS_SECRETS_V2)
            ?: decryptBytesWithAlias(combined, KEY_ALIAS_LEGACY_V1)

    private fun storeEncrypted(prefKey: String, plain: String, alias: String) {
        val trimmed = plain.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(prefKey).apply()
        } else {
            val encoded = encryptStringWithAlias(trimmed, alias)
            prefs.edit().putString(prefKey, encoded).apply()
        }
    }

    private fun decryptSecret(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return decryptStringWithAlias(encoded, KEY_ALIAS_SECRETS_V2)
            ?: decryptStringWithAlias(encoded, KEY_ALIAS_LEGACY_V1)
    }

    private fun decryptUnlock(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return decryptStringWithAlias(encoded, KEY_ALIAS_UNLOCK_V2)
            ?: decryptStringWithAlias(encoded, KEY_ALIAS_SECRETS_V2)
            ?: decryptStringWithAlias(encoded, KEY_ALIAS_LEGACY_V1)
    }

    private fun encryptBytesWithAlias(plain: ByteArray, alias: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        val combined = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ct, 0, combined, iv.size, ct.size)
        return combined
    }

    private fun decryptBytesWithAlias(combined: ByteArray, alias: String): ByteArray? {
        if (combined.size <= IV_LENGTH) return null
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = ks.getKey(alias, null) as? SecretKey ?: return null
            val iv = combined.copyOfRange(0, IV_LENGTH)
            val ct = combined.copyOfRange(IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } catch (_: Throwable) {
            null
        }
    }

    private fun encryptStringWithAlias(plain: String, alias: String): String {
        val combined = encryptBytesWithAlias(plain.toByteArray(Charsets.UTF_8), alias)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptStringWithAlias(encoded: String, alias: String): String? {
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            val bytes = decryptBytesWithAlias(combined, alias) ?: return null
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        if (hasStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val sbSpec = KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .setIsStrongBoxBacked(true)
                    .build()
                keyGen.init(sbSpec)
                return keyGen.generateKey()
            } catch (_: Throwable) {
                // Fall back cleanly to hardware TEE Keystore if StrongBox rejects key params
            }
        }

        val teeSpec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(teeSpec)
        return keyGen.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "skypilot_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS_LEGACY_V1 = "skypilot_aes_gcm_key_v1"
        private const val KEY_ALIAS_SECRETS_V2 = "skypilot_secrets_v2"
        private const val KEY_ALIAS_UNLOCK_V2 = "skypilot_unlock_v2"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12

        const val CURRENT_PRIVACY_CONSENT_VERSION = 1
        const val DEFAULT_OPENROUTER_MODEL = "anthropic/claude-sonnet-4.6"
        const val DEFAULT_LOCAL_BASE_URL = "http://127.0.0.1:11434/v1"
        const val DEFAULT_LOCAL_MODEL = "qwen2.5vl:7b"

        private const val KEY_API_KEY = "enc_api_key"
        private const val KEY_OPENAI_API_KEY = "enc_openai_api_key"
        private const val KEY_ANTHROPIC_API_KEY = "enc_anthropic_api_key"
        private const val KEY_OPENROUTER_API_KEY = "enc_openrouter_api_key"
        private const val KEY_CUSTOM_API_KEY = "enc_custom_api_key"
        private const val KEY_OPENROUTER_MODEL = "openrouter_model_id"
        private const val KEY_CUSTOM_BASE_URL = "custom_base_url"
        private const val KEY_CUSTOM_MODEL = "custom_model_id"
        private const val KEY_UNLOCK_PIN = "enc_unlock_pin"
        private const val KEY_LOCK_TYPE = "lock_type"
        private const val KEY_FAILED_UNLOCK_ATTEMPTS = "failed_unlock_attempts"
        private const val KEY_MODEL = "live_model"
        private const val KEY_THINKING = "thinking_level"
        private const val KEY_TRUST_LEVEL = "trust_level"
        private const val KEY_VOICE = "voice_name"
        private const val KEY_OPENAI_VOICE = "openai_voice_name"
        private const val KEY_LANGUAGE = "language_code"
        private const val KEY_TURN_TAKING = "turn_taking_mode"
        private const val KEY_LIVE_STREAM = "live_screen_stream"
        private const val KEY_SOM_OVERLAY = "som_overlay"
        private const val KEY_PRIVACY_BLUR = "privacy_blur"
        private const val KEY_EDGE_GLOW = "edge_glow"
        private const val KEY_AIM_RETICLE = "aim_reticle"
        private const val KEY_VOL_COMBO = "vol_combo_trigger"
        private const val KEY_PROACTIVE_VIDEO = "proactive_video"
        private const val KEY_GOOGLE_SEARCH = "google_search"
        private const val KEY_FULL_AUTHORITY = "full_authority_mode"
        private const val KEY_PREFER_SHIZUKU = "prefer_shizuku"
        private const val KEY_FLOATING_HUD = "floating_hud"
        private const val KEY_CUSTOM_PROMPT = "custom_prompt"
        private const val KEY_CUSTOM_PROMPT_ENC = "enc_custom_prompt"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_UI_LANGUAGE = "ui_language"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_PRIVACY_CONSENT_VER = "privacy_consent_ver"
        private const val KEY_SEND_NOTES_TO_CLOUD = "send_notes_to_cloud"
        private const val KEY_SPOKEN_STOP = "spoken_stop_word"
        private const val KEY_INSTANT_COMMANDS = "instant_commands"
        private const val KEY_CUSTOM_PROTECTED_PKGS = "custom_protected_pkgs"
        private const val KEY_NOTES_LEGACY = "agent_notes"
        private const val KEY_NOTES_ENC = "enc_agent_notes"

        /** A pasted key can carry line breaks or invisible direction marks, which are illegal in an HTTP header. */
        fun cleanApiKey(raw: String): String = raw.filter { it in '!'..'~' }

        const val BLOB_ROUTINES = "enc_routines_v1"
        const val BLOB_MISSIONS = "enc_missions_v1"
        const val BLOB_AUTOMATIONS = "enc_automations_v1"
    }
}
