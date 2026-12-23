package com.skypilot.agent

import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.control.ClockLag
import com.skypilot.agent.control.TapSequence
import com.skypilot.agent.control.TapSequence.Step
import com.skypilot.agent.control.TapSequence.Target
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.live.TaskDriver
import com.skypilot.agent.mcp.ComputerAccessService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapSequenceTest {

    /** A pretend phone: what is on the screen, and what each touch does to it. */
    private class Phone(vararg labels: String, var app: String = "com.example.calculator") : TapSequence.Hands {
        val screen = labels.toMutableList()
        val touched = mutableListOf<String>()
        val covered = mutableSetOf<String>()
        var waited = 0L
        var onTouch: (String) -> Unit = {}
        var onWait: () -> Unit = {}
        var accepts = true

        override fun app() = app
        override fun find(step: Step): Target? = look(step).also { clock += lookingCosts }
        private fun look(step: Step): Target? = when (step) {
            is Step.Wait -> null
            is Step.Label -> screen.firstOrNull { it == step.text }?.let { Target(it, "", 1, 1, covered = it in covered) }
            is Step.Point -> Target(screen.firstOrNull { it.startsWith("@${step.x},${step.y}=") }?.substringAfter('=').orEmpty(), "", step.x, step.y)
        }
        /** Looking and touching cost time on a real phone; the pretend clock charges for both. */
        var clock = 50_000L
        var lookingCosts = 0L
        val touchedAt = mutableListOf<Long>()
        override fun now() = clock
        override suspend fun touch(target: Target, at: Long): Long? {
            if (!accepts) return null
            clock = maxOf(clock, at)
            touched += target.label.ifEmpty { "${target.x},${target.y}" }
            touchedAt += clock
            onTouch(touched.last())
            return clock
        }
        override suspend fun pause(ms: Long) { waited += ms; clock += ms; onWait() }

        /** Touches (counted from 1) that never arrive; an app that says nothing about presses is [silent]. */
        val lost = mutableSetOf<Int>()
        var silent = true
        var moves = false
        override suspend fun noticed(at: Long, within: Long): TapSequence.Notice = when {
            !silent && touched.size !in lost -> TapSequence.Notice.PRESSED
            moves -> TapSequence.Notice.CHANGED
            else -> TapSequence.Notice.NOTHING
        }
    }

    private fun run(phone: Phone, steps: String) = runBlocking { TapSequence.run(TapSequence.parse(steps).steps, phone) }

    @Test
    fun readsLabelsAndPoints() {
        val parsed = TapSequence.parse(" 3 | 4|×|@500, 300 |=")
        assertNull(parsed.problem)
        assertEquals(listOf(Step.Label("3"), Step.Label("4"), Step.Label("×"), Step.Point(500, 300), Step.Label("=")), parsed.steps)
        // "3,5" is what a button may say; only the @ makes it a place.
        assertEquals(Step.Label("3,5"), TapSequence.parse("3,5|=").steps.first())
    }

    @Test
    fun refusesWhatIsNotASequence() {
        assertNotNull(TapSequence.parse("").problem)
        assertNotNull("one touch is what tap_text is for", TapSequence.parse("OK").problem)
        assertNotNull(TapSequence.parse("@1200,10|=").problem)
        assertNotNull(TapSequence.parse("@12|=").problem)
        assertNotNull(TapSequence.parse(List(TapSequence.MAX + 1) { "1" }.joinToString("|")).problem)
        assertNull(TapSequence.parse(List(TapSequence.MAX) { "1" }.joinToString("|")).problem)
    }

    @Test
    fun pressesEveryKeyInOrder() {
        val phone = Phone("2", "3", "4", "7", "9", "×", "=")
        val report = run(phone, "3|4|7|×|2|9|=")
        assertEquals(listOf("3", "4", "7", "×", "2", "9", "="), phone.touched)
        assertEquals(phone.touched, report.done)
        assertNull(report.why)
    }

    @Test
    fun touchesNothingWhenOneKeyIsMissing() {
        val phone = Phone("3", "4", "=")
        val report = run(phone, "3|4|√|=")
        assertTrue("half a calculation is worse than none", phone.touched.isEmpty())
        assertTrue(report.why!!.contains("√"))
    }

    @Test
    fun touchesNothingWhenOneOfThemNeedsTheOwner() {
        for (risky in listOf("Send", "Delete", "Pay", "إرسال", "حذف", "Envoyer", "Ѕеnd")) {
            val phone = Phone("Select all", risky, "Done")
            val report = run(phone, "Select all|$risky|Done")
            assertTrue("$risky must stay a single touch with its own question", phone.touched.isEmpty())
            assertTrue(report.needsOwner)
        }
    }

    @Test
    fun aPointOnADangerousButtonCountsToo() {
        val phone = Phone("A", "@500,900=Send")
        val report = run(phone, "A|@500,900")
        assertTrue(phone.touched.isEmpty())
        assertTrue(report.needsOwner)
    }

    @Test
    fun stopsBeforeADangerousButtonThatAppearsOnTheWay() {
        val phone = Phone("A", "B")
        phone.onTouch = { if (it == "A") { phone.screen += "@500,900=Delete" } }
        val report = run(phone, "A|@500,900|B")
        assertEquals(listOf("A"), phone.touched)
        assertTrue(report.needsOwner)
    }

    @Test
    fun stopsWhenAnotherAppOpens() {
        val phone = Phone("1", "2", "3")
        phone.onTouch = { if (it == "2") phone.app = "com.example.bank" }
        val report = run(phone, "1|2|3")
        assertEquals(listOf("1", "2"), phone.touched)
        assertNotNull(report.why)
        assertFalse(report.needsOwner)
    }

    @Test
    fun neverRunsOnAProtectedScreen() {
        val phone = Phone("1", "2", app = "")
        assertTrue(run(phone, "1|2").needsOwner)
        assertTrue(phone.touched.isEmpty())
    }

    @Test
    fun neverTouchesSystemPermissionWindows() {
        val phone = Phone("While using the app", "Next", app = "com.google.android.permissioncontroller")
        val report = run(phone, "While using the app|Next")
        assertTrue(phone.touched.isEmpty())
        assertTrue(report.needsOwner)
    }

    @Test
    fun aPairMayWaitForWhatTheFirstTouchShows() {
        val phone = Phone("Video")
        var pauses = 0
        phone.onWait = { if (++pauses == 3) phone.screen += "Pause" }
        val report = run(phone, "@500,300|Pause")
        assertEquals(listOf("500,300", "Pause"), phone.touched)
        assertNull(report.why)
    }

    @Test
    fun aPairDoesNotWaitForever() {
        val phone = Phone("Video")
        val report = run(phone, "@500,300|Pause")
        assertEquals(listOf("500,300"), phone.touched)
        assertNotNull(report.why)
        assertTrue(phone.waited <= 1_500)
    }

    @Test
    fun saysWhereItStoppedWhenATouchIsNotAccepted() {
        val phone = Phone("1", "2").apply { accepts = false }
        val report = run(phone, "1|2")
        assertTrue(report.done.isEmpty())
        assertNotNull(report.why)
    }

    @Test
    fun theSameGuardsApplyAsForASingleTouch() {
        val args = JSONObject().put("steps", "1|2")
        assertEquals(
            SafetyGuard.DecisionType.BLOCK,
            SafetyGuard.evaluateTool("tap_sequence", args, TrustLevel.FULL_AUTHORITY, "com.skypilot.agent").decision
        )
        assertEquals(
            SafetyGuard.DecisionType.BLOCK,
            SafetyGuard.evaluateTool("tap_sequence", args, TrustLevel.READ_ONLY, "com.example.app").decision
        )
        assertEquals(
            SafetyGuard.DecisionType.BLOCK,
            SafetyGuard.evaluateTool("tap_sequence", args, TrustLevel.INTERACTIVE, "com.paypal.android.p2pmobile").decision
        )
        assertTrue("it is an action, so it may not run after the task is finished", "tap_sequence" in TaskDriver.TOUCHING_TOOLS)
        assertTrue("tap_sequence" in ComputerAccessService.ALLOWED)
    }

    @Test
    fun touchesNothingWhenAVideoWindowHidesAKey() {
        val phone = Phone("4", "7")
        phone.covered += "3"
        phone.screen += "3"
        val report = run(phone, "3|4|7")
        assertTrue(phone.touched.isEmpty())
        assertTrue(report.why!!.contains("floating window"))
        assertFalse(report.needsOwner)
    }

    @Test
    fun touchesThePartOfAButtonThatIsStillFree() {
        // Measured on a phone: the "3" and the "=" of the calculator, and a YouTube window above them.
        val video = intArrayOf(470, 1852, 1038, 2172)
        fun free(l: Int, t: Int, r: Int, b: Int, vararg covers: IntArray) = UiTreeExtractor.freePoint(intArrayOf(l, t, r, b), covers.toList(), 52)
        assertEquals("nothing on top of the 7", 172 to 1395, free(76, 1299, 269, 1492, video))
        val three = free(568, 1759, 761, 1952, video)!!
        assertTrue("above the video", three.second in 1760..1851 && three.first in 568..760)
        assertNull("only ten pixels of the = are left", free(814, 1989, 1007, 2182, video))
        assertNull(free(500, 1900, 600, 2000, video))
        val beside = free(0, 1900, 1080, 2000, video)!!
        assertTrue("left of the video", beside.first < 470)
        assertNull("two windows, nothing left", free(0, 0, 100, 100, intArrayOf(0, 0, 100, 60), intArrayOf(0, 55, 100, 100)))
    }

    @Test
    fun readsWaits() {
        assertEquals(listOf(Step.Label("Start"), Step.Wait(3_000), Step.Label("Stop")), TapSequence.parse("Start|wait 3|Stop").steps)
        assertEquals(Step.Wait(2_500), TapSequence.parse("A|wait 2.5s|B").steps[1])
        assertEquals(Step.Wait(500), TapSequence.parse("A|Wait 0,5|B").steps[1])
        assertEquals("a button may start with the same word", Step.Label("Wait for me"), TapSequence.parse("Wait for me|B").steps[0])
        assertNotNull("nothing to measure from", TapSequence.parse("wait 3|A|B").problem)
        assertNotNull("nothing to do afterwards", TapSequence.parse("A|B|wait 3").problem)
        assertNotNull("too long to hold the line", TapSequence.parse("A|wait 40|B").problem)
        assertNotNull(TapSequence.parse("A|wait 20|B|wait 20|C").problem)
        assertNotNull("one touch only", TapSequence.parse("A|wait 3").problem)
    }

    @Test
    fun threeSecondsAreThreeSecondsHoweverLongLookingTakes() {
        for (cost in listOf(0L, 40L, 170L, 400L)) {
            val phone = Phone("Start").apply { lookingCosts = cost }
            phone.onTouch = { if (it == "Start") { phone.screen.clear(); phone.screen += "Stop" } }
            val report = run(phone, "Start|wait 3|Stop")
            assertNull(report.why)
            assertEquals("looking costs $cost ms", 3_000L, phone.touchedAt[1] - phone.touchedAt[0])
            assertEquals(listOf(3_000L), report.waits)
        }
    }

    @Test
    fun readsTheTimeAnAppShows() {
        assertEquals("as Samsung's clock says it", 2_960L, ClockLag.shownMs(listOf("Lap", "2.96Seconds", "Resume", "Reset")))
        assertEquals(0L, ClockLag.shownMs(listOf("0Seconds")))
        assertEquals(3_020L, ClockLag.shownMs(listOf("00:03.02")))
        assertEquals(62_500L, ClockLag.shownMs(listOf("1Minutes 2.5Seconds")))
        assertEquals(3_723_040L, ClockLag.shownMs(listOf("01:02:03.04")))
        assertNull("whole seconds are too coarse", ClockLag.shownMs(listOf("3 seconds")))
        assertNull("laps: which one is it?", ClockLag.shownMs(listOf("00:03.02", "00:01.10")))
        assertNull(ClockLag.shownMs(listOf("22:40", "Casablanca")))
    }

    @Test
    fun learnsHowLateAClockStarts() {
        // A clock that starts 45 ms after the touch: what it shows gets closer to three seconds every time.
        var lag = 0L
        val errors = (1..9).map {
            val shown = 3_000L + lag - 45
            lag = ClockLag.learn(lag, 3_000L, 0L, shown)!!
            Math.abs(3_000L - shown)
        }
        assertEquals(45L, errors.first())
        assertTrue("$errors", errors.last() <= 2 && errors.zipWithNext().all { (a, b) -> b <= a })
        // One unlucky measurement must not spoil what was learned.
        assertTrue(Math.abs(ClockLag.learn(44, 3_000L, 0L, 3_030L)!! - 44) <= 8)
        assertNull("it was not at zero", ClockLag.learn(0, 3_000, 1_200, 4_200))
        assertNull("something else went wrong", ClockLag.learn(0, 3_000, 0, 5_000))
        assertNull(ClockLag.learn(0, 3_000, 0, null))
    }

    @Test
    fun aLearnedLagMovesOnlyTheTimedTouch() {
        val phone = Phone("Start", "Stop")
        runBlocking { TapSequence.run(TapSequence.parse("Start|wait 3|Stop").steps, phone, lag = 44) }
        assertEquals(3_044L, phone.touchedAt[1] - phone.touchedAt[0])
        assertEquals(3_000L, TapSequence.soleWait(TapSequence.parse("Start|wait 3|Stop").steps))
        assertNull(TapSequence.soleWait(TapSequence.parse("Start|wait 3|Stop|Reset").steps))
    }

    @Test
    fun whatAppearsAfterAWaitMayBeMissingAtTheStart() {
        val phone = Phone("Start")
        phone.onTouch = {
            when (it) {
                "Start" -> { phone.screen.clear(); phone.screen += "Stop" }
                "Stop" -> { phone.screen.clear(); phone.screen += "Reset" }
            }
        }
        val report = run(phone, "Start|wait 3|Stop|wait 0.4|Reset")
        assertEquals(listOf("Start", "Stop", "Reset"), phone.touched)
        assertNull(report.why)
        assertEquals(3_000L, phone.touchedAt[1] - phone.touchedAt[0])
    }

    @Test
    fun aButtonThatComesLateIsStillTouchedButTheTruthIsTold() {
        val phone = Phone("Start")
        phone.onWait = { if (phone.touchedAt.isNotEmpty() && phone.clock - phone.touchedAt[0] > 3_300 && "Stop" !in phone.screen) phone.screen += "Stop" }
        val report = run(phone, "Start|wait 3|Stop")
        assertEquals(listOf("Start", "Stop"), phone.touched)
        assertTrue("reported as it was, not as it was wished: ${report.waits}", report.waits.single() in 3_300..3_600)
    }

    @Test
    fun anotherAppDuringTheWaitEndsIt() {
        val phone = Phone("Start", "Stop")
        phone.onWait = { phone.app = "com.example.call" }
        val report = run(phone, "Start|wait 3|Stop")
        assertEquals(listOf("Start"), phone.touched)
        assertNotNull(report.why)
    }

    @Test
    fun showsAShortLineForTheOwner() {
        assertEquals("Start 3s Stop", TapSequence.preview("Start|wait 3|Stop"))
        assertEquals("3 4 × =", TapSequence.preview("3|4|×|="))
        assertEquals("• Pause", TapSequence.preview("@500,300|Pause"))
    }

    @Test
    fun `what a sequence brought up is named first`() {
        assertEquals(
            listOf("10,063 Calculation result"),
            TapSequence.appeared(listOf("Calculator input field", "C", "7"), listOf("10,063 Calculation result", "C", "7"))
        )
        assertEquals(emptyList<String>(), TapSequence.appeared(listOf("C", "7"), listOf("7")))
    }

    @Test
    fun `a touch the app never noticed is made once more`() = runBlocking {
        val phone = Phone("3", "4", "7").apply { silent = false; lost += 2 }
        val report = TapSequence.run(TapSequence.parse("3|4|7").steps, phone)
        assertEquals(listOf("3", "4", "4", "7"), phone.touched)
        assertEquals(listOf("3", "4", "7"), report.done)
        assertEquals(listOf("4"), report.again)
    }

    @Test
    fun `nothing is pressed twice in an app that says nothing, or in a measured time`() = runBlocking {
        val quiet = Phone("3", "4")
        TapSequence.run(TapSequence.parse("3|4").steps, quiet)
        assertEquals(listOf("3", "4"), quiet.touched)
        val clock = Phone("Lap", "Start", "Stop").apply { silent = false; lost += 2; lost += 3 }
        TapSequence.run(TapSequence.parse("Lap|Start|wait 3|Stop").steps, clock)
        assertEquals(listOf("Lap", "Start", "Stop"), clock.touched)
    }

    @Test
    fun `a switch that reports no press but moved the screen is not pressed back`() = runBlocking {
        val phone = Phone("Edit", "Dark mode").apply { silent = false; lost += 2; moves = true }
        TapSequence.run(TapSequence.parse("Edit|Dark mode").steps, phone)
        assertEquals(listOf("Edit", "Dark mode"), phone.touched)
    }
}
