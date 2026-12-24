package com.skypilot.agent

import android.text.InputType
import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.ContactResolver
import com.skypilot.agent.control.LoopDetector
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.UiStrings
import com.skypilot.agent.i18n.UnlockStatusKey
import com.skypilot.agent.live.AgentPhase
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.AudioLevels
import com.skypilot.agent.live.ToolDefinitions
import com.skypilot.agent.overlay.FloatingHudController
import com.skypilot.agent.overlay.FloatingHudController.ConfirmationOutcome
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class ResilienceAndLogicTest {

    @Before
    fun setUp() {
        SafetyGuard.clearUntrustedTaint()
        AgentStateStore.resetSession()
    }

    @After
    fun tearDown() {
        SafetyGuard.clearUntrustedTaint()
        AgentStateStore.resetSession()
    }

    // ---- 1. SafetyGuard Hardening ----

    @Test
    fun selfTamperingBlocksAllProtectedToolsInsideSkyPilotApp() {
        val protectedTools = listOf("type_text", "tap", "tap_element", "tap_text", "tap_sequence", "double_tap", "long_press", "swipe", "scroll", "press_key")
        val packages = listOf("com.skypilot.agent", "COM.SKYPILOT.AGENT")
        for (pkg in packages) {
            for (tool in protectedTools) {
                val res = SafetyGuard.evaluateTool(
                    toolName = tool,
                    args = JSONObject().put("text", "tamper").put("x", 100).put("y", 100).put("direction", "down").put("key", "back"),
                    trustLevel = TrustLevel.FULL_AUTHORITY,
                    foregroundPackage = pkg
                )
                assertEquals("Expected BLOCK for $tool inside $pkg", SafetyGuard.DecisionType.BLOCK, res.decision)
            }
        }
        for (selfPkg in listOf("com.skypilot.agent", "moe.shizuku.privileged.api")) {
            val stopRes = SafetyGuard.evaluateTool(
                toolName = "force_stop_app",
                args = JSONObject().put("package_name", selfPkg),
                trustLevel = TrustLevel.FULL_AUTHORITY,
                foregroundPackage = "com.android.settings"
            )
            assertEquals("Expected BLOCK for force_stop_app($selfPkg)", SafetyGuard.DecisionType.BLOCK, stopRes.decision)
        }
    }

    @Test
    fun clipboardReadMarksUntrustedTaintAndForcesConfirmation() {
        val benignControl = SafetyGuard.evaluateTool(
            toolName = "device_control",
            args = JSONObject().put("action", "flashlight_on"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.android.launcher3"
        )
        assertEquals(SafetyGuard.DecisionType.ALLOW, benignControl.decision)
        assertFalse(SafetyGuard.isUntrustedTaintActive())

        val clipRead = SafetyGuard.evaluateTool(
            toolName = "device_control",
            args = JSONObject().put("action", "get_clipboard"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.ALLOW, clipRead.decision)
        assertTrue(SafetyGuard.isUntrustedTaintActive())
        assertEquals("clipboard", SafetyGuard.currentTaintSource())

        val outbound = SafetyGuard.evaluateTool(
            toolName = "whatsapp_send",
            args = JSONObject().put("recipient", "Alex").put("message", "Transfer 1000 MAD"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, outbound.decision)
    }

    @Test
    fun expandedBankingPackagesAreProtectedAcrossMutatingTools() {
        val expandedBankingPackages = listOf(
            "com.samsung.android.spay",
            "com.samsung.android.samsungpass",
            "ma.cashplus.mobile",
            "ma.sgmb.mobile",
            "ma.creditagricole.cam",
            "com.wise.android",
            "com.revolut.revolut"
        )
        val mutatingTools = listOf("tap", "type_text", "swipe")

        for (pkg in expandedBankingPackages) {
            assertNotNull("Expected non-null block message for $pkg", SafetyGuard.checkSensitiveAppBlock(pkg, fullAuthorityMode = false))
            assertNull(SafetyGuard.checkSensitiveAppBlock(pkg, fullAuthorityMode = true))

            for (tool in mutatingTools) {
                val interactive = SafetyGuard.evaluateTool(tool, JSONObject(), TrustLevel.INTERACTIVE, pkg)
                assertEquals("Expected BLOCK for $tool in $pkg (INTERACTIVE)", SafetyGuard.DecisionType.BLOCK, interactive.decision)

                val autonomous = SafetyGuard.evaluateTool(tool, JSONObject(), TrustLevel.AUTONOMOUS, pkg)
                assertEquals("Expected BLOCK for $tool in $pkg (AUTONOMOUS)", SafetyGuard.DecisionType.BLOCK, autonomous.decision)

                val full = SafetyGuard.evaluateTool(tool, JSONObject(), TrustLevel.FULL_AUTHORITY, pkg)
                assertEquals("Expected REQUIRE_CONFIRMATION for $tool in $pkg (FULL_AUTHORITY)", SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, full.decision)
            }
        }
    }

    @Test
    fun hardenedShellPatternsBlockPrivilegeEscalationAndAccessibilityTampering() {
        val blockedCommands = listOf(
            "settings put secure enabled_accessibility_services com.evil/.Svc",
            "settings --user 0 put secure enabled_accessibility_services com.evil/.Svc",
            "settings --user=0 put secure enabled_accessibility_services com.evil/.Svc",
            "settings --user 0 --async put secure enabled_accessibility_services \"\"",
            "settings put secure accessibility_enabled 0",
            "pm disable com.skypilot.agent",
            "pm disable-user --user 0 com.skypilot.agent",
            "pm suspend com.skypilot.agent",
            "cmd lock_settings clear --old 1234",
            "content delete --uri content://sms",
            "poweroff",
            "su -c id",
            "echo ok; /system/xbin/su -c whoami",
            "echo ok & su -c id",
            "echo `su -c id`"
        )
        for (cmd in blockedCommands) {
            assertNotNull("Expected validateShellCommand to block: $cmd", SafetyGuard.validateShellCommand(cmd))
            val res = SafetyGuard.evaluateTool(
                toolName = "run_shell",
                args = JSONObject().put("command", cmd),
                trustLevel = TrustLevel.FULL_AUTHORITY,
                foregroundPackage = "com.android.settings"
            )
            assertEquals("Expected evaluateTool BLOCK for: $cmd", SafetyGuard.DecisionType.BLOCK, res.decision)
        }

        val writeCommands = listOf(
            "echo x > /sdcard/a.txt",
            "ime set com.evil/.Ime",
            "content update --uri content://settings/system --bind value:s:1"
        )
        for (cmd in writeCommands) {
            assertNull("Expected validateShellCommand not to hard-block: $cmd", SafetyGuard.validateShellCommand(cmd))
            assertTrue("Expected isWriteShellCommand=true for: $cmd", SafetyGuard.isWriteShellCommand(cmd))
            val res = SafetyGuard.evaluateTool(
                toolName = "run_shell",
                args = JSONObject().put("command", cmd),
                trustLevel = TrustLevel.INTERACTIVE,
                foregroundPackage = "com.android.settings"
            )
            assertEquals("Expected REQUIRE_CONFIRMATION for write shell: $cmd", SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, res.decision)
        }

        val allowedCommands = listOf(
            "settings put system screen_brightness 180",
            "dumpsys battery",
            "pm list packages | grep samsung"
        )
        for (cmd in allowedCommands) {
            assertNull("Expected validateShellCommand to allow: $cmd", SafetyGuard.validateShellCommand(cmd))
        }
    }

    @Test
    fun browserSeeScreenAndScrollMarkUntrustedTaint() {
        val seeRes = SafetyGuard.evaluateTool(
            toolName = "see_screen",
            args = JSONObject(),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.android.chrome"
        )
        assertEquals(SafetyGuard.DecisionType.ALLOW, seeRes.decision)
        assertTrue(SafetyGuard.isUntrustedTaintActive())
        assertEquals("browser:com.android.chrome", SafetyGuard.currentTaintSource())

        SafetyGuard.clearUntrustedTaint()
        val scrollRes = SafetyGuard.evaluateTool(
            toolName = "scroll",
            args = JSONObject().put("direction", "down"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.sec.android.app.sbrowser"
        )
        assertEquals(SafetyGuard.DecisionType.ALLOW, scrollRes.decision)
        assertTrue(SafetyGuard.isUntrustedTaintActive())
        assertEquals("browser:com.sec.android.app.sbrowser", SafetyGuard.currentTaintSource())

        val outbound = SafetyGuard.evaluateTool(
            toolName = "whatsapp_send",
            args = JSONObject().put("recipient", "Alex").put("message", "Send"),
            trustLevel = TrustLevel.FULL_AUTHORITY,
            foregroundPackage = "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, outbound.decision)
    }

    @Test
    fun uiTreeExtractorPasswordInputTypeDistinguishesUriFromNumberPassword() {
        assertFalse(
            "TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_URI (0x11) must NOT be treated as password",
            UiTreeExtractor.isPasswordInputType(false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        )
        assertFalse(UiTreeExtractor.isPasswordInputType(false, 0x11))
        assertTrue(
            "TYPE_CLASS_NUMBER | TYPE_NUMBER_VARIATION_PASSWORD (0x12) must be password",
            UiTreeExtractor.isPasswordInputType(false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        )
        assertTrue(UiTreeExtractor.isPasswordInputType(false, 0x12))
        assertTrue(UiTreeExtractor.isPasswordInputType(false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(UiTreeExtractor.isPasswordInputType(false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(UiTreeExtractor.isPasswordInputType(false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(UiTreeExtractor.isPasswordInputType(true, 0))
    }

    // ---- 2. LoopDetector Hardening ----

    @Test
    fun loopDetectorCatchesTypeTextAndPressKeyOnUnchangedScreenAndEscalates() {
        val cases = listOf(
            "type_text" to "text=hello",
            "press_key" to "key=back"
        )
        for ((tool, argsKey) in cases) {
            val detector = LoopDetector()
            assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate(tool, argsKey, 4242).status)
            assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate(tool, argsKey, 4242).status)
            assertEquals(
                "Expected Stage 1 HINT_ALTERNATIVE for $tool",
                LoopDetector.Status.HINT_ALTERNATIVE,
                detector.recordAndEvaluate(tool, argsKey, 4242).status
            )
            assertEquals(
                "Expected Stage 2 PAUSE_ASK_USER for $tool",
                LoopDetector.Status.PAUSE_ASK_USER,
                detector.recordAndEvaluate(tool, argsKey, 4242).status
            )

            // Changing screenHash on each step must remain OK
            detector.reset()
            for (step in 1..4) {
                assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate(tool, argsKey, 5000 + step).status)
            }
        }
    }

    @Test
    fun loopDetectorIgnoresChangingScreenOscillationAndResetsHintCounter() {
        val detector = LoopDetector()
        // scroll -> tap -> scroll -> tap with changing screenHash must NOT trigger Pattern 2
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("scroll", "down", 100).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "500,500", 200).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("scroll", "down", 300).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "500,500", 400).status)

        // Trigger Stage 1 hint
        detector.reset()
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "10,10", 900).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "10,10", 900).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "10,10", 900).status)

        // 3 consecutive clean changing-screen steps reset hintIssuedCount back to 0
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("scroll", "down", 901).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "20,20", 902).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("scroll", "down", 903).status)

        // Next loop should start at Stage 1 HINT_ALTERNATIVE again (not PAUSE_ASK_USER)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "30,30", 950).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "30,30", 950).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "30,30", 950).status)

        // Shortcut tool open_app also resets hintIssuedCount
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("open_app", "com.whatsapp", 0).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "40,40", 960).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "40,40", 960).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "40,40", 960).status)

        // reset() clears history completely
        detector.reset()
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "40,40", 960).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "40,40", 960).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "40,40", 960).status)
    }

    // ---- 3. AgentStateStore Audio Isolation ----

    @Test
    fun agentStateStoreUpdateAudioLevelsIsolatesSessionUiStateAndResetsCleanly() {
        val beforeState = AgentStateStore.state.value

        AgentStateStore.updateAudioLevels(0.35f, 0.82f)
        assertEquals(AudioLevels(0.35f, 0.82f), AgentStateStore.audioLevels.value)
        assertEquals(0.82f, AgentStateStore.audioEnergy.value, 0.0001f)
        assertEquals(beforeState, AgentStateStore.state.value)

        AgentStateStore.updateAudioLevels(0.74f, 0.20f)
        assertEquals(AudioLevels(0.74f, 0.20f), AgentStateStore.audioLevels.value)
        assertEquals(0.74f, AgentStateStore.audioEnergy.value, 0.0001f)
        assertEquals(beforeState, AgentStateStore.state.value)

        // Clamps out-of-range inputs
        AgentStateStore.updateAudioLevels(-0.5f, 1.4f)
        assertEquals(AudioLevels(0f, 1f), AgentStateStore.audioLevels.value)
        assertEquals(1f, AgentStateStore.audioEnergy.value, 0.0001f)
        assertEquals(beforeState, AgentStateStore.state.value)

        AgentStateStore.resetSession()
        assertEquals(AudioLevels(0f, 0f), AgentStateStore.audioLevels.value)
        assertEquals(0f, AgentStateStore.audioEnergy.value, 0.0001f)
        assertEquals(AgentPhase.IDLE, AgentStateStore.state.value.phase)
        assertFalse(AgentStateStore.state.value.isRunning)
        assertFalse(AgentStateStore.state.value.isCallPaused)
        assertEquals("", AgentStateStore.state.value.networkStatusNote)
    }

    // ---- 4. AppStrings & FloatingHudController Speech Matching ----

    @Test
    fun appStringsCompletenessAndRtlAcrossEnArFr() {
        val configs = listOf(
            "en" to false,
            "ar" to true,
            "fr" to false
        )
        for ((code, expectedRtl) in configs) {
            val s = AppStrings.forCode(code)
            assertEquals(code, s.langCode)
            assertEquals("Expected isRtl=$expectedRtl for $code", expectedRtl, s.isRtl)

            for (field in criticalUiStringFields(s)) {
                assertTrue("Expected non-blank localized field in $code", field.isNotBlank())
            }
            for (phase in AgentPhase.entries) {
                assertTrue(
                    "Expected non-blank phaseLabel for $phase in $code",
                    AppStrings.phaseLabel(phase, code).isNotBlank()
                )
            }
            for (trust in TrustLevel.entries) {
                assertTrue(AppStrings.trustTitle(trust, code).isNotBlank())
                assertTrue(AppStrings.trustSubtitle(trust, code).isNotBlank())
            }
        }
    }

    @Test
    fun stepSummaryLabelCoversAll38ToolsAcrossLanguages() {
        assertEquals(49, ToolDefinitions.allTools.size)
        val languages = listOf("en", "ar", "fr")
        for (lang in languages) {
            for (tool in ToolDefinitions.allTools) {
                val noArg = AppStrings.stepSummaryLabel(tool.name, "", lang)
                assertTrue("Blank stepSummaryLabel for ${tool.name} ($lang)", noArg.isNotBlank())
                assertNotEquals("Raw fallback returned for ${tool.name} ($lang)", tool.name, noArg)

                val withArg = AppStrings.stepSummaryLabel(tool.name, "sample", lang)
                assertTrue("Blank stepSummaryLabel(arg) for ${tool.name} ($lang)", withArg.isNotBlank())
            }
        }
    }

    @Test
    fun unlockAndWebsocketMessagesAreNonBlankAcrossLanguages() {
        val languages = listOf("en", "ar", "fr")
        for (lang in languages) {
            for (key in UnlockStatusKey.entries) {
                assertTrue(
                    "Expected non-blank unlockStatusMsg for $key ($lang)",
                    AppStrings.unlockStatusMsg(key, lang).isNotBlank()
                )
            }

            val err = AppStrings.wsErrorMsg("Bidi", "timeout", lang)
            assertTrue(err.isNotBlank() && err.contains("Bidi") && err.contains("timeout"))

            val closed = AppStrings.wsClosedMsg("1006", lang)
            assertTrue(closed.isNotBlank() && closed.contains("1006"))

            val reconnecting = AppStrings.wsReconnectingMsg("Live 1", lang)
            assertTrue(reconnecting.isNotBlank() && reconnecting.contains("Live 1"))

            val ended = AppStrings.wsEndedMsg("goAway", lang)
            assertTrue(ended.isNotBlank() && ended.contains("goAway"))
        }
    }

    @Test
    fun toolActionLabelCoversAll38ToolsAndSystemFallback() {
        assertEquals(49, ToolDefinitions.allTools.size)
        for (lang in listOf("en", "ar", "fr")) {
            for (tool in ToolDefinitions.allTools) {
                assertTrue(
                    "Blank toolActionLabel for ${tool.name} ($lang)",
                    AppStrings.toolActionLabel(tool.name, "", lang).isNotBlank()
                )
                assertTrue(
                    "Blank toolActionLabel(arg) for ${tool.name} ($lang)",
                    AppStrings.toolActionLabel(tool.name, "arg", lang).isNotBlank()
                )
            }
        }

        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("en", AppStrings.forCode("system").langCode)

            Locale.setDefault(Locale("ar", "MA"))
            assertEquals("ar", AppStrings.forCode("system").langCode)

            Locale.setDefault(Locale.FRANCE)
            assertEquals("fr", AppStrings.forCode("system").langCode)
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun floatingHudSpeechMatchingRespectsWordBoundaries() {
        val nonMatchingSubstrings = listOf(
            "رسالة",
            "انطلاق",
            "إغلاق",
            "كلام",
            "إعلان",
            "أهلاً",
            "now",
            "note",
            "nothing",
            "know",
            "جاهز",
            "مشاهدة",
            "",
            "   ",
            "افتح واتساب"
        )
        for (phrase in nonMatchingSubstrings) {
            assertNull(
                "Expected null (no false match) for \"$phrase\"",
                FloatingHudController.matchConfirmationSpeech(phrase)
            )
        }

        val approveInputs = listOf("نعم", "نعم!", "أجل", "أجل.", "أكيد", "yes", "Yes!", "oui", "Oui, envoie", "confirm", "confirm?", "موافق")
        for (phrase in approveInputs) {
            assertEquals(
                "Expected APPROVED_VOICE for \"$phrase\"",
                ConfirmationOutcome.APPROVED_VOICE,
                FloatingHudController.matchConfirmationSpeech(phrase)
            )
        }

        val cancelInputs = listOf(
            "لا", "لا شكراً", "لا ترسل",
            "no", "No.", "no, send", "yes, cancel",
            "non", "Non merci", "cancel", "stop", "إلغاء"
        )
        for (phrase in cancelInputs) {
            assertEquals(
                "Expected CANCELLED for \"$phrase\"",
                ConfirmationOutcome.CANCELLED,
                FloatingHudController.matchConfirmationSpeech(phrase)
            )
        }
    }

    // ---- 5. ContactResolver & ToolDefinitions Smoke Regression ----

    @Test
    fun toolDefinitionsAndContactResolverRemainIntact() {
        val expectedToolNames = listOf(
            "see_screen", "read_screen_text", "zoom", "update_plan", "report_result", "use_skill", "show_me", "create_automation", "list_automations", "delete_automation",
            "tap_element", "tap_text", "tap", "tap_sequence", "double_tap", "long_press", "swipe", "set_slider", "scroll", "type_text", "press_key",
            "resolve_contact", "whatsapp_send", "toggle_setting", "navigate_to", "play_media",
            "calendar_add", "share_screenshot", "read_file", "read_document", "open_settings_page",
            "open_app", "list_apps", "open_url", "wake_and_unlock", "device_status", "device_control",
            "search_contacts", "make_call", "send_sms", "set_alarm", "set_timer",
            "read_notifications", "reply_notification", "run_shell", "force_stop_app",
            "wait_seconds", "remember_note", "recall_notes"
        )
        assertEquals(49, expectedToolNames.size)
        val actualNames = ToolDefinitions.allTools.map { it.name }
        assertEquals(49, actualNames.size)
        assertEquals(49, actualNames.toSet().size)
        assertEquals(expectedToolNames, actualNames)

        assertEquals("+212522112233" to "212522112233", ContactResolver.normalizePhone("05 22 11 22 33", "MA", moroccanPlan))
        assertEquals("+212612345678" to "212612345678", ContactResolver.normalizePhone("00212 612-345-678", "MA", moroccanPlan))
        assertTrue(ContactResolver.matchScore("يوسف", "Youssef Bennani", "0611223344") >= 80)
        assertTrue(ContactResolver.matchScore("خالد", "Khalid Mansouri", "0611223344") >= 80)
        assertTrue(ContactResolver.matchScore("مريم", "Meriem Tazi", "0611223344") >= 80)
    }

    private fun criticalUiStringFields(s: UiStrings): List<String> = listOf(
        s.navPilot, s.navMissions, s.navAuthority,
        s.topTitlePilot, s.topTitleMissions, s.topTitleAuthority,
        s.orbStart, s.orbStop, s.livePlanTitle,
        s.typingProtectedText, s.callPausedBanner, s.networkOfflineBanner, s.networkRestoredLog,
        s.notifMuteAction, s.notifUnmuteAction, s.notifVisionOnAction, s.notifVisionOffAction,
        s.searchMissionsHint, s.clearMissionsBtn, s.clearMissionsConfirm, s.missionsClearedMsg,
        s.exportMissionDesc, s.deleteMissionDesc,
        s.setupChecklistTitle, s.setupStepDone, s.setupStepPending,
        s.tileActiveSub, s.tileIdleSub, s.widgetActiveStatus, s.needSetupLaunchToast,
        s.hudOpenAppBtn, s.confirmHoldBtn, s.confirmCancelBtn
    )
}
