package com.skypilot.agent

import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.MissionStepSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissionDisplayTest {

    @Test
    fun cleanMissionPromptStripsEnglishAndLegacyArabicHints() {
        val enRaw = "Open WhatsApp and check unread\n[Saved semantic routine hint: 1) open_app(WhatsApp) -> 2) see_screen(Screen)]"
        assertEquals("Open WhatsApp and check unread", AppStrings.cleanMissionPrompt(enRaw))

        val arLegacy = "افحص الشاشة الآن\n[مسار روتين محفوظ مسبقاً كمرجع دلالي: 1) see_screen(فحص الشاشة)]"
        assertEquals("افحص الشاشة الآن", AppStrings.cleanMissionPrompt(arLegacy))

        val arTruncated = "افحص الشاشة الآن [مسار روتين محفوظ..."
        assertEquals("افحص الشاشة الآن", AppStrings.cleanMissionPrompt(arTruncated))

        val plain = "Check battery and network status"
        assertEquals(plain, AppStrings.cleanMissionPrompt(plain))
    }

    @Test
    fun localizedOutcomeMapsLegacyArabicAndCrossLanguageRecords() {
        val legacyArabicDone = MissionRecord(
            id = "m1",
            startedAtMs = 1L,
            prompt = "Test",
            outcomeLabel = "مكتملة",
            success = true,
            outcomeKey = ""
        )
        assertEquals(AppStrings.OUTCOME_DONE, AppStrings.outcomeKeyFor("مكتملة", true))
        assertEquals("Completed", AppStrings.localizedOutcome(legacyArabicDone, "en"))
        assertEquals("Terminée", AppStrings.localizedOutcome(legacyArabicDone, "fr"))
        assertEquals("أُنجزت", AppStrings.localizedOutcome(legacyArabicDone, "ar"))

        val frenchError = MissionRecord(
            id = "m2",
            startedAtMs = 2L,
            prompt = "Fail",
            outcomeLabel = "Arrêtée sur erreur",
            success = false,
            outcomeKey = ""
        )
        assertEquals(AppStrings.OUTCOME_ERROR, AppStrings.outcomeKeyFor("Arrêtée sur erreur", false))
        assertEquals("Stopped on error", AppStrings.localizedOutcome(frenchError, "en"))
        assertEquals("توقفت بسبب خطأ", AppStrings.localizedOutcome(frenchError, "ar"))
    }

    @Test
    fun localizedStepLabelRecoversTargetAcrossLanguages() {
        val arSavedStep = MissionStepSummary(
            toolName = "open_app",
            arabicLabel = AppStrings.stepSummaryLabel("open_app", "WhatsApp", "ar"),
            targetLabel = ""
        )
        val enRendered = AppStrings.localizedStepLabel(arSavedStep, "en")
        assertTrue("Expected WhatsApp preserved in English label: $enRendered", enRendered.contains("WhatsApp"))
        assertFalse("Arabic template must not leak into English UI: $enRendered", enRendered.contains("فتح"))

        val frRendered = AppStrings.localizedStepLabel(arSavedStep, "fr")
        assertTrue("Expected WhatsApp preserved in French label: $frRendered", frRendered.contains("WhatsApp"))
    }

    @Test
    fun stepsMetaUsesGrammaticalPlurals() {
        assertEquals("1 step", AppStrings.stepsMeta(1, "en"))
        assertEquals("3 steps", AppStrings.stepsMeta(3, "en"))
        assertEquals("1 étape", AppStrings.stepsMeta(1, "fr"))
        assertEquals("4 étapes", AppStrings.stepsMeta(4, "fr"))
        assertEquals("خطوة واحدة", AppStrings.stepsMeta(1, "ar"))
        assertEquals("خطوتان", AppStrings.stepsMeta(2, "ar"))
        assertEquals("5 خطوات", AppStrings.stepsMeta(5, "ar"))
        assertEquals("12 خطوة", AppStrings.stepsMeta(12, "ar"))
    }
}
