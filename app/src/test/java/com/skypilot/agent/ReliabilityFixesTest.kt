package com.skypilot.agent

import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.ContactResolver
import com.skypilot.agent.control.InstantCommandRouter
import com.skypilot.agent.control.ResolvedContact
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.control.SafetyGuard.DecisionType
import com.skypilot.agent.live.VisionHistory
import com.skypilot.agent.overlay.FloatingHudController.Companion.matchConfirmationSpeech
import com.skypilot.agent.overlay.FloatingHudController.ConfirmationOutcome
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stand-in for Android's PhoneNumberUtils, which unit tests cannot call: Moroccan national numbers only. */
val moroccanPlan: (String, String) -> String? = { raw, iso ->
    val national = raw.removePrefix("0")
    if (iso == "MA" && Regex("[5-8]\\d{8}").matches(national)) "+212$national" else null
}

/** Regression tests for the defects found in the 3.5.0 review. */
class ReliabilityFixesTest {

    @After
    fun tearDown() = SafetyGuard.clearUntrustedTaint()

    // ---- Confirmation by voice ----

    @Test
    fun negatedApprovalNeverSends() {
        for (phrase in listOf("don't send it", "Don’t send", "do not send", "wait, do not send", "ne l'envoie pas", "ماتسيفطش", "ما ترسلها")) {
            assertEquals(phrase, ConfirmationOutcome.CANCELLED, matchConfirmationSpeech(phrase))
        }
    }

    @Test
    fun unclearAnswerLeavesTheCardWaiting() {
        for (phrase in listOf("send it to Karim instead", "yes but change the text", "who is that")) {
            assertNull(phrase, matchConfirmationSpeech(phrase))
        }
        assertEquals(ConfirmationOutcome.APPROVED_VOICE, matchConfirmationSpeech("yes please, send it now"))
    }

    // ---- Phone numbers and contacts ----

    @Test
    fun foreignNumbersAreNeverGivenAMoroccanPrefix() {
        assertEquals("0612345678" to "", ContactResolver.normalizePhone("06 12 34 56 78", "FR", moroccanPlan))
        assertEquals("4155551234" to "", ContactResolver.normalizePhone("(415) 555-1234", "US", moroccanPlan))
        assertEquals("1234" to "", ContactResolver.normalizePhone("1234", "MA", moroccanPlan))
        assertEquals("+33612345678" to "33612345678", ContactResolver.normalizePhone("+33 6 12 34 56 78", "MA", moroccanPlan))
    }

    @Test
    fun contactNamesWithDigitsAreNotNumbers() {
        assertFalse(ContactResolver.looksLikeNumber("Ali 2"))
        assertTrue(ContactResolver.looksLikeNumber("+212 612-345678"))
    }

    @Test
    fun partOfAnotherNameIsNotAMatch() {
        assertTrue(ContactResolver.matchScore("Ali", "Khalid", "") < 75)
        assertTrue(ContactResolver.matchScore("علي", "خالد", "") < 75)
        assertEquals(90, ContactResolver.matchScore("Ali", "Ali Tazi", ""))
    }

    @Test
    fun ambiguousContactsAreNotPickedSilently() {
        fun contact(name: String, score: Int) = ResolvedContact(name, name, name, "", score, "contacts")
        val twoAlis = listOf(contact("Ali Tazi", 90), contact("Ali Alami", 90))
        assertNull(ContactResolver.choose(twoAlis).contact)
        assertEquals(2, ContactResolver.choose(twoAlis).candidates.size)
        assertEquals("Ali", ContactResolver.choose(listOf(contact("Ali", 100), contact("Ali Tazi", 90))).contact?.name)
        assertNull(ContactResolver.choose(listOf(contact("Somebody", 60))).contact)
        assertNull(ContactResolver.choose(emptyList()).contact)
    }

    @Test
    fun confirmationShowsTheResolvedPersonNotTheModelsWords() {
        val args = JSONObject().put("recipient", "mom").put("message", "hi").put(SafetyGuard.RESOLVED_SUMMARY, "Fatima (+33612345678)")
        val card = SafetyGuard.evaluateTool("whatsapp_send", args, TrustLevel.INTERACTIVE, "").summaryArabic
        assertTrue(card, card.contains("Fatima (+33612345678)") && !card.contains("mom"))
    }

    // ---- Submitting text ----

    @Test
    fun enterInAChatNeedsApprovalButSearchDoesNot() {
        fun submit(label: String, id: String, trust: TrustLevel = TrustLevel.INTERACTIVE) =
            SafetyGuard.evaluateSubmit(label, id, "com.example", trust).decision
        assertEquals(DecisionType.REQUIRE_CONFIRMATION, submit("Message", "com.whatsapp:id/entry"))
        assertEquals(DecisionType.REQUIRE_CONFIRMATION, submit("", ""))
        assertEquals(DecisionType.ALLOW, submit("Search YouTube", "x:id/search_edit_text"))
        assertEquals(DecisionType.ALLOW, submit("بحث", ""))
        assertEquals(DecisionType.ALLOW, submit("Message", "", TrustLevel.FULL_AUTHORITY))
        SafetyGuard.markUntrustedRead("notification")
        assertEquals(DecisionType.REQUIRE_CONFIRMATION, submit("Message", "", TrustLevel.FULL_AUTHORITY))
        assertEquals(DecisionType.ALLOW, submit("Search", "", TrustLevel.FULL_AUTHORITY))
    }

    @Test
    fun automationsAlwaysNeedTheOwner() {
        val args = JSONObject().put("prompt", "x")
        assertEquals(DecisionType.REQUIRE_CONFIRMATION, SafetyGuard.evaluateTool("create_automation", args, TrustLevel.FULL_AUTHORITY, "").decision)
        assertEquals(DecisionType.BLOCK, SafetyGuard.evaluateTool("create_automation", args, TrustLevel.READ_ONLY, "").decision)
    }

    @Test
    fun banksOutsideTheListAreStillPrivate() {
        for (pkg in listOf("net.bnpparibas.mescomptes.mabanque", "com.mybank.android", "es.bancosantander.apps")) {
            assertTrue(pkg, SafetyGuard.isPrivacyShieldedPackage(pkg))
        }
        assertFalse(SafetyGuard.isPrivacyShieldedPackage("com.whatsapp"))
    }

    // ---- Stop and keys ----

    @Test
    fun stopIsNotAToolCall() {
        assertTrue(InstantCommandRouter.isSpokenStop("Stop!"))
        assertNull(InstantCommandRouter.match("stop"))
    }

    @Test
    fun pastedKeyLosesCharactersThatAreIllegalInAHeader() {
        assertEquals("sk-abc_1", SecurePrefs.cleanApiKey(" \u200Fsk-abc\n_1\u00A0"))
    }

    // ---- REST history ----

    private fun ask(text: String) = JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
    private val image = JSONObject().put("type", "image")
    private fun anthropicStep(id: String) = listOf(
        JSONObject().put("role", "assistant").put("content", JSONArray().put(JSONObject().put("type", "tool_use").put("id", id))),
        JSONObject().put("role", "user").put(
            "content",
            JSONArray().put(JSONObject().put("type", "tool_result").put("tool_use_id", id).put("content", JSONArray().put(JSONObject(image.toString()))))
        )
    )
    private fun openAiStep(id: String) = listOf(
        JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(JSONObject().put("id", id))),
        JSONObject().put("role", "tool").put("tool_call_id", id).put("content", "{}"),
        ask(VisionHistory.SCREEN_UPDATE_TEXT)
    )

    /** Every tool result must follow its own call, and the history must open with something the user asked. */
    private fun assertValid(history: List<JSONObject>) {
        assertTrue(VisionHistory.isUserRequest(history.first()))
        val calls = HashSet<String>()
        for (m in history) {
            val parts = m.optJSONArray("content")
            m.optJSONArray("tool_calls")?.let { calls.add(it.getJSONObject(0).getString("id")) }
            if (m.optString("role") == "tool") assertTrue(m.getString("tool_call_id") in calls)
            for (i in 0 until (parts?.length() ?: 0)) {
                val p = parts!!.getJSONObject(i)
                if (p.optString("type") == "tool_use") calls.add(p.getString("id"))
                if (p.optString("type") == "tool_result") assertTrue(p.getString("tool_use_id") in calls)
            }
        }
    }

    @Test
    fun trimmingKeepsLongTasksAndNewTurnsValidInBothFormats() {
        for (step in listOf(::anthropicStep, ::openAiStep)) {
            val history = mutableListOf(ask("first"))
            repeat(12) { history.addAll(step("a$it")); VisionHistory.trim(history, 10); assertValid(history) }
            assertTrue(history.toString().contains("first"))
            history.add(ask("second"))
            history.addAll(step("b"))
            VisionHistory.trim(history, 10)
            assertValid(history)
            assertTrue(history.size <= 10 && history.toString().contains("second"))
        }
    }

    @Test
    fun screenshotsInsideToolResultsArePruned() {
        val history = mutableListOf(ask("go"))
        repeat(5) { history.addAll(anthropicStep("a$it")) }
        VisionHistory.trim(history, 40)
        assertEquals(2, Regex("\"type\":\"image\"").findAll(history.toString()).count())
        assertNotNull(history.last().getJSONArray("content").getJSONObject(0).getJSONArray("content").getJSONObject(0).takeIf { it.getString("type") == "image" })
    }

    @Test
    fun cancelledTurnLeavesNoUnansweredCall() {
        val answered = (listOf(ask("go")) + anthropicStep("a")).toMutableList()
        VisionHistory.dropUnansweredCalls(answered)
        assertEquals(3, answered.size)
        val cancelled = (listOf(ask("go")) + openAiStep("a") + openAiStep("b").take(1)).toMutableList()
        VisionHistory.dropUnansweredCalls(cancelled)
        assertEquals(4, cancelled.size)
        assertValid(cancelled)
    }

    private fun field(id: Int, text: String, focused: Boolean = false, password: Boolean = false, hint: String = "") =
        com.skypilot.agent.accessibility.UiElement(
            id = id, text = text, contentDesc = "", hint = hint, className = "EditText", viewId = "", boundsPx = android.graphics.Rect(),
            normCenterX = 0, normCenterY = 0, normLeft = 0, normTop = 0, normRight = 0, normBottom = 0,
            clickable = true, editable = true, scrollable = false, checked = null, focused = focused, isPassword = password
        )

    private fun screenOf(vararg fields: com.skypilot.agent.accessibility.UiElement) =
        com.skypilot.agent.accessibility.ScreenSnapshot(1L, "app", 1080, 2340, fields.toList(), structuralHash = 0)

    @Test
    fun `old input in a field is reported, passwords and hints never are`() {
        assertEquals("5+", screenOf(field(1, "5+")).typedInput())
        assertEquals("b", screenOf(field(1, "a"), field(2, "b", focused = true)).typedInput())
        assertEquals(null, screenOf(field(1, "a"), field(2, "b")).typedInput())
        assertEquals(null, screenOf(field(1, "secret", focused = true, password = true)).typedInput())
        assertEquals(null, screenOf(field(1, "Search", hint = "Search")).typedInput())
        assertEquals(null, screenOf(field(1, "")).typedInput())
    }

    @Test
    fun `an icon without a name is marked, a calculator key is not`() {
        fun icon(text: String, viewId: String = "") = field(1, text).copy(editable = false, viewId = viewId)
        val clip = String(Character.toChars(0xF0066)) // Material Community Icons draw a paper clip with this private character
        assertTrue(icon(clip).isUnnamedIcon())
        assertTrue(icon("").isUnnamedIcon())
        assertTrue(icon(clip).toCompactJson().getBoolean("unnamed_icon"))
        listOf(icon("+"), icon("Send"), icon("😀"), icon("", viewId = "app:id/send"), icon("$clip Compose"), field(1, "")).forEach { assertFalse(it.isUnnamedIcon()) }
    }

    @Test
    fun `results of a batch are sent together and only the newest picture is kept`() {
        val batch = com.skypilot.agent.live.ToolResultBatch()
        fun done(id: String, picture: Boolean = true) = com.skypilot.agent.live.ToolCallOutcome(
            callId = id, name = "tap_text", resultJson = JSONObject().put("screenshot_attached", picture),
            inlineJpegBytes = if (picture) byteArrayOf(1) else null
        )
        repeat(3) { batch.received() }
        assertTrue(batch.finished(done("a")).isEmpty())
        assertTrue(batch.finished(done("b")).isEmpty())
        val sent = batch.finished(done("c"))
        assertEquals(listOf("a", "b", "c"), sent.map { it.callId })
        assertEquals(listOf(false, false, true), sent.map { it.inlineJpegBytes != null })
        assertFalse(sent[0].resultJson.getBoolean("screenshot_attached"))

        batch.received()
        assertEquals(listOf("d"), batch.finished(done("d", picture = false)).map { it.callId })
    }

    @Test
    fun `a screen with only system bars is reported as unreadable`() {
        val backButton = field(1, "Back").copy(normTop = 950, normBottom = 995)
        assertTrue(screenOf(backButton).controlsUnreadable())
        assertFalse(screenOf(backButton, field(2, "Display").copy(normTop = 300, normBottom = 350)).controlsUnreadable())
    }

    @Test
    fun `controls under the keyboard are not offered, the navigation bar is`() {
        // android.graphics.Rect is a stub in unit tests, so its fields are set directly.
        val keyboard = android.graphics.Rect().apply { top = 1400; bottom = 2340 }
        val above = field(1, "Search").copy(normCenterY = 500)
        val under = field(2, "Hidden").copy(normCenterY = 800)
        val back = field(3, "Back").copy(normCenterY = 975)
        assertEquals(listOf(1, 3), screenOf(above, under, back).withoutCovered(keyboard).elements.map { it.id })
    }

    @Test
    fun `a mission counts as done only with a report or a verified last step`() {
        val m = com.skypilot.agent.live.MissionOutcome
        assertEquals(m.DONE, m.decide(m.DONE, reportedDone = true, lastStepVerified = false))
        assertEquals(m.NOT_DONE, m.decide(m.DONE, reportedDone = false, lastStepVerified = true))
        assertEquals(m.UNSURE, m.decide(m.DONE, reportedDone = null, lastStepVerified = false))
        assertEquals(m.STOPPED, m.decide(m.STOPPED, reportedDone = true, lastStepVerified = true))
    }

    @Test
    fun `words typed into a search field never win against the result with the same name`() {
        val field = UiTreeExtractor.labelMatchScore("my mom", "My Mom") + UiTreeExtractor.matchBonus(editable = true, clickable = true, namedByItself = false)
        val row = UiTreeExtractor.labelMatchScore("My Mom, Photo", "My Mom") + UiTreeExtractor.matchBonus(editable = false, clickable = true, namedByItself = true)
        assertTrue(row > field)
        val named = UiTreeExtractor.labelMatchScore("Search", "Search") + UiTreeExtractor.matchBonus(editable = true, clickable = true, namedByItself = true)
        assertTrue("a field can still be found by its own name", named > 100)
    }
}
