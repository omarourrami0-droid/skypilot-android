package com.skypilot.agent

import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.FileContents
import com.skypilot.agent.control.LocalTime
import com.skypilot.agent.control.PageText
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.live.Advisor
import com.skypilot.agent.live.HelperModels
import com.skypilot.agent.live.TaskDriver
import com.skypilot.agent.live.TaskDriver.Reply
import com.skypilot.agent.live.ToolDefinitions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Gaps found by comparing recorded runs with those of other phone agents. */
class LearnedFromLeadersTest {
    @After
    fun offerEverythingAgain() {
        ToolDefinitions.unavailable = emptySet()
    }

    @Test
    fun `a scrolled page is put together once, with its title and bottom bar`() {
        val page = PageText()
        assertTrue(page.add(listOf("Cart", "Tea 3", "Cup 5", "Pay")))
        assertTrue(page.add(listOf("Cart", "Cup 5", "Lamp 9", "Pay")))
        assertFalse(page.add(listOf("Cart", "Cup 5", "Lamp 9", "Pay")))
        assertEquals("Cart\nTea 3\nCup 5\nLamp 9\nPay", page.text(1000))
        assertEquals("Cart", page.text(4))
    }

    @Test
    fun `equal rows on different pages stay separate rows`() {
        val page = PageText()
        page.add(listOf("Coffee 4", "Coffee 4", "Bread 2"))
        page.add(listOf("Bread 2", "Coffee 4", "Milk 1"))
        assertEquals(listOf("Coffee 4", "Coffee 4", "Bread 2", "Coffee 4", "Milk 1"), page.text(1000).lines())
    }

    @Test
    fun `a chat built upside down is read in the right order`() {
        val page = PageText()
        page.add(listOf("Team", "Tuesday", "Wednesday", "Message"))
        assertTrue(page.add(listOf("Team", "Sunday", "Monday", "Tuesday", "Message")))
        assertTrue(page.add(listOf("Team", "Friday", "Saturday", "Message")))
        assertEquals(listOf("Team", "Friday", "Saturday", "Sunday", "Monday", "Tuesday", "Wednesday", "Message"), page.text(1000).lines())
    }

    @Test
    fun `all of them means counting them`() {
        val d = driver("Follow everyone: open the list and follow all people on it")
        d.onAction("tap", true)
        assertTrue((d.onReport(true, hasJudge = true) as Reply.NotYet).instruction.contains("count how many"))
        assertEquals("asked once, then it is the judge's turn", Reply.Accepted, d.onReport(true, hasJudge = true))
        val counted = driver("احذف جميع الرسائل القديمة").apply { onAction("tap", true) }
        assertEquals(Reply.Accepted, counted.onReport(true, hasJudge = true, items = "3 of 3: a, b, c"))
        val half = driver("Save every picture of the post").apply { onAction("tap", true) }
        assertTrue(half.onReport(true, hasJudge = true, items = "1 of 3") is Reply.NotYet)
        listOf("Set an alarm for every day at 7", "Turn it off all night", "فيقني كل يوم مع السبعة").forEach {
            assertEquals(it, Reply.Accepted, driver(it).apply { onAction("set", true); onAction("tap", true) }.onReport(true, hasJudge = true))
        }
    }

    @Test
    fun `nothing found is looked at twice, a question with if is not`() {
        val d = driver("Like the posts about dogs").apply { onAction("tap", true) }
        assertTrue(d.onReport(true, hasJudge = true, nothingFound = true) is Reply.NotYet)
        assertTrue("nothing was done since", d.onReport(true, hasJudge = true, nothingFound = true) is Reply.NotYet)
        d.onAction("tap", true)
        assertEquals(Reply.Accepted, d.onReport(true, hasJudge = true, nothingFound = true))
        assertEquals(Reply.Accepted, driver("Check if Anna wrote to me").apply { onAction("tap", true) }.onReport(true, hasJudge = true, nothingFound = true))
    }

    @Test
    fun `talking after a report was sent back does not make it done`() {
        val d = driver("Save all pictures of the post").apply { onAction("tap", true) }
        assertFalse(d.claimedDone)
        assertTrue(d.onReport(true, hasJudge = true) is Reply.NotYet)
        assertTrue(d.claimedDone)
        assertTrue(d.onIdle("I have saved the picture.") is TaskDriver.Next.GoOn)
        d.onAction("tap", true)
        assertEquals(TaskDriver.Next.CheckScreen, d.onIdle("I have saved the pictures."))
    }

    @Test
    fun `a task opened again is looked at before anything is touched`() {
        val d = driver("Keep the last three and unfollow the rest").apply { onAction("tap", true) }
        d.onReport(true, hasJudge = true)
        assertNotNull(d.overrule("the header still says 11"))
        assertTrue(d.reopened)
        assertNull("looking is always allowed", d.refusal("see_screen", 0L))
        assertTrue(d.refusal("tap_sequence", 0L)!!.contains("look first"))
        assertNull("said once", d.refusal("tap", 0L))
        val looked = driver("Keep the last three and unfollow the rest").apply { onAction("tap", true); onReport(true, hasJudge = true); overrule("x"); onAction("see_screen", false) }
        assertNull(looked.refusal("tap", 0L))
    }

    @Test
    fun `a free model that has used up its day is not asked again and again`() {
        HelperModels.reset()
        val first = HelperModels.ORDER.first()
        val perDay = """{"error":{"details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier","quotaValue":"20"}]}]}}"""
        assertEquals("GenerateRequestsPerDayPerProjectPerModel-FreeTier 20", HelperModels.reason(perDay))
        HelperModels.failed(first, 429, perDay, now = 0L)
        assertFalse(HelperModels.isRested(first, now = 3_600_000L))
        assertEquals(HelperModels.ORDER.drop(1), HelperModels.rested(now = 3_600_000L))
        assertTrue(HelperModels.isRested(first, now = 4 * 3_600_000L))
        HelperModels.failed(HelperModels.ORDER[1], 503, "", now = 0L)
        assertTrue(HelperModels.isRested(HelperModels.ORDER[1], now = 60_000L))
        HelperModels.failed(HelperModels.ORDER[2], 400, "", now = 0L)
        assertTrue("a refused request says nothing about the model", HelperModels.isRested(HelperModels.ORDER[2], now = 1L))
        HelperModels.reset()
    }

    @Test
    fun `an answer or an apology in passing is no report`() {
        val counting = driver("How many days did I book?").apply { onAction("tap", true) }
        assertTrue((counting.onIdle("You booked two days.") as TaskDriver.Next.GoOn).message.contains("report_result"))
        assertEquals("asked once", TaskDriver.Next.CheckScreen, counting.onIdle("You booked two days."))
        val stuck = driver("Send Anna the file").apply { onAction("tap", true) }
        assertTrue((stuck.onIdle("I'm sorry, I am unable to open the file.") as TaskDriver.Next.GoOn).message.contains("Do not give up"))
        assertTrue(stuck.onIdle("ما قدرتش نفتح الملف.") is TaskDriver.Next.GoOn)
        assertEquals("twice at most", TaskDriver.Next.CheckScreen, stuck.onIdle("I could not do it."))
        assertEquals(TaskDriver.Next.CheckScreen, driver("Send Anna the file").apply { onAction("tap", true) }.onIdle("The file is on its way."))
    }

    @Test
    fun `an answer read from a file alone is checked too`() {
        val d = driver("How many lines does the file have?")
        assertFalse(d.mayRecount())
        d.onAction("read_file", false, "a.txt")
        assertTrue(d.mayRecount())
        assertTrue(d.allSteps.contains("read_file(a.txt)"))
    }

    @Test
    fun `times are given as people write them`() {
        val zone = ZoneId.of("Europe/Paris")
        val at = LocalTime.parse("2026-03-31 14:30", zone)!!
        assertEquals("Tuesday 31 March 2026 14:30", LocalTime.readable(at, zone))
        assertEquals(at, LocalTime.parse("2026-3-31T14:30:00", zone))
        assertEquals("Tuesday 31 March 2026 09:00", LocalTime.readable(LocalTime.parse("2026-03-31", zone)!!, zone))
        listOf("", "tomorrow", "2026-02-30 10:00", "2026-03-31 25:00", "1774960200000").forEach { assertNull(it, LocalTime.parse(it, zone)) }
    }

    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test
    fun `lines are counted exactly`() {
        assertEquals(3, FileContents.read("a.txt", "", "one\ntwo\nthree".toByteArray()).lines)
        assertEquals(3, FileContents.read("a.txt", "", "one\r\ntwo\r\nthree\r\n".toByteArray()).lines)
        assertEquals(4, FileContents.read("a.csv", "", "1\n\n\n4".toByteArray()).lines)
        assertEquals(0, FileContents.read("a.txt", "", ByteArray(0)).lines)
        val long = FileContents.read("a.log", "", "x\n".repeat(20_000).toByteArray())
        assertEquals(20_000, long.lines)
        assertTrue(long.note.startsWith("Only the first"))
    }

    @Test
    fun `an archive lists its files and opens one of them`() {
        val bytes = zip("docs/a.txt" to "1\n2\n3\n", "b.pdf" to "%PDF")
        assertEquals("docs/a.txt\nb.pdf", FileContents.read("x.zip", "", bytes).text)
        assertEquals(3, FileContents.read("x.zip", "", bytes, inside = "a.txt").lines)
        assertTrue(FileContents.read("x.zip", "", bytes, inside = "c.txt").note.contains("docs/a.txt"))
        assertNull(FileContents.read("x.zip", "", "not a zip".toByteArray()).text)
        assertEquals("Hello & bye\nSecond", FileContents.read("l.docx", "", zip("word/document.xml" to "<w:p><w:t>Hello &amp; bye</w:t></w:p><w:p><w:t>Second</w:t></w:p>")).text!!.trim())
        assertNull("a PDF needs a model", FileContents.read("b.pdf", "application/pdf", "%PDF".toByteArray()).text)
    }

    private fun driver(request: String = "Follow everyone on the list") = TaskDriver().apply { onRequest(request) }

    @Test
    fun `reporting again without trying anything is no other way`() {
        val d = driver()
        d.onAction("tap", true)
        assertTrue(d.onReport(false) is Reply.NotYet)
        assertTrue((d.onReport(false) as Reply.NotYet).instruction.contains("without trying"))
        d.onAction("scroll", true)
        assertTrue((d.onReport(false) as Reply.NotYet).instruction.contains("Do not give up"))
        var rounds = 0
        while (d.onReport(false) is Reply.NotYet) assertTrue("it has to end", rounds++ < 6)
    }

    @Test
    fun `the judge is told what was touched, and may not have finished work undone`() {
        val d = driver()
        d.onAction("tap_text", true, "Follow")
        assertTrue(d.lastSteps.contains("tap_text(Follow)"))
        d.onReport(true, hasJudge = true)
        assertTrue(d.overrule("Anna is not followed")!!.contains("Never undo"))
    }

    @Test
    fun `a silent model is asked twice at most, and the task is repeated now and then`() {
        val d = driver("Book the table")
        assertNull(d.afterSilence())
        repeat(7) { d.onAction("tap", true) }
        assertNull(d.reminder())
        d.onAction("tap", true)
        assertEquals("Book the table", d.reminder())
        assertNotNull(d.afterSilence())
        assertNotNull(d.afterSilence())
        assertNull(d.afterSilence())
    }

    @Test
    fun `the advisor is asked at set points and not without end`() {
        val d = driver()
        assertFalse(d.mayAskAdvice())
        var checkUps = 0
        repeat(40) { d.onAction("tap", true); if (d.isCheckUp()) checkUps++; assertFalse("once per point", d.isCheckUp()) }
        assertEquals(3, checkUps)
        assertEquals(5, (1..20).count { d.mayAskAdvice() })
        assertTrue(Advisor.worthPlanning("Find Anna's last mail and send its attachment to Bob."))
        assertFalse(Advisor.worthPlanning("Open the calculator"))
        assertEquals("END: sent", Advisor.parse("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"hm"},{"text":"**END**: sent\n"}]}}]}"""))
    }

    @Test
    fun `tools the phone cannot run are not offered`() {
        ToolDefinitions.unavailable = setOf("run_shell", "whatsapp_send")
        val offered = ToolDefinitions.toOpenAiRealtimeToolsJson()
        assertEquals(ToolDefinitions.allTools.size - 2, offered.length())
        assertFalse(offered.toString().contains("\"run_shell\""))
    }

    @Test
    fun `opening an empty post is not publishing it`() {
        fun asks(label: String) = SafetyGuard.evaluateTapTarget(label, "", "com.example.social", TrustLevel.INTERACTIVE).decision == SafetyGuard.DecisionType.REQUIRE_CONFIRMATION
        assertFalse(asks("New post"))
        assertFalse(asks("منشور جديد"))
        listOf("Post", "Publish", "Send post", "New post and publish", "Delete post", "نشر وارسال").forEach { assertTrue(it, asks(it)) }
    }
}
