package com.skypilot.agent

import com.skypilot.agent.live.AnswerChecker
import com.skypilot.agent.live.AnswerChecker.Finding
import com.skypilot.agent.live.Arithmetic
import com.skypilot.agent.live.SeenScreens
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerCheckerTest {
    private fun answer(json: String) = JSONObject().put("candidates", JSONArray().put(JSONObject().put("content", JSONObject().put("parts",
        JSONArray().put(JSONObject().put("thought", true).put("text", "{ thinking")).put(JSONObject().put("text", json)))))).toString()

    @Test
    fun `days are counted once even when events overlap`() {
        val f = AnswerChecker.parse(answer("""{"what":"trips","op":"DAYS","enough":true,"items":[{"name":"A","from":"2026-03-04","to":"2026-03-09"},{"name":"B","from":"2026-03-07","to":"2026-03-10"},{"name":"C","from":"2026-03-20"}]}"""))!!
        assertEquals(8.0, f.value!!, 0.0)
        assertNull(AnswerChecker.parse(answer("""{"op":"DAYS","enough":true,"items":[{"name":"A","from":"4 March"}]}"""))!!.value)
    }

    @Test
    fun `sums and calculations are done by the code`() {
        assertEquals(1196.5, AnswerChecker.parse(answer("""{"op":"SUM","enough":true,"items":[{"name":"a","amount":367},{"name":"b","amount":829.5}]}"""))!!.value!!, 1e-9)
        assertEquals(2.0, AnswerChecker.parse(answer("""{"op":"COUNT","enough":true,"items":[{"name":"a"},{"name":"b"}]}"""))!!.value!!, 0.0)
        assertEquals(1272.0, Arithmetic.evaluate("1200*(1+0.02*3)")!!, 1e-9)
        assertEquals(-3.0, Arithmetic.evaluate("2 - (10 / 2)")!!, 1e-9)
        assertEquals(1000.0, Arithmetic.evaluate("1,000")!!, 0.0)
        listOf("", "2+", "(2", "2/0", "abc", "2..3", "1)+1").forEach { assertNull(it, Arithmetic.evaluate(it)) }
    }

    @Test
    fun `one checker alone never overrules, two that agree do`() {
        val eight = Finding(8.0, true, "A; B")
        assertNull(AnswerChecker.decide("There are 5 days", listOf(eight)))
        assertTrue(AnswerChecker.decide("There are 5 days", listOf(eight, eight))!!.contains("gives 8"))
        assertTrue(AnswerChecker.decide("5", listOf(eight, Finding(7.0, true, "x"), eight))!!.contains("gives 8"))
        assertNull("one of them agrees with the assistant", AnswerChecker.decide("8 أيام", listOf(eight, Finding(9.0, true, "x"))))
        assertNull(AnswerChecker.decide("5", emptyList()))
        assertTrue("alone it is heard once, as a doubt", AnswerChecker.decide("5", listOf(eight), first = true)!!.contains("also if it is yours"))
        assertNull(AnswerChecker.decide("8", listOf(eight), first = true))
    }

    @Test
    fun `two different counts against the answer send it back, a weak ally does not save it`() {
        val nine = Finding(9.0, true, "Trip A")
        val twelve = Finding(12.0, true, "Trip B")
        val back = AnswerChecker.decide("2", listOf(nine, twelve, Finding(2.0, true, "", quick = false)))!!
        assertTrue(back.contains("gives 9: Trip A") && back.contains("gives 12: Trip B"))
        assertNull("one against one: the ally counts", AnswerChecker.decide("2", listOf(nine, Finding(2.0, true, "", quick = false))))
        assertTrue(AnswerChecker.settled("2", listOf(nine, twelve)))
        assertFalse(AnswerChecker.settled("2", listOf(Finding(2.0, true, "", quick = false))))
    }

    @Test
    fun `something never opened sends the assistant back to look`() {
        val unseen = Finding(4.0, false, "The dates of the orders were never opened.")
        assertTrue(AnswerChecker.decide("5", listOf(unseen))!!.contains("dates of the orders"))
        assertNull("another one has seen enough and agrees", AnswerChecker.decide("5", listOf(unseen, Finding(5.0, true, "x"))))
        assertNull(AnswerChecker.decide("5", listOf(Finding(null, false, ""))))
    }

    @Test
    fun `the slow checker is not waited for once the matter is settled`() {
        assertTrue(AnswerChecker.settled("12 days", listOf(Finding(12.0, true, ""))))
        assertTrue(AnswerChecker.settled("5", listOf(Finding(12.0, true, ""), Finding(12.0, true, ""))))
        assertFalse(AnswerChecker.settled("5", listOf(Finding(12.0, true, ""))))
        assertFalse(AnswerChecker.settled("5", listOf(Finding(5.0, false, "more below"))))
    }

    @Test
    fun `numbers are read in any script and spelling`() {
        assertEquals(listOf(104417.7), AnswerChecker.numbersIn("\$104,417.70"))
        assertEquals(listOf(12.0), AnswerChecker.numbersIn("١٢ يوما"))
        assertEquals(listOf(3.0, 45.0), AnswerChecker.numbersIn("3 orders, 45 euros"))
        assertEquals("104417.7", AnswerChecker.plain(104417.7))
        assertEquals("9", AnswerChecker.plain(9.0))
    }

    @Test
    fun `only questions about numbers are counted twice`() {
        listOf("How many days did I book?", "calculate the total price", "شحال من موعد عندي هاد الشهر", "كم عدد الرسائل", "Combien de commandes ?", "一共多少钱").forEach { assertTrue(it, AnswerChecker.isAboutNumbers(it)) }
        listOf("Set an alarm for 7", "Open the settings", "صيفط رسالة لأحمد", "Send 'I will be there at 5' to Ali").forEach { assertFalse(it, AnswerChecker.isAboutNumbers(it)) }
    }

    @Test
    fun `the request names thinking and carries words and pictures`() {
        val body = JSONObject(AnswerChecker.body("How many?", listOf("one | two" to null), "high"))
        assertFalse(body.toString().contains("inline_data"))
        assertEquals("high", body.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertTrue(parts.getJSONObject(1).getString("text").contains("one | two"))
    }

    @Test
    fun `screens are kept once and only the newest dozen`() {
        val seen = SeenScreens(limit = 3)
        seen.add("a", byteArrayOf(1)); seen.add("a", byteArrayOf(2)); seen.add("", null)
        assertEquals(1, seen.all().size)
        assertEquals(2.toByte(), seen.all()[0].second!![0])
        listOf("b", "c", "d").forEach { seen.add(it, null) }
        assertEquals(listOf("b", "c", "d"), seen.all().map { it.first })
        seen.clear()
        assertNotNull(seen.all())
        assertTrue(seen.all().isEmpty())
    }
}
