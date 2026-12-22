package com.skypilot.agent

import android.graphics.Rect
import com.skypilot.agent.accessibility.ScreenSnapshot
import com.skypilot.agent.accessibility.UiElement
import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.LoopDetector
import com.skypilot.agent.control.PhoneToolExecutor
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.ToolDefinitions
import com.skypilot.agent.service.SkyPilotForegroundService
import com.skypilot.agent.service.SkyPilotForegroundService.TranscriptMissionAction
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAccuracyTest {

    @Test
    fun arabicAndChessLabelMatchingHandlesDiacriticsAndWordBoundaries() {
        assertEquals("ارسال", UiTreeExtractor.normalizeSearchText("إِرْسَال"))
        assertEquals("وزير ابيض", UiTreeExtractor.normalizeSearchText("وزيرٌ أبيض"))
        assertEquals("المكتبه", UiTreeExtractor.normalizeSearchText("المكتبة"))

        // Exact & Arabic-normalized matches
        assertEquals(100, UiTreeExtractor.labelMatchScore("إرسال", "ارسال"))
        assertTrue(UiTreeExtractor.labelMatchScore("وزير أبيض، d1", "وزير ابيض") >= 50)
        assertTrue(UiTreeExtractor.labelMatchScore("رخ أسود، a8", "a8") >= 80)

        // Short 2-char board coordinates MUST respect word boundaries ("a1" must NOT match "a10")
        assertTrue(UiTreeExtractor.labelMatchScore("فيل أبيض، e7", "e7") >= 80)
        assertEquals(0, UiTreeExtractor.labelMatchScore("square a10", "a1"))
        assertEquals(0, UiTreeExtractor.labelMatchScore("video 1e70", "e7"))
    }

    @Test
    fun clampTapCoordsKeepsPartiallyOffscreenElementsInsideViewport() {
        // Element scrolled partially off top edge (top = -200, bottom = 120) -> visible slice is [4..120] -> center = 62
        val (cx1, cy1) = UiTreeExtractor.clampTapCoords(100, -200, 300, 120, 1080, 2340)
        assertEquals(200, cx1)
        assertEquals(62, cy1)

        // Element extending past right/bottom edge -> clamped safely inside [4..w-4]
        val (cx2, cy2) = UiTreeExtractor.clampTapCoords(900, 2200, 1400, 2600, 1080, 2340)
        assertTrue(cx2 in 900..1076)
        assertTrue(cy2 in 2200..2336)
    }

    @Test
    fun diffSnapshotAlwaysIncludesCompleteElementIdTableToPreventIdDrift() {
        fun makeElem(id: Int, label: String, y: Int) = UiElement(
            id = id,
            text = label,
            contentDesc = "",
            hint = "",
            className = "android.widget.Button",
            viewId = "id/btn_$id",
            boundsPx = Rect(),
            normCenterX = 500,
            normCenterY = y,
            normLeft = 400,
            normTop = y - 10,
            normRight = 600,
            normBottom = y + 10,
            clickable = true,
            editable = false,
            scrollable = false,
            checked = null,
            focused = false,
            isPassword = false
        )

        val prevElems = (1..40).map { i -> makeElem(i, "Square $i", (i * 20).coerceAtMost(980)) }
        val prevSnap = ScreenSnapshot(10L, "com.chess.app", 1080, 2340, prevElems, structuralHash = 111)

        // Insert a new top banner shifting EVERY subsequent element ID by +1!
        val currElems = listOf(makeElem(1, "Legal Move Banner", 10)) +
            prevElems.map { e -> e.copy(id = e.id + 1) }
        val currSnap = ScreenSnapshot(11L, "com.chess.app", 1080, 2340, currElems, structuralHash = 222)

        val diff = currSnap.toDiffJson(prevSnap)
        assertTrue(diff.optBoolean("diff_mode", false))
        assertTrue(diff.optBoolean("screen_changed", false))
        assertEquals(41, diff.getInt("element_count"))

        val elementsArr = diff.getJSONArray("elements")
        assertEquals(41, elementsArr.length())
        // Element #18 is now "Square 17" — and it MUST be present in the diff JSON so IDs never drift!
        val elem18 = elementsArr.getJSONObject(17)
        assertEquals(18, elem18.getInt("id"))
        assertEquals("Square 17", elem18.getString("label"))
    }

    @Test
    fun appQueryAliasResolverHandlesArabicDarijaPrefixesAndCommonApps() {
        assertEquals("chess", PhoneToolExecutor.resolveAppQueryAlias("شطرنج"))
        assertEquals("chess", PhoneToolExecutor.resolveAppQueryAlias("لعبة الشطرنج"))
        assertEquals("chess", PhoneToolExecutor.resolveAppQueryAlias("تطبيق شطرنج"))
        assertEquals("outlook", PhoneToolExecutor.resolveAppQueryAlias("أوتلوك"))
        assertEquals("gallery", PhoneToolExecutor.resolveAppQueryAlias("المعرض"))
        assertEquals("gallery", PhoneToolExecutor.resolveAppQueryAlias("معرض الصور"))
        assertEquals("spotify", PhoneToolExecutor.resolveAppQueryAlias("تطبيق سبوتيفاي"))
        assertEquals("play store", PhoneToolExecutor.resolveAppQueryAlias("المتجر"))
        assertEquals("settings", PhoneToolExecutor.resolveAppQueryAlias("الإعدادات"))
        assertEquals("whatsapp", PhoneToolExecutor.resolveAppQueryAlias("واتس اب"))
    }

    @Test
    fun logSanitizerRedactsSecretsAndPasswords() {
        val secretArgs = JSONObject()
            .put("api_key", "AIzaSecret123")
            .put("pin", "9988")
            .put("query", "chess")
        val safe1 = PhoneToolExecutor.sanitizeArgsForLog("custom", secretArgs)
        assertFalse(safe1.contains("AIzaSecret123"))
        assertFalse(safe1.contains("9988"))
        assertTrue(safe1.contains("[REDACTED]"))
        assertTrue(safe1.contains("query=chess"))

        val pwTypeArgs = JSONObject().put("text", "MySecretPass!").put("submit", true)
        val safePw = PhoneToolExecutor.sanitizeArgsForLog("type_text", pwTypeArgs, focusedFieldIsPassword = true)
        assertFalse(safePw.contains("MySecretPass!"))
        assertTrue(safePw.contains("text=[REDACTED]"))

        val noteArgs = JSONObject().put("key", "bank_code").put("value", "445566")
        val safeNote = PhoneToolExecutor.sanitizeArgsForLog("remember_note", noteArgs)
        assertFalse(safeNote.contains("445566"))
        assertTrue(safeNote.contains("value=[REDACTED]"))
    }

    @Test
    fun loopDetectorBlocksRepeatedOpenAppButAllowsMultiTapCanvasGames() {
        val detector = LoopDetector()

        // 1. Consecutive identical open_app triggers Stage 1 hint then Stage 2 pause
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("open_app", "{\"query\":\"chess\"}", 100).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("open_app", "{\"query\":\"chess\"}", 100).status)
        assertEquals(LoopDetector.Status.PAUSE_ASK_USER, detector.recordAndEvaluate("open_app", "{\"query\":\"chess\"}", 100).status)

        // Switching to a different app resets repetition cleanly
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("open_app", "{\"query\":\"outlook\"}", 200).status)

        // 2. Sparse canvas/game screen (elementCount = 2) allows up to 6 distinct taps without false-blocking
        detector.reset()
        for (i in 1..6) {
            assertEquals(
                "Distinct tap #$i on canvas game must stay OK",
                LoopDetector.Status.OK,
                detector.recordAndEvaluate("tap", "x=${i * 100},y=500", 777, elementCount = 2).status
            )
        }
        // 7th consecutive static-hash tap catches a truly stuck canvas screen
        assertEquals(
            LoopDetector.Status.HINT_ALTERNATIVE,
            detector.recordAndEvaluate("tap", "x=700,y=500", 777, elementCount = 2).status
        )

        // Identical tap 3x on canvas is STILL caught immediately by Pattern 1
        detector.reset()
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "x=500,y=500", 777, elementCount = 2).status)
        assertEquals(LoopDetector.Status.OK, detector.recordAndEvaluate("tap", "x=500,y=500", 777, elementCount = 2).status)
        assertEquals(LoopDetector.Status.HINT_ALTERNATIVE, detector.recordAndEvaluate("tap", "x=500,y=500", 777, elementCount = 2).status)
    }

    @Test
    fun transcriptCoalescingPreventsFragmentedVoiceMissions() {
        // First spoken chunk starts a new mission
        val d1 = SkyPilotForegroundService.decideTranscriptMissionAction(
            existingMissionId = "",
            existingPrompt = "",
            existingStepsCount = 0,
            lastTranscriptAtMs = 0L,
            nowMs = 10_000L,
            incomingChunk = "أوكي دابا حرك"
        )
        assertEquals(TranscriptMissionAction.START_NEW, d1.action)
        assertEquals("أوكي دابا حرك", d1.mergedPrompt)

        // Continuation chunk 1.2s later (before steps ran) APPENDS instead of shattering the mission!
        val d2 = SkyPilotForegroundService.decideTranscriptMissionAction(
            existingMissionId = "m_1",
            existingPrompt = "أوكي دابا حرك",
            existingStepsCount = 0,
            lastTranscriptAtMs = 10_000L,
            nowMs = 11_200L,
            incomingChunk = "الكوين إلى e5"
        )
        assertEquals(TranscriptMissionAction.APPEND, d2.action)
        assertEquals("أوكي دابا حرك الكوين إلى e5", d2.mergedPrompt)

        // Short filler ("دير") 1.5s after a mission with steps is IGNORED
        val d3 = SkyPilotForegroundService.decideTranscriptMissionAction(
            existingMissionId = "m_1",
            existingPrompt = "أوكي دابا حرك الكوين إلى e5",
            existingStepsCount = 2,
            lastTranscriptAtMs = 11_200L,
            nowMs = 12_700L,
            incomingChunk = "دير"
        )
        assertEquals(TranscriptMissionAction.IGNORE, d3.action)

        // Substantive new command later starts a clean new mission
        val d4 = SkyPilotForegroundService.decideTranscriptMissionAction(
            existingMissionId = "m_1",
            existingPrompt = "أوكي دابا حرك الكوين إلى e5",
            existingStepsCount = 2,
            lastTranscriptAtMs = 11_200L,
            nowMs = 20_000L,
            incomingChunk = "افتح واتساب وسيفط سلام"
        )
        assertEquals(TranscriptMissionAction.START_NEW, d4.action)
        assertEquals("افتح واتساب وسيفط سلام", d4.mergedPrompt)
    }

    @Test
    fun toolDefinitionsExposeTapTextExpectedLabelAndAutonomousGuidance() {
        val tapText = ToolDefinitions.allTools.firstOrNull { it.name == "tap_text" }
        assertNotNull(tapText)
        assertTrue(tapText!!.params.any { it.name == "text" && it.required })

        val tapElement = ToolDefinitions.allTools.firstOrNull { it.name == "tap_element" }
        assertNotNull(tapElement)
        assertTrue(tapElement!!.params.any { it.name == "expected_label" })

        val prompt = ToolDefinitions.buildSystemInstruction("", fullAuthority = false, trustLevel = TrustLevel.AUTONOMOUS)
        assertTrue(prompt.contains("tap_text"))
        assertTrue(prompt.contains("expected_label"))
        assertTrue(prompt.contains("FINISH THE WHOLE TASK"))
        assertTrue(prompt.contains("PROVE IT, THEN STOP"))
        assertTrue(prompt.contains("WRITE EXACTLY WHAT WAS ASKED"))
        assertTrue(prompt.contains("MOROCCAN DARIJA"))

        // SafetyGuard protects tap_text inside SkyPilot and banking apps
        val selfTapText = SafetyGuard.evaluateTool(
            "tap_text",
            JSONObject().put("text", "Allow"),
            TrustLevel.FULL_AUTHORITY,
            "com.skypilot.agent"
        )
        assertEquals(SafetyGuard.DecisionType.BLOCK, selfTapText.decision)

        val bankTapText = SafetyGuard.evaluateTool(
            "tap_text",
            JSONObject().put("text", "Confirm"),
            TrustLevel.INTERACTIVE,
            "com.cih.cihmobile"
        )
        assertEquals(SafetyGuard.DecisionType.BLOCK, bankTapText.decision)

        // Localization covers tap_text in EN/AR/FR
        assertTrue(AppStrings.toolActionLabel("tap_text", "e7", "en").contains("e7"))
        assertTrue(AppStrings.toolActionLabel("tap_text", "e7", "ar").contains("e7"))
        assertTrue(AppStrings.toolActionLabel("tap_text", "e7", "fr").contains("e7"))
    }
}
