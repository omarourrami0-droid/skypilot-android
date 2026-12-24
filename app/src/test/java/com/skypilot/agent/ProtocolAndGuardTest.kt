package com.skypilot.agent

import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.ContactResolver
import com.skypilot.agent.control.LoopDetector
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.AgentPhase
import com.skypilot.agent.live.ToolDefinitions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProtocolAndGuardTest {

    @Before
    fun resetGuard() {
        SafetyGuard.clearUntrustedTaint()
    }

    @Test
    fun duplexNeverUsesMinimalThinkingLevel() {
        assertEquals(ThinkingLevel.LOW, ThinkingLevel.MINIMAL.effectiveFor(LiveModel.GEMINI_LIVE_DUPLEX_1))
        assertEquals(ThinkingLevel.MINIMAL, ThinkingLevel.MINIMAL.effectiveFor(LiveModel.GEMINI_LIVE_1))
        assertEquals(ThinkingLevel.MINIMAL, ThinkingLevel.MINIMAL.effectiveFor(LiveModel.GEMINI_4_LIVE))
        assertEquals(ThinkingLevel.HIGH, ThinkingLevel.HIGH.effectiveFor(LiveModel.GEMINI_LIVE_DUPLEX_1))
    }

    @Test
    fun liveInteractionsToolSchemaIsValid() {
        val tools = ToolDefinitions.toLiveInteractionsToolsJson(includeGoogleSearch = true)
        assertEquals(ToolDefinitions.allTools.size + 1, tools.length())
        assertTrue(ToolDefinitions.allTools.size >= 37)
        val first = tools.getJSONObject(0)
        assertEquals("function", first.getString("type"))
        assertEquals("see_screen", first.getString("name"))
        assertEquals("object", first.getJSONObject("parameters").getString("type"))
        val last = tools.getJSONObject(tools.length() - 1)
        assertEquals("google_search", last.getString("type"))
    }

    @Test
    fun bidiToolSchemaUsesUppercaseTypesAndNonBlocking() {
        val tools = ToolDefinitions.toBidiToolsJson(includeGoogleSearch = false, nonBlocking = true)
        assertEquals(1, tools.length())
        val decls = tools.getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals(ToolDefinitions.allTools.size, decls.length())
        for (i in 0 until decls.length()) {
            val d = decls.getJSONObject(i)
            assertEquals("NON_BLOCKING", d.getString("behavior"))
            val takesArguments = ToolDefinitions.allTools.first { it.name == d.getString("name") }.params.isNotEmpty()
            assertEquals(takesArguments, d.has("parameters"))
            if (takesArguments) assertEquals("OBJECT", d.getJSONObject("parameters").getString("type"))
        }
    }

    @Test
    fun safetyGuardBlocksDestructiveShellCommands() {
        assertNotNull(SafetyGuard.validateShellCommand("rm -rf /sdcard"))
        assertNotNull(SafetyGuard.validateShellCommand("pm uninstall com.whatsapp"))
        assertNotNull(SafetyGuard.validateShellCommand("pm clear com.whatsapp"))
        assertNotNull(SafetyGuard.validateShellCommand("mkfs.ext4 /dev/block/sda"))
        assertNotNull(SafetyGuard.validateShellCommand("reboot"))
        assertNull(SafetyGuard.validateShellCommand("settings put system screen_brightness 180"))
        assertNull(SafetyGuard.validateShellCommand("svc wifi enable"))
    }

    @Test
    fun trustDialReadOnlyBlocksAllMutatingTools() {
        val tapRes = SafetyGuard.evaluateTool("tap", JSONObject().put("x", 500).put("y", 500), TrustLevel.READ_ONLY, "com.whatsapp")
        assertEquals(SafetyGuard.DecisionType.BLOCK, tapRes.decision)

        val readRes = SafetyGuard.evaluateTool("see_screen", JSONObject(), TrustLevel.READ_ONLY, "com.whatsapp")
        assertEquals(SafetyGuard.DecisionType.ALLOW, readRes.decision)
    }

    @Test
    fun selfTamperingInsideSkyPilotAppIsBlocked() {
        val res = SafetyGuard.evaluateTool("tap", JSONObject().put("x", 200).put("y", 200), TrustLevel.FULL_AUTHORITY, "com.skypilot.agent")
        assertEquals(SafetyGuard.DecisionType.BLOCK, res.decision)
    }

    @Test
    fun financialAppsProtectedAcrossAllToolsIncludingSwipe() {
        val swipeInteractive = SafetyGuard.evaluateTool("swipe", JSONObject(), TrustLevel.INTERACTIVE, "com.cih.cihmobile")
        assertEquals(SafetyGuard.DecisionType.BLOCK, swipeInteractive.decision)

        val swipeFull = SafetyGuard.evaluateTool("swipe", JSONObject(), TrustLevel.FULL_AUTHORITY, "com.cih.cihmobile")
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, swipeFull.decision)
    }

    @Test
    fun promptInjectionTaintForcesConfirmationEvenInFullAuthority() {
        // Without taint, FULL_AUTHORITY allows whatsapp_send directly
        val clean = SafetyGuard.evaluateTool(
            "whatsapp_send",
            JSONObject().put("recipient", "Alex").put("message", "Hello"),
            TrustLevel.FULL_AUTHORITY,
            "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.ALLOW, clean.decision)

        // Reading notifications marks session with untrusted taint
        SafetyGuard.evaluateTool("read_notifications", JSONObject(), TrustLevel.FULL_AUTHORITY, "com.whatsapp")
        assertTrue(SafetyGuard.isUntrustedTaintActive())

        // Now whatsapp_send MUST require explicit human confirmation!
        val tainted = SafetyGuard.evaluateTool(
            "whatsapp_send",
            JSONObject().put("recipient", "Alex").put("message", "Send money"),
            TrustLevel.FULL_AUTHORITY,
            "com.whatsapp"
        )
        assertEquals(SafetyGuard.DecisionType.REQUIRE_CONFIRMATION, tainted.decision)

        // Fresh user turn clears taint
        SafetyGuard.clearUntrustedTaint()
        assertFalse(SafetyGuard.isUntrustedTaintActive())
    }

    @Test
    fun loopDetectorCatchesOscillationAndEscalatesInTwoStages() {
        val detector = LoopDetector()
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap_element", "id=1", 100).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap_element", "id=2", 101).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap_element", "id=1", 100).status)
        // A -> B -> A -> B triggers Stage 1 hint
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap_element", "id=2", 101).status)
        // Repeating oscillation escalates to Stage 2 pause
        detector.recordAndEvaluate("tap_element", "id=1", 100)
        assertEquals(LoopDetector.Status.PAUSE_ASK_USER, detector.recordAndEvaluate("tap_element", "id=2", 101).status)
    }

    @Test
    fun loopDetectorCatchesFrozenScreenAcrossDifferentTaps() {
        val detector = LoopDetector()
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "100,100", 777).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "200,200", 777).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "300,300", 777).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "400,400", 777).status)
    }

    @Test
    fun contactResolverHandlesMoroccanNumbersAndArabicLatinMatching() {
        assertEquals("+212612345678" to "212612345678", ContactResolver.normalizePhone("06 12-34-56-78", "MA", moroccanPlan))
        assertEquals("+212700112233" to "212700112233", ContactResolver.normalizePhone("0700112233", "MA", moroccanPlan))
        assertEquals("+212612345678" to "212612345678", ContactResolver.normalizePhone("+212 612 345 678", "MA", moroccanPlan))

        assertTrue(ContactResolver.matchScore("محمد", "Mohamed Alami", "0611223344") >= 80)
        assertTrue(ContactResolver.matchScore("فاطمة", "Fatima Zahra", "0611223344") >= 80)
        assertTrue(ContactResolver.matchScore("ماما", "Maman", "0611223344") >= 80)
        assertTrue(ContactResolver.matchScore("كريم", "Karim Benali", "0611223344") >= 80)
    }

    @Test
    fun systemInstructionInjectsEncryptedMemoryAndTrustLevel() {
        val prompt = ToolDefinitions.buildSystemInstruction(
            customInstructions = "Prefer Moroccan Darija.",
            fullAuthority = true,
            trustLevel = TrustLevel.FULL_AUTHORITY,
            savedMemory = mapOf("ماما" to "+212600000001")
        )
        assertTrue(prompt.contains("wake_and_unlock"))
        assertTrue(prompt.contains("Trust Dial is FULL_AUTHORITY"))
        assertTrue(prompt.contains("ماما: +212600000001"))
        assertTrue(prompt.contains("Prefer Moroccan Darija."))
    }

    @Test
    fun interfaceLocalizationDefaultsToEnglishAndSupportsArabicAndFrench() {
        val en = AppStrings.forCode("en")
        assertEquals("en", en.langCode)
        assertFalse(en.isRtl)
        assertEquals("Launch", en.orbStart)
        assertEquals("Pilot", en.navPilot)

        val ar = AppStrings.forCode("ar")
        assertEquals("ar", ar.langCode)
        assertTrue(ar.isRtl)
        assertEquals("انطلاق", ar.orbStart)
        assertEquals("الطيّار", ar.navPilot)

        val fr = AppStrings.forCode("fr")
        assertEquals("fr", fr.langCode)
        assertFalse(fr.isRtl)
        assertEquals("Lancer", fr.orbStart)
        assertEquals("Pilote", fr.navPilot)

        assertEquals("Ready to launch", AppStrings.phaseLabel(AgentPhase.IDLE, "en"))
        assertEquals("جاهز للانطلاق", AppStrings.phaseLabel(AgentPhase.IDLE, "ar"))
        assertEquals("Prêt à démarrer", AppStrings.phaseLabel(AgentPhase.IDLE, "fr"))

        val confirmEn = SafetyGuard.evaluateTool(
            "whatsapp_send",
            JSONObject().put("recipient", "Alex").put("message", "Hi"),
            TrustLevel.INTERACTIVE,
            "com.whatsapp",
            langCode = "en"
        )
        assertEquals("Confirm WhatsApp Message", confirmEn.titleArabic)

        val confirmFr = SafetyGuard.evaluateTool(
            "whatsapp_send",
            JSONObject().put("recipient", "Alex").put("message", "Salut"),
            TrustLevel.INTERACTIVE,
            "com.whatsapp",
            langCode = "fr"
        )
        assertEquals("Confirmer message WhatsApp", confirmFr.titleArabic)
    }
}
