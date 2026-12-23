package com.skypilot.agent

import com.skypilot.agent.automation.Automation
import com.skypilot.agent.automation.AutomationRules
import com.skypilot.agent.automation.AutomationTrigger.AtTime
import com.skypilot.agent.automation.AutomationTrigger.OnNotification
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class AutomationTest {

    private val zone = ZoneId.of("Europe/Paris")

    // 2026-12-22 is a Tuesday
    private fun at(h: Int, m: Int, day: Int = 22) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)

    @Test
    fun runsLaterTodayWhenTheTimeHasNotPassed() {
        assertEquals(at(8, 30), AutomationRules.nextRun(AtTime(8, 30), at(8, 29)))
    }

    @Test
    fun runsTomorrowAtTheExactTriggerMinuteSoItNeverFiresTwice() {
        assertEquals(at(8, 30, 23), AutomationRules.nextRun(AtTime(8, 30), at(8, 30)))
    }

    @Test
    fun sameWeekdayWrapsToNextWeekOnceTheTimeHasPassed() {
        val tuesdayOnly = AtTime(8, 0, setOf(DayOfWeek.TUESDAY))
        assertEquals(at(8, 0, 29), AutomationRules.nextRun(tuesdayOnly, at(9, 0)))
    }

    @Test
    fun skipsToTheNextAllowedDay() {
        assertEquals(at(7, 0, 26), AutomationRules.nextRun(AtTime(7, 0, setOf(DayOfWeek.SATURDAY)), at(9, 0)))
    }

    @Test
    fun timeSkippedByDaylightSavingStillProducesAFutureRun() {
        // 02:30 does not exist in Paris on 2027-03-28
        val now = ZonedDateTime.of(2027, 3, 28, 1, 0, 0, 0, zone)
        val next = AutomationRules.nextRun(AtTime(2, 30), now)
        assertTrue(next.isAfter(now))
        assertEquals(28, next.dayOfMonth)
    }

    @Test
    fun jsonRoundTripKeepsBothTriggerKinds() {
        val time = Automation("a1", "brief me", AtTime(7, 5, setOf(DayOfWeek.MONDAY), once = true), enabled = false, lastRunAtMs = 9)
        val notif = Automation("a2", "summarize", OnNotification("com.whatsapp", "urgent"))
        assertEquals(time, Automation.fromJson(JSONObject(time.toJson().toString())))
        assertEquals(notif, Automation.fromJson(JSONObject(notif.toJson().toString())))
    }

    @Test
    fun rejectsRecordsThatCouldRunAtTheWrongMomentOrOnEverything() {
        fun parse(trigger: String) = Automation.fromJson(JSONObject("""{"id":"x","prompt":"p","trigger":$trigger}"""))
        assertNull(parse("""{"type":"time","hour":24,"minute":0}"""))
        assertNull(parse("""{"type":"time"}"""))
        assertNull(parse("""{"type":"notification","app":"","text":" "}"""))
        assertNull(parse("""{"type":"later"}"""))
    }

    private val whatsapp = Automation("n", "p", OnNotification("whatsapp", "urgent"), lastRunAtMs = 0)
    private fun fires(a: Automation, pkg: String = "com.whatsapp", label: String = "WhatsApp", body: String = "URGENT call me", now: Long = 10_000_000) =
        AutomationRules.matchesNotification(a, pkg, label, "Mina", body, now)

    @Test
    fun notificationNeedsBothFiltersToMatch() {
        assertTrue(fires(whatsapp))
        assertFalse(fires(whatsapp, body = "hello"))
        assertFalse(fires(whatsapp, pkg = "com.google.android.gm", label = "Gmail"))
        assertFalse(fires(whatsapp.copy(enabled = false)))
    }

    @Test
    fun notificationCooldownStopsRunawaySessions() {
        val justRan = whatsapp.copy(lastRunAtMs = 10_000_000 - Automation.NOTIFICATION_COOLDOWN_MS + 1)
        assertFalse(fires(justRan))
        assertTrue(fires(justRan, now = 10_000_002))
    }

    @Test
    fun parsesTimesAndDaysTheModelSends() {
        assertEquals(7 to 5, AutomationRules.parseTime("07:05"))
        assertNull(AutomationRules.parseTime("7pm"))
        assertNull(AutomationRules.parseTime("24:00"))
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), AutomationRules.parseDays("mon, friday"))
        assertEquals(5, AutomationRules.parseDays("weekdays")!!.size)
        assertEquals(emptySet<DayOfWeek>(), AutomationRules.parseDays(""))
        assertNull(AutomationRules.parseDays("someday"))
    }
}
