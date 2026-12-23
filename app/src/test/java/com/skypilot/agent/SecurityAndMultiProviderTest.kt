package com.skypilot.agent

import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.compat.DeviceCompatibility
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.DevicePowerUnlockManager
import com.skypilot.agent.control.DocumentAnalyzer
import com.skypilot.agent.control.InstantCommandRouter
import com.skypilot.agent.control.PhoneToolExecutor
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.OpenAIRealtimeClient
import com.skypilot.agent.live.ToolDefinitions
import com.skypilot.agent.notifications.SkyPilotNotificationService
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SecurityAndMultiProviderTest {

    @Before
    fun setUp() {
        SafetyGuard.clearUntrustedTaint()
    }

    @After
    fun tearDown() {
        SafetyGuard.clearUntrustedTaint()
    }

    // ---- 1. SecretRedactor & SecureHttpClient ----

    @Test
    fun secretRedactorScrubsAllProviderKeysHeadersQueriesAndJwts() {
        val fakeGoogleKey = "AIza" + "SyDummyKeyValue1234567890"
        val fakeOpenAiKey = "sk-" + "proj-AbCdEfGhIjKlMnOpQrStUv"
        val fakeAnthropicKey = "sk-" + "ant-api03-XYZ1234567890abc"
        val fakeRouterKey = "sk-" + "or-v1-abcdef1234567890"
        val fakeJwt = "eyJ" + "hbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"

        val raw = "Failed https://api.example.com/v1/stream?key=$fakeGoogleKey " +
            "Authorization: Bearer $fakeOpenAiKey " +
            "x-api-key: $fakeAnthropicKey " +
            "openrouter=$fakeRouterKey " +
            "jwt=$fakeJwt"

        val scrubbed = SecretRedactor.redactErrorMessage(raw, listOf("MY_CUSTOM_SECRET_9999"))
        assertFalse(scrubbed.contains(fakeGoogleKey))
        assertFalse(scrubbed.contains(fakeOpenAiKey))
        assertFalse(scrubbed.contains(fakeAnthropicKey))
        assertFalse(scrubbed.contains(fakeRouterKey))
        assertFalse(scrubbed.contains("eyJhbGci"))
        assertFalse(scrubbed.contains("/v1/stream"))
        assertTrue(scrubbed.contains("https://api.example.com/…"))
        assertTrue(scrubbed.contains("[REDACTED]"))

        val explicit = SecretRedactor.redact("Error using secret MY_CUSTOM_SECRET_9999 in header", listOf("MY_CUSTOM_SECRET_9999"))
        assertFalse(explicit.contains("MY_CUSTOM_SECRET_9999"))
        assertTrue(explicit.contains("[REDACTED]"))
    }

    @Test
    fun secureHttpClientEnforcesHttpsForRemoteAndAllowsLoopbackOrLan() {
        assertTrue(SecureHttpClient.validateEndpointUrl("https://api.openai.com/v1").first)
        assertTrue(SecureHttpClient.validateEndpointUrl("https://openrouter.ai/api/v1").first)
        assertTrue(SecureHttpClient.validateEndpointUrl("http://127.0.0.1:11434/v1").first)
        assertTrue(SecureHttpClient.validateEndpointUrl("http://localhost:1234/v1").first)
        assertTrue(SecureHttpClient.validateEndpointUrl("http://192.168.1.42:11434/v1").first)
        assertTrue(SecureHttpClient.validateEndpointUrl("http://10.0.2.2:11434/v1").first)

        // Must block cleartext remote hosts and embedded credentials
        assertFalse(SecureHttpClient.validateEndpointUrl("http://evil.example.com/v1").first)
        assertFalse(SecureHttpClient.validateEndpointUrl("https://user:pass@api.example.com/v1").first)
        assertFalse(SecureHttpClient.validateEndpointUrl("file:///etc/passwd").first)
        assertFalse(SecureHttpClient.validateEndpointUrl("").first)
    }

    // ---- 2. Hardened SafetyGuard: Homoglyphs, 2FA/Vaults, Split-Screen, open_url Taint ----

    @Test
    fun riskyButtonFloorDefeatsCyrillicHomoglyphsAndZeroWidthSpoofing() {
        // Cyrillic 'Ѕ' (U+0405) + 'е' (U+0435) + zero-width space inside "Send"
        val spoofedSend = "\u0405\u0435\u200Bnd"
        val resSend = SafetyGuard.evaluateTapTarget(
            targetLabel = spoofedSend,
            targetResId = "btn_ok",
            targetPackage = "com.example.chat",
            trustLevel = TrustLevel.AUTONOMOUS,
            langCode = "en"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, resSend.decision)
        assertTrue(resSend.destructive)

        // Cyrillic 'Р' (U+0420) + 'а' (U+0430) in "Pay"
        val spoofedPay = "\u0420\u0430y now"
        val resPay = SafetyGuard.evaluateTapTarget(
            targetLabel = spoofedPay,
            targetResId = "",
            targetPackage = "com.shop.app",
            trustLevel = TrustLevel.INTERACTIVE,
            langCode = "en"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, resPay.decision)

        // Arabic "إرسال" & "دفع"
        val resAr = SafetyGuard.evaluateTapTarget("إرسال", "", "com.whatsapp", TrustLevel.INTERACTIVE, "ar")
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, resAr.decision)

        // Backing out ("Cancel" / "إلغاء") must ALWAYS remain allowed
        val resCancel = SafetyGuard.evaluateTapTarget("Cancel", "", "com.shop.app", TrustLevel.INTERACTIVE, "en")
        assertEquals(SafetyGuard.DecisionType.ALLOW, resCancel.decision)

        // System permission installer dialogs ALWAYS confirm even in FULL_AUTHORITY
        val resPerm = SafetyGuard.evaluateTapTarget(
            targetLabel = "Allow",
            targetResId = "permission_allow_button",
            targetPackage = "com.google.android.permissioncontroller",
            trustLevel = TrustLevel.FULL_AUTHORITY,
            langCode = "en"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, resPerm.decision)
    }

    @Test
    fun privacyShieldBlocksAuthenticatorsVaultsCustomAppsAndSplitScreen() {
        assertTrue(SafetyGuard.isPrivacyShieldedPackage("com.google.android.apps.authenticator2"))
        assertTrue(SafetyGuard.isPrivacyShieldedPackage("com.x8bit.bitwarden"))
        assertTrue(SafetyGuard.isPrivacyShieldedPackage("com.skypilot.agent"))
        assertTrue(SafetyGuard.isPrivacyShieldedPackage("com.custom.secret", setOf("com.custom.secret")))
        assertFalse(SafetyGuard.isPrivacyShieldedPackage("com.whatsapp"))

        // Split-screen test: benign foreground package, but bank app visible in second window!
        val splitDecision = SafetyGuard.evaluateTool(
            toolName = "tap",
            args = JSONObject().put("x", 500).put("y", 500),
            trustLevel = TrustLevel.INTERACTIVE,
            foregroundPackage = "com.android.calculator2",
            visiblePackages = setOf("com.android.calculator2", "com.cih.cihmobile")
        )
        assertEquals(SafetyGuard.DecisionType.BLOCK, splitDecision.decision)
    }

    @Test
    fun openUrlMarksUntrustedTaintImmediately() {
        assertFalse(SafetyGuard.isUntrustedTaintActive())
        SafetyGuard.evaluateTool(
            toolName = "open_url",
            args = JSONObject().put("url", "https://example.com"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.android.launcher3"
        )
        assertTrue(SafetyGuard.isUntrustedTaintActive())
        assertEquals("open_url", SafetyGuard.currentTaintSource())
    }

    @Test
    fun notificationOtpAndClipboardSafety() {
        val redacted = SkyPilotNotificationService.redactOtpCodes("Your login verification code is 482 910. Valid 5m.")
        assertFalse(redacted.contains("482 910"))
        assertTrue(redacted.contains("[OTP_REDACTED]"))

        val clipInteractive = SafetyGuard.evaluateTool(
            toolName = "device_control",
            args = JSONObject().put("action", "get_clipboard"),
            trustLevel = TrustLevel.INTERACTIVE,
            foregroundPackage = "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, clipInteractive.decision)

        // type_text is always length-masked in logs
        val logStr = PhoneToolExecutor.sanitizeArgsForLog(
            "type_text",
            JSONObject().put("text", "MySecretMessage"),
            focusedFieldIsPassword = false
        )
        assertFalse(logStr.contains("MySecretMessage"))
        assertTrue(logStr.contains("[len=15]"))
    }

    @Test
    fun documentAnalyzerAllowlistsSafeMimesOnly() {
        assertTrue(DocumentAnalyzer.isAllowedMimeType("application/pdf"))
        assertTrue(DocumentAnalyzer.isAllowedMimeType("image/jpeg"))
        assertTrue(DocumentAnalyzer.isAllowedMimeType("image/png"))
        assertTrue(DocumentAnalyzer.isAllowedMimeType("image/webp"))
        assertFalse(DocumentAnalyzer.isAllowedMimeType("application/vnd.android.package-archive"))
        assertFalse(DocumentAnalyzer.isAllowedMimeType("text/html"))
    }

    // ---- 3. Universal Lock Screen Pattern Geometry ----

    @Test
    fun patternLockParserAndGridPointsAreExact() {
        assertEquals(listOf(1, 2, 5, 8, 9), DevicePowerUnlockManager.parsePatternDots("1-2-5-8-9"))
        assertEquals(listOf(1, 4, 7, 8, 9), DevicePowerUnlockManager.parsePatternDots("14789"))
        assertTrue(DevicePowerUnlockManager.parsePatternDots("1-2-3").isEmpty()) // < 4 dots invalid
        assertTrue(DevicePowerUnlockManager.parsePatternDots("1-1-2-3").isEmpty()) // duplicate collapsed < 4

        val pts = DevicePowerUnlockManager.computePatternPoints(
            patternSpec = "1-5-9-8",
            left = 100,
            top = 1000,
            right = 700,
            bottom = 1600
        )
        assertEquals(4, pts.size)
        // Dot 1: col=0, row=0 -> x=100 + 600*(1/6)=200, y=1000 + 600*(1/6)=1100
        assertEquals(200f, pts[0].first, 0.5f)
        assertEquals(1100f, pts[0].second, 0.5f)
        // Dot 5: center -> x=400, y=1300
        assertEquals(400f, pts[1].first, 0.5f)
        assertEquals(1300f, pts[1].second, 0.5f)
        // Dot 9: col=2, row=2 -> x=600, y=1500
        assertEquals(600f, pts[2].first, 0.5f)
        assertEquals(1500f, pts[2].second, 0.5f)
        // Dot 8: col=1, row=2 -> x=400, y=1500
        assertEquals(400f, pts[3].first, 0.5f)
        assertEquals(1500f, pts[3].second, 0.5f)
    }

    // ---- 4. Multi-Provider Schemas, Resampler & Dynamic Language System Prompt ----

    @Test
    fun multiProviderToolSchemasAndModelSubtitlesCoverAllProviders() {
        val oaRealtime = ToolDefinitions.toOpenAiRealtimeToolsJson()
        assertEquals(47, oaRealtime.length())
        assertEquals("function", oaRealtime.getJSONObject(0).getString("type"))
        assertEquals("see_screen", oaRealtime.getJSONObject(0).getString("name"))

        val oaChat = ToolDefinitions.toOpenAiChatToolsJson()
        assertEquals(47, oaChat.length())
        assertEquals("see_screen", oaChat.getJSONObject(0).getJSONObject("function").getString("name"))

        val anthropic = ToolDefinitions.toAnthropicToolsJson()
        assertEquals(47, anthropic.length())
        assertEquals("see_screen", anthropic.getJSONObject(0).getString("name"))
        assertEquals("object", anthropic.getJSONObject(0).getJSONObject("input_schema").getString("type"))

        assertEquals(5, AiProvider.entries.size)
        for (lang in listOf("en", "ar", "fr")) {
            for (m in LiveModel.entries) {
                assertTrue("Subtitle blank for ${m.name} ($lang)", AppStrings.modelSubtitle(m, lang).isNotBlank())
            }
        }
    }

    @Test
    fun systemInstructionSyncsWithUiLanguageWhileKeepingDynamicSpokenMatching() {
        val promptAr = ToolDefinitions.buildSystemInstruction(
            customInstructions = "",
            fullAuthority = false,
            uiLanguageCode = "ar",
            spokenLanguageCode = "auto"
        )
        assertTrue(promptAr.contains("أنت SkyPilot"))
        assertTrue(promptAr.contains("Arabic"))
        assertTrue(promptAr.contains("EXACT language/dialect the user speaks"))

        val promptFr = ToolDefinitions.buildSystemInstruction(
            customInstructions = "",
            fullAuthority = false,
            uiLanguageCode = "fr",
            spokenLanguageCode = "auto"
        )
        assertTrue(promptFr.contains("Tu es SkyPilot"))
        assertTrue(promptFr.contains("French"))
        assertTrue(promptFr.contains("EXACT language/dialect the user speaks"))

        val promptEn = ToolDefinitions.buildSystemInstruction(
            customInstructions = "",
            fullAuthority = false,
            uiLanguageCode = "en",
            spokenLanguageCode = "auto"
        )
        assertTrue(promptEn.contains("English"))
        assertTrue(promptEn.contains("EXACT language/dialect the user speaks"))
    }

    @Test
    fun openAiResamplerUpsamples16kTo24kCleanly() {
        // 160 samples (320 bytes @ 16kHz = 10ms) -> 240 samples (480 bytes @ 24kHz = 10ms)
        val input = ByteArray(320)
        for (i in 0 until 160) {
            val sample = (i * 100).coerceIn(-32768, 32767)
            input[i * 2] = (sample and 0xFF).toByte()
            input[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        val out = OpenAIRealtimeClient.resample16kTo24k(input)
        assertEquals(480, out.size)
    }

    // ---- 5. Instant Commands, Spoken Stop-Word & OEM Compatibility ----

    @Test
    fun instantCommandRouterAndSpokenStopWordWorkAcrossEnArDarijaFr() {
        assertTrue(InstantCommandRouter.isSpokenStop("stop"))
        assertTrue(InstantCommandRouter.isSpokenStop("توقف"))
        assertTrue(InstantCommandRouter.isSpokenStop("حبس"))
        assertTrue(InstantCommandRouter.isSpokenStop("arrête"))
        assertTrue(InstantCommandRouter.isSpokenStop("Stop stop stop stop stop stop stop stop stop stop."))
        assertTrue(InstantCommandRouter.isSpokenStop("صافي، stop دابا."))
        assertTrue(InstantCommandRouter.isSpokenStop("وقف وقف وقف وقف."))
        assertTrue(InstantCommandRouter.isSpokenStop("صبر صبر"))
        assertFalse(InstantCommandRouter.isSpokenStop("wait for the page and then open it"))
        assertFalse(InstantCommandRouter.isSpokenStop("stop by the bakery and buy bread"))
        assertFalse(InstantCommandRouter.isSpokenStop("Stop the video."))
        assertFalse(InstantCommandRouter.isSpokenStop("صافي"))

        val back = InstantCommandRouter.match("رجع")
        assertNotNull(back)
        assertEquals("press_key", back?.toolName)
        assertEquals("back", back?.arguments?.optString("key"))

        val wifiOff = InstantCommandRouter.match("turn off wifi")
        assertNotNull(wifiOff)
        assertEquals("toggle_setting", wifiOff?.toolName)
        assertEquals("wifi", wifiOff?.arguments?.optString("setting"))
        assertFalse(wifiOff?.arguments?.optBoolean("enabled") ?: true)

        val torchOn = InstantCommandRouter.match("شعل الفلاش")
        assertNotNull(torchOn)
        assertEquals("device_control", torchOn?.toolName)
        assertEquals("flashlight_on", torchOn?.arguments?.optString("action"))

        // Multi-clause prompts MUST NOT match instant router so the AI planner handles them
        assertNull(InstantCommandRouter.match("turn on wifi and open youtube"))
    }

    @Test
    fun deviceCompatibilityDetectsAllMajorOemsAndRestrictedSettings() {
        assertEquals(DeviceCompatibility.OemFamily.SAMSUNG, DeviceCompatibility.detectOem("samsung", "samsung"))
        assertEquals(DeviceCompatibility.OemFamily.XIAOMI, DeviceCompatibility.detectOem("Xiaomi", "Redmi"))
        assertEquals(DeviceCompatibility.OemFamily.OPPO_ONEPLUS, DeviceCompatibility.detectOem("OnePlus", "OnePlus"))
        assertEquals(DeviceCompatibility.OemFamily.VIVO, DeviceCompatibility.detectOem("vivo", "iQOO"))
        assertEquals(DeviceCompatibility.OemFamily.HUAWEI_HONOR, DeviceCompatibility.detectOem("HONOR", "HONOR"))
        assertEquals(DeviceCompatibility.OemFamily.PIXEL_AOSP, DeviceCompatibility.detectOem("Google", "google"))

        val advice34 = DeviceCompatibility.adviceFor("en", "Xiaomi", "Redmi", 34)
        assertTrue(advice34.needsRestrictedSettingsHint)
        assertTrue(advice34.steps.size >= 2)
        assertTrue(advice34.steps.any { it.contains("Autostart", ignoreCase = true) })
    }

    @Test
    fun uiTreeExtractorFoldsConfusablesAndStripsInvisibleFormatChars() {
        val raw = "A\u200B\u202E\u0430\u0391B" // invisible ZWSP + RLO + Cyrillic 'а' + Greek 'Α'
        val folded = UiTreeExtractor.foldConfusables(raw)
        assertEquals("aaab", folded)
    }
}
