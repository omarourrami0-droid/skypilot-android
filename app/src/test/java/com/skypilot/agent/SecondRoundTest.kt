package com.skypilot.agent

import android.graphics.Rect
import com.skypilot.agent.accessibility.LiveTarget
import com.skypilot.agent.accessibility.TypedText
import com.skypilot.agent.accessibility.UiElement
import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.DocumentAnalyzer
import com.skypilot.agent.control.LoopDetector
import com.skypilot.agent.control.PhoneToolExecutor
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.live.AnswerChecker
import com.skypilot.agent.live.ResultJudge
import com.skypilot.agent.live.TaskDriver
import com.skypilot.agent.live.TaskDriver.Reply
import com.skypilot.agent.live.ToolDefinitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Found in the recordings of the second full benchmark run: touches by old numbers, finished work done twice, answers known to be wrong. */
class SecondRoundTest {
    private fun el(
        id: Int, label: String, x: Int = 500, y: Int, viewId: String = "", cls: String = "android.widget.Button",
        half: Int = 20, editable: Boolean = false, clickable: Boolean = true, hint: String = "", score: Int = 100, inList: Boolean = false
    ) = UiElement(
        id = id, text = label, contentDesc = "", hint = hint, className = cls, viewId = viewId, boundsPx = Rect(), normCenterX = x, normCenterY = y,
        normLeft = x - half, normTop = y - half, normRight = x + half, normBottom = y + half, clickable = clickable, editable = editable,
        scrollable = false, checked = null, focused = false, isPassword = false
    ).also { it.matchScore = score; it.inList = inList }

    @Test
    fun `an old number is only touched where the same control still is`() {
        val save = el(4, "Save", x = 940, y = 60)
        val editor = listOf(save, el(1, "Title", y = 200))
        val menu = el(2, "More options", x = 940, y = 60)
        assertNull("the editor has closed, a menu lies there now", LiveTarget.pick(editor, listOf(menu, el(9, "December", y = 200)), save))
        val moved = el(7, "Save", x = 940, y = 300)
        assertSame("it has only moved", moved, LiveTarget.pick(editor, listOf(menu, moved), save))
        val near = el(5, "Save", x = 945, y = 66)
        assertSame(near, LiveTarget.pick(editor, listOf(moved, near), save))
    }

    @Test
    fun `the follow button that is left belongs to somebody else`() {
        val anna = el(1, "Follow", y = 200)
        val ben = el(2, "Follow", y = 400)
        val after = listOf(el(1, "Following", y = 200), el(2, "Follow", y = 400))
        assertNull(LiveTarget.pick(listOf(anna, ben), after, anna))
        assertEquals(400, LiveTarget.pick(listOf(anna, ben), after, ben)!!.normCenterY)
    }

    @Test
    fun `a field is known by its hint, not by what is written in it`() {
        val empty = el(1, "", y = 200, editable = true, hint = "Name", cls = "EditText")
        val phone = el(2, "", y = 300, editable = true, hint = "Phone", cls = "EditText")
        val filled = listOf(el(1, "Anna", y = 120, editable = true, hint = "Name", cls = "EditText"), el(2, "", y = 220, editable = true, hint = "Phone", cls = "EditText"))
        assertEquals("Anna", LiveTarget.pick(listOf(empty, phone), filled, empty)!!.text)
        assertEquals("Phone", LiveTarget.pick(listOf(empty, phone), filled, phone)!!.hint)
    }

    @Test
    fun `icons without a name are only the same at the same place`() {
        val icon = el(1, "", x = 800, y = 900)
        assertTrue(icon.isUnnamedIcon())
        assertNull(LiveTarget.pick(listOf(icon), listOf(el(3, "", x = 500, y = 900)), icon))
        assertNotNull(LiveTarget.pick(listOf(icon), listOf(el(3, "", x = 803, y = 902)), icon))
    }

    @Test
    fun `occurrences are counted from the top, the list before the toolbar, a button and its words as one`() {
        val toolbar = el(1, "More options", x = 950, y = 60)
        val third = el(2, "More options", x = 950, y = 800, inList = true)
        val first = el(3, "More options", x = 950, y = 200, inList = true)
        val words = el(4, "More options", x = 950, y = 200, half = 8, clickable = false, inList = true)
        val second = el(5, "More options", x = 950, y = 500, inList = true)
        val other = el(6, "No more options today", y = 300, score = 58, inList = true)
        val order = LiveTarget.inReadingOrder(listOf(toolbar, third, words, first, second, other))
        assertEquals(listOf(200, 500, 800, 60), order.map { it.normCenterY })
        assertTrue(order.first().clickable)
        assertNull("the fifth of four does not exist", order.getOrNull(4))
        assertTrue(LiveTarget.inReadingOrder(emptyList()).isEmpty())
        val heading = el(1, "Sign in", y = 200, clickable = false, inList = true)
        val button = el(2, "Sign in", y = 600, inList = true)
        val both = LiveTarget.inReadingOrder(listOf(button, heading))
        assertEquals(listOf(200, 600), both.map { it.normCenterY })
        assertSame("0 is often only filled in for 'the one'", button, LiveTarget.number(0, both))
        assertSame(button, LiveTarget.number(1, both))
        assertNull(LiveTarget.number(2, both))
    }

    @Test
    fun `what is selected is told, what is not costs nothing`() {
        val star = el(1, "Favorite", y = 300).copy(selected = true)
        assertTrue(star.toJson().toString().contains("\"selected\":true"))
        assertTrue(star.toCompactJson().toString().contains("\"selected\":true"))
        assertFalse(el(1, "Favorite", y = 300).toJson().toString().contains("selected"))
        assertTrue(el(1, "Send", y = 300).copy(disabled = true).toJson().toString().contains("\"disabled\":true"))
        assertEquals(true, LiveTarget.sameControl(el(9, "Favorite", y = 300), listOf(star))!!.selected)
    }

    private fun driver(request: String) = TaskDriver { 1_000L }.apply { onRequest(request) }

    @Test
    fun `reported work is opened again once at most, a task that just stopped twice`() {
        val d = driver("Send the mail to Anna").apply { onAction("tap", true); onAction("tap", true) }
        assertEquals(Reply.Accepted, d.onReport(true, hasJudge = true))
        assertNotNull(d.overrule("the picture is not saved", afterReport = true))
        d.onAction("tap", true)
        assertEquals(Reply.Accepted, d.onReport(true, hasJudge = true))
        assertNull(d.overrule("something else", afterReport = true))
        assertNull("nor when it then stops without a report", d.overrule("something else again"))
        assertTrue(d.wasReopened)
        val stopped = driver("Unfollow the others").apply { onAction("tap", true) }
        assertNotNull(stopped.overrule("two are left"))
        assertNotNull(stopped.overrule("one is left"))
        assertNull(stopped.overrule("none is left"))
    }

    @Test
    fun `what has gone out is named when a task is opened again`() {
        val d = driver("Text Ben and add the meeting").apply {
            onAction("send_sms", true, "to Ben")
            onAction("calendar_add", true, "Meeting in the editor, not saved yet")
            onAction("whatsapp_send", true, "to Carl, only written, not sent yet")
            onAction("tap", true, "Save")
        }
        val said = d.overrule("the calendar shows December", afterReport = true)!!
        assertTrue(said, said.contains("Already done, whatever this screen shows: send_sms(to Ben)"))
        assertFalse(said.contains("Meeting") || said.contains("Carl"))
    }

    @Test
    fun `an honest need for a login is accepted after one other look`() {
        val d = driver("Export the list of accounts I follow").apply { onAction("open_url", true) }
        val first = d.onReport(false, atLogin = true)
        assertTrue((first as Reply.NotYet).instruction.contains("inside the app itself"))
        assertEquals("nothing has to be touched on a login page to say so again", Reply.Accepted, d.onReport(false, atLogin = true))
        val elsewhere = driver("Export the list of accounts I follow").apply { onAction("open_url", true) }
        assertTrue(elsewhere.onReport(false) is Reply.NotYet)
        elsewhere.onAction("tap", true)
        assertTrue(elsewhere.onReport(false) is Reply.NotYet)
    }

    @Test
    fun `a number two counts agreed on stays known after the last recount`() {
        val d = driver("How much is the total of the cart?").apply { onAction("tap", true) }
        d.recounted("16022", 13186.0 to "8999; 2888; 1299")
        assertNull(d.contradictsCount("13186"))
        d.onAction("scroll", true)
        d.recounted("13156", null)
        assertNull("an objection without a number does not wipe it out", d.contradictsCount("13186"))
        assertTrue(d.contradictsCount("13156")!!.contains("13186"))
        assertNull("said once, then the assistant decides", d.contradictsCount("13156"))
    }

    @Test
    fun `the same number again without a look does not count as an answer to a doubt`() {
        val d = driver("How much did I spend last month in total?").apply { onAction("tap", true); recounted("5704"); onAction("tap", true); recounted("5704") }
        assertTrue(d.contradictsCount("5704")!!.contains("without looking"))
        assertNull(d.contradictsCount("5704"))
        val looked = driver("How much did I spend last month in total?").apply { onAction("tap", true); recounted("5704"); recounted("5704"); onAction("tap", true) }
        assertNull(looked.contradictsCount("5704"))
        val zoomed = driver("How much did I spend last month in total?").apply { onAction("tap", true); recounted("5704"); recounted("5704"); onAction("zoom", false) }
        assertNull("a closer look is a look", zoomed.contradictsCount("5704"))
    }

    @Test
    fun `greetings and accounts are no counting questions`() {
        listOf("السلام عليكم، لخص هذا الملف", "شكرا لكم", "كمل", "افتح حسابي", "Open my account").forEach { assertFalse(it, AnswerChecker.isAboutNumbers(it)) }
        listOf("كم عدد الرسائل؟", "شحال من يوم", "احسب المجموع", "ما الفرق بين السعرين", "بكم هذا", "How many days?").forEach { assertTrue(it, AnswerChecker.isAboutNumbers(it)) }
    }

    @Test
    fun `a switch pressed on and off again is stopped, a volume button is not`() {
        val star = LoopDetector()
        val verdicts = (0..3).map { star.recordAndEvaluate("tap_text", "text=Favorite", if (it % 2 == 0) 11 else 22, 30).status }
        assertEquals(listOf(true, true, true, false), verdicts.map { it == LoopDetector.Status.OK })
        val volume = LoopDetector()
        assertTrue((0..5).all { volume.recordAndEvaluate("tap_text", "text=Louder", 100 + it, 30).status == LoopDetector.Status.OK })
    }

    @Test
    fun `a veil over the screen is seen, a dialog on it is not mistaken for one`() {
        val before = IntArray(1000) { 200 }
        assertTrue(PhoneToolExecutor.onlyDarker(before, IntArray(1000) { 110 }))
        assertFalse("the dialog is there", PhoneToolExecutor.onlyDarker(before, IntArray(1000) { if (it in 300..600) 240 else 110 }))
        assertFalse(PhoneToolExecutor.onlyDarker(before, before))
        assertFalse("a black screen has nothing to darken", PhoneToolExecutor.onlyDarker(IntArray(1000), IntArray(1000)))
    }

    @Test
    fun `a row with a running clock is still the same row, the next invoice is not`() {
        val download = el(1, "Film, 45 %", y = 300, viewId = "row")
        assertNotNull(LiveTarget.pick(listOf(download), listOf(el(1, "Film, 46 %", y = 300, viewId = "row")), download))
        val invoice = el(1, "Invoice 2", y = 300, viewId = "row")
        assertNull(LiveTarget.pick(listOf(invoice), listOf(el(1, "Invoice 3", y = 300, viewId = "row")), invoice))
        val dear = el(1, "Shirt 13.50", y = 300, viewId = "row")
        val cheap = el(2, "Shirt 12.50", y = 400, viewId = "row")
        assertNull("two rows of the same kind", LiveTarget.pick(listOf(dear, cheap), listOf(el(1, "Shirt 12.50", y = 300, viewId = "row")), dear))
    }

    @Test
    fun `an answer read from a file and only spoken has to be reported, so that it is counted`() {
        val d = driver("How many authors does the paper have?").apply { onAction("read_file", false, "paper.pdf") }
        assertTrue((d.onIdle("There are 62 authors.") as TaskDriver.Next.GoOn).message.contains("report_result"))
        assertEquals(TaskDriver.Next.Stop, d.onIdle("There are 62 authors."))
        val chat = driver("What is this paper about?").apply { onAction("read_file", false, "paper.pdf") }
        assertEquals(TaskDriver.Next.Stop, chat.onIdle("It is about phones."))
    }

    @Test
    fun `a canned sentence of the model is no result`() {
        val d = driver("Send the title and the abstract to Kevin").apply { onAction("tap", true) }
        val next = d.onIdle("I'm just a language model and can't help with that.")
        assertTrue((next as TaskDriver.Next.GoOn).message.contains("in parts"))
        val about = driver("Open the article about ChatGPT and tell me what it says").apply { onAction("tap", true) }
        assertEquals(TaskDriver.Next.CheckScreen, about.onIdle("It describes ChatGPT as a language model that predicts the next word."))
    }

    @Test
    fun `the judge says how it knows, and old answers without that still count`() {
        fun answer(json: String) = """{"candidates":[{"content":{"parts":[{"text":"${json.replace("\"", "\\\"")}"}]}}]}"""
        val unseen = ResultJudge.parse(answer("""{"done":false,"missing":"the mail is not in the list","kind":"not_visible"}"""))!!
        assertTrue(unseen.onlyUnseen)
        assertTrue(ResultJudge.parse(answer("""{"done":false,"missing":"no picture was saved","kind":"never_done"}"""))!!.needsSecondVoice)
        val old = ResultJudge.parse(answer("""{"done":false,"missing":"not sent"}"""))!!
        assertFalse(old.onlyUnseen || old.needsSecondVoice)
    }

    @Test
    fun `january is near in december`() {
        val today = LocalDate.of(2026, 12, 24)
        assertNull(PhoneToolExecutor.farDate("the deadline is 2027-01-15", today, "write the report"))
        assertEquals(LocalDate.of(2027, 10, 16), PhoneToolExecutor.farDate("the deadline is 2027-10-16", today, "write the report"))
        assertNull(PhoneToolExecutor.farDate("the deadline is 2027-10-16", today, "plan 2027 for me"))
        assertNull(PhoneToolExecutor.farDate("version 2027.45.90", today, ""))
    }

    @Test
    fun `a number is reported without a full stop, a sentence keeps it`() {
        assertEquals("13186", PhoneToolExecutor.bareNumber("13186."))
        assertEquals("$12.50", PhoneToolExecutor.bareNumber("$12.50."))
        assertEquals("There are 5.", PhoneToolExecutor.bareNumber("There are 5."))
        assertEquals("3.5", PhoneToolExecutor.bareNumber("3.5"))
    }

    @Test
    fun `the save button of a calendar is found by its words or its name`() {
        assertTrue(PhoneToolExecutor.isSaveButton("Save", "", ""))
        assertTrue(PhoneToolExecutor.isSaveButton("", "Enregistrer", ""))
        assertTrue(PhoneToolExecutor.isSaveButton("حفظ", "", ""))
        assertTrue(PhoneToolExecutor.isSaveButton("", "", "com.app:id/save_event"))
        assertFalse(PhoneToolExecutor.isSaveButton("Save as draft", "", ""))
        assertFalse(PhoneToolExecutor.isSaveButton("", "", "com.app:id/unsaved_hint"))
    }

    @Test
    fun `a numbered list is counted by the phone`() {
        assertEquals(3, DocumentAnalyzer.numbered("Names:\n1. Anna\n2. Ben\n3) Carl\nThat makes 4."))
        assertEquals(0, DocumentAnalyzer.numbered("Anna, Ben and Carl"))
        assertTrue(DocumentAnalyzer.exactly("How many?", counting = true).contains("numbered 1., 2., 3."))
        assertFalse(DocumentAnalyzer.exactly("Who wrote it?").contains("numbered"))
    }

    @Test
    fun `placing an order is asked for in every language, looking at orders is not`() {
        fun asks(label: String) = SafetyGuard.evaluateTapTarget(label, "", "com.example.shop", TrustLevel.INTERACTIVE).decision == SafetyGuard.DecisionType.REQUIRE_CONFIRMATION
        listOf("Place order", "Place your order", "Confirm order", "Passer la commande", "Realizar pedido", "Jetzt kaufen", "تأكيد الطلب", "提交订单", "立即购买").forEach { assertTrue(it, asks(it)) }
        listOf("My orders", "Order history", "Mes commandes", "طلباتي", "我的订单", "Sort order", "اطلب الانضمام").forEach { assertFalse(it, asks(it)) }
    }

    @Test
    fun `the rules name accounts, replies and units`() {
        val rules = ToolDefinitions.buildSystemInstruction("", false)
        listOf("SEVERAL ACCOUNTS IN ONE APP", "REPLY means", "would charge a saved card").forEach { assertTrue(it, rules.contains(it)) }
    }

    @Test
    fun `a cursor behind a letter proves that the text is real`() {
        assertTrue("the usual place after typing", TypedText.cursorProvesText(54, 54, 54))
        assertTrue(TypedText.cursorProvesText(0, 54, 54))
        assertFalse("a placeholder has the cursor in front of it", TypedText.cursorProvesText(0, 0, 7))
        assertFalse("not known", TypedText.cursorProvesText(-1, -1, 7))
        assertFalse(TypedText.cursorProvesText(0, 0, 0))
    }

    @Test
    fun `a star is a switch, a tab is one of several`() {
        val star = el(1, "Favorite", y = 300)
        val home = el(2, "Home", y = 950).copy(selected = true)
        val search = el(3, "Search", x = 700, y = 950)
        assertFalse(LiveTarget.letGo(listOf(star, home), listOf(star.copy(selected = true), home)))
        assertTrue(LiveTarget.letGo(listOf(home, search), listOf(home.copy(selected = false), search.copy(selected = true))))
    }

    @Test
    fun `changing apps without doing anything in them is stopped`() {
        val d = LoopDetector()
        val apps = listOf("Files", "Mail", "Files", "Mail", "Files").map { d.recordAndEvaluate("open_app", "query=$it", 1, 30).status }
        assertEquals(LoopDetector.Status.OK, apps[3])
        assertTrue(apps[4] != LoopDetector.Status.OK)
        val many = LoopDetector()
        assertTrue("five different ones are five parts of a task", listOf("WhatsApp", "Messenger", "Instagram", "Telegram", "Gmail").all { many.recordAndEvaluate("open_app", "query=$it", 1, 30).status == LoopDetector.Status.OK })
        val working = LoopDetector()
        assertTrue((0..9).all { working.recordAndEvaluate(if (it % 2 == 0) "open_app" else "read_screen_text", "query=${it % 4}", it, 30).status == LoopDetector.Status.OK })
    }

    @Test
    fun `one small judge alone does not open finished work again because of a number`() {
        fun v(kind: String, by: String = "gemini-3.1-flash-lite", done: Boolean = false) = ResultJudge.Verdict(done, "x", kind, by)
        assertFalse(ResultJudge.stands(v("wrong_answer"), null, counted = false))
        assertFalse("the answer has been counted from all the screens", ResultJudge.stands(v("wrong_answer"), v("wrong_answer"), counted = true))
        assertTrue(ResultJudge.stands(v("wrong_answer"), v("wrong_answer"), counted = false))
        assertTrue("another word for the same mistake", ResultJudge.stands(v("wrong_answer"), v("wrong_on_screen"), counted = false))
        assertFalse(ResultJudge.stands(v("wrong_answer"), v("never_done"), counted = false))
        assertTrue(ResultJudge.stands(v("wrong_answer", by = "gemini-3-flash-preview"), null, counted = false))
        assertTrue(ResultJudge.stands(v("wrong_on_screen"), null, counted = true))
        assertFalse(ResultJudge.stands(v("not_visible"), null, counted = false))
        assertTrue(ResultJudge.stands(v("never_done"), null, counted = false))
        assertFalse(ResultJudge.stands(v("never_done"), v("", done = true), counted = false))
    }

    @Test
    fun `of two pages on a pile the one drawn later lies on top`() {
        assertTrue(UiTreeExtractor.liesAbove(listOf(0, 1, 3, 1), listOf(0, 1, 2, 9)))
        assertFalse(UiTreeExtractor.liesAbove(listOf(0, 1, 2, 9), listOf(0, 1, 3, 1)))
        assertTrue("inside the other one", UiTreeExtractor.liesAbove(listOf(0, 1, 2), listOf(0, 1)))
        assertFalse(UiTreeExtractor.liesAbove(listOf(0, 1), listOf(0, 1)))
    }
}
