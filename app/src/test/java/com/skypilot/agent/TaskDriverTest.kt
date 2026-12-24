package com.skypilot.agent

import com.skypilot.agent.service.SkyPilotForegroundService
import com.skypilot.agent.accessibility.TypedText
import com.skypilot.agent.accessibility.TypedText.Match
import com.skypilot.agent.live.TaskDriver
import com.skypilot.agent.live.TaskDriver.Next
import com.skypilot.agent.live.TaskDriver.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskDriverTest {
    private var clock = 100_000L

    private fun task(actions: Int, words: String = "write Salam to myself on WhatsApp") = TaskDriver { clock }.apply {
        onRequest(words)
        repeat(actions) { onAction("tap", changedScreen = true) }
    }

    @Test
    fun `a silent stop after one step sends the model back to work, but only twice in a row`() {
        val d = task(1)
        assertTrue((d.onIdle("") as Next.GoOn).message.contains("write Salam to myself on WhatsApp"))
        assertTrue(d.onIdle("") is Next.GoOn)
        assertEquals(Next.Stop, d.onIdle(""))
    }

    @Test
    fun `a no from the owner is final and nobody looks for another way around it`() {
        val d = task(4, "delete the photo")
        d.onDeclined()
        assertEquals(Next.Stop, d.onIdle("I will try something else."))
        assertEquals(Reply.Accepted, d.onReport(false))
        // It holds for this task only.
        d.onRequest("open the gallery")
        d.onAction("open_app", changedScreen = true)
        assertTrue(d.onReport(false) is Reply.NotYet)
    }

    @Test
    fun `a finished task is accepted at the first report when there is a judge`() {
        val d = task(6)
        assertEquals(Reply.Accepted, d.onReport(true, hasJudge = true))
        assertFalse(d.unfinished)
        assertEquals(Next.Stop, d.onIdle("Amy Winehouse is playing."))
    }

    @Test
    fun `without a judge there is exactly one self-check, even if the model acts in between`() {
        val d = task(6)
        assertTrue(d.onReport(true) is Reply.NotYet)
        d.onAction("tap", changedScreen = true)
        assertEquals(Reply.Accepted, d.onReport(true))
    }

    @Test
    fun `after the end the phone may not be touched until the user speaks`() {
        val d = task(3)
        assertNull(d.refusal("tap", userSpokeAtMs = 0))
        d.onReport(true, hasJudge = true)
        clock += 500
        assertNotNull(d.refusal("tap", userSpokeAtMs = 0))
        assertNotNull("not only screen touches", d.refusal("make_call", userSpokeAtMs = 0))
        assertNull(d.refusal("see_screen", userSpokeAtMs = 0))
        assertNull("words not transcribed yet", d.refusal("tap", userSpokeAtMs = clock))
        val noise = clock
        clock += 20 * 60_000L
        assertNotNull("the lock does not run out", d.refusal("tap", userSpokeAtMs = noise))
        d.onRequest("now open the camera")
        assertNull(d.refusal("open_app", userSpokeAtMs = 0))
    }

    @Test
    fun `a task that never ends runs into its budget and can only report`() {
        val d = task(29)
        assertNull(d.budgetHint())
        d.onAction("tap", true)
        assertTrue(d.budgetHint()!!.contains("30 of at most 60"))
        assertNull("said once", d.budgetHint())
        repeat(30) { d.onAction("tap", true) }
        assertNotNull(d.refusal("tap", userSpokeAtMs = 0))
        assertNull(d.refusal("report_result", userSpokeAtMs = 0))
        d.onRequest("continue")
        assertNull(d.refusal("tap", userSpokeAtMs = 0))
    }

    @Test
    fun `a used up daily allowance is recognised and its waiting time read`() {
        val msg = "Rate limit exceeded for model gemini-live-1 (limit: 20 requests per day on Free Tier). Please retry in 10h21m20s or upgrade"
        assertTrue(SkyPilotForegroundService.isDailyLimit(msg))
        assertEquals((10 * 3600 + 21 * 60 + 20) * 1000L, SkyPilotForegroundService.waitFromMessage(msg))
        assertEquals("10:21", SkyPilotForegroundService.hoursAndMinutes(SkyPilotForegroundService.waitFromMessage(msg)))
        assertFalse(SkyPilotForegroundService.isDailyLimit("Rate limit exceeded: 5 requests per minute. Please retry in 12s"))
    }

    @Test
    fun `the judge may object twice, never with the same words, and then the task ends`() {
        val d = task(3)
        d.onReport(true, hasJudge = true)
        assertTrue(d.overrule("The message is not sent.")!!.contains("not sent"))
        assertTrue(d.unfinished)
        d.onReport(true, hasJudge = true)
        assertNull(d.overrule("the message is not sent."))
        val e = task(3)
        assertNotNull(e.overrule("a"))
        assertNotNull(e.overrule("b"))
        assertNull(e.overrule("c"))
    }

    @Test
    fun `a statement at the end of a turn is checked on the screen instead of starting more work`() {
        assertEquals(Next.CheckScreen, task(3).onIdle("I paused the video for you."))
        assertEquals(Next.CheckScreen, task(1).onIdle("Outlook is open."))
    }

    @Test
    fun `plain answers and questions to the user end the turn`() {
        assertEquals(Next.Stop, TaskDriver().apply { onRequest("what time is it") }.onIdle("It is nine."))
        assertEquals(Next.Stop, task(3).onIdle("Which Sara do you mean?"))
        assertEquals(Next.Stop, task(3).onIdle("أي سارة تقصد؟"))
        assertTrue(task(2).onIdle("Shall I continue?") is Next.GoOn)
        assertTrue(task(2).onIdle("هل أكمل؟") is Next.GoOn)
    }

    @Test
    fun `a promise without any action gets one reminder`() {
        val d = TaskDriver().apply { onRequest("open Outlook") }
        assertTrue(d.onIdle("Sure, I'll open Outlook.") is Next.GoOn)
        assertEquals(Next.Stop, d.onIdle("I will open it."))
        assertEquals(Next.Stop, TaskDriver().apply { onRequest("hello") }.onIdle("Hello! How are you?"))
    }

    @Test
    fun `reading tools do not count as a task`() {
        val d = TaskDriver().apply { onRequest("read my notifications"); onAction("read_notifications", false) }
        assertEquals(Next.Stop, d.onIdle("You have two messages."))
    }

    @Test
    fun `giving up needs two other routes first`() {
        val d = task(2)
        assertTrue(d.onReport(false) is Reply.NotYet)
        d.onAction("scroll", true)
        assertTrue(d.onReport(false) is Reply.NotYet)
        d.onAction("press_key", true)
        assertEquals(Reply.Accepted, d.onReport(false))
    }

    @Test
    fun `text still waiting in its field blocks a done report, but not for ever`() {
        val d = task(3)
        assertTrue(d.onReport(true, blocker = "The text was not sent.", hasJudge = true) is Reply.NotYet)
        assertTrue(d.onReport(true, blocker = "The text was not sent.", hasJudge = true) is Reply.NotYet)
        assertEquals(Reply.Accepted, d.onReport(true, blocker = "The text was not sent.", hasJudge = true))
    }

    @Test
    fun `continue brings the previous task back, a new command replaces it`() {
        for (words in listOf("كمل.", "كمل", "continue", "دير ما درتيش باقي ما درتيش turn on.", "you didn't finish", "Termine")) {
            val d = task(3)
            d.onReport(true, hasJudge = true)
            assertTrue(words, d.onRequest(words))
            assertEquals("write Salam to myself on WhatsApp", d.title)
            assertTrue(words, d.onIdle("") is Next.GoOn)
        }
        val d = task(3, "play Amy Winehouse")
        d.onRequest("open the gallery")
        assertEquals("open the gallery", d.title)
        assertTrue("the judge knows the earlier words", d.forJudge.contains("play Amy Winehouse"))
    }

    @Test
    fun `stop drops the task`() {
        val d = task(2).apply { drop() }
        assertEquals(Next.Stop, d.onIdle(""))
        assertNull(d.onReconnected())
        assertFalse(d.onRequest("continue"))
    }

    @Test
    fun `every task ends after a bounded number of rounds, whatever the model and the judge do`() {
        val d = task(6)
        var rounds = 0
        while (true) {
            assertTrue("still running after $rounds rounds", ++rounds < 12)
            if (d.onReport(true, blocker = "x", hasJudge = true) is Reply.Accepted && d.overrule("missing $rounds") == null) break
            d.onAction("tap", changedScreen = true)
        }
    }

    @Test
    fun `typed text must match exactly, without a placeholder in front`() {
        assertEquals(Match.EXACT, TypedText.compare("Salam", "Salam"))
        assertEquals(Match.EXACT, TypedText.compare("\u200fسلام ", "سلام"))
        assertEquals(Match.EXTRA, TypedText.compare("MessageSalam", "Salam"))
        assertEquals(Match.REFORMATTED, TypedText.compare("06 12 34 56", "06123456"))
        assertEquals(Match.DIFFERENT, TypedText.compare("Message", "Salam"))
        assertTrue(TypedText.looksLikePlaceholder("Message"))
        assertTrue(TypedText.looksLikePlaceholder("رسالة"))
        assertFalse(TypedText.looksLikePlaceholder("Message from Sara"))
    }

    @Test
    fun `the judge picks the newest flash model and reads its verdict`() {
        fun m(name: String, method: String = "generateContent") = """{"name":"models/$name","supportedGenerationMethods":["$method"]}"""
        val models = listOf(m("gemini-2.5-flash"), m("gemini-3.8-flash"), m("gemini-3.8-flash-lite"), m("gemini-9.0-flash", "bidiGenerateContent"), m("gemini-3.9-flash-image"))
        assertEquals("gemini-3.8-flash-lite", com.skypilot.agent.live.ResultJudge.pickFlash("""{"models":[${models.joinToString()}]}"""))
        val answer = """{"candidates":[{"content":{"parts":[{"text":"{\"done\":false,\"missing\":\"not sent\"}"}]}}]}"""
        assertEquals(com.skypilot.agent.live.ResultJudge.Verdict(false, "not sent"), com.skypilot.agent.live.ResultJudge.parse(answer))
    }

    @Test
    fun `the wheel of a time picker shows what was typed`() {
        assertEquals(Match.EXACT, TypedText.compare("16, Minute", "16"))
        assertEquals(Match.EXACT, TypedText.compare("05 seconds", "5"))
        assertEquals(Match.EXACT, TypedText.compare("00, Hour", "0"))
        assertEquals(Match.EXACT, TypedText.compare("35، ثانية", "35"))
        assertEquals("another number is not what was typed", Match.DIFFERENT, TypedText.compare("01, Minute", "16"))
        assertEquals("other words were there before", Match.EXTRA, TypedText.compare("16 apples", "16"))
    }
}
