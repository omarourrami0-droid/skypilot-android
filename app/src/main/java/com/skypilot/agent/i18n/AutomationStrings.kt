package com.skypilot.agent.i18n

import com.skypilot.agent.automation.Automation
import com.skypilot.agent.automation.AutomationTrigger
import java.time.format.TextStyle
import java.util.Locale

data class AutomationStrings(
    val title: String,
    val hint: String,
    val everyDay: String,
    val once: String,
    val onNotificationFrom: String,
    val anyApp: String,
    val containing: String,
    val confirmTitle: String,
    val finished: String,
    val timedOut: String,
    val failed: String,
    val busy: String,
    val couldNotStart: String,
    val deleted: String,
    private val locale: Locale
) {
    fun describe(trigger: AutomationTrigger): String = when (trigger) {
        is AutomationTrigger.AtTime -> {
            val time = String.format(Locale.US, "%02d:%02d", trigger.hour, trigger.minute)
            val days = when {
                trigger.once -> once
                trigger.days.isEmpty() || trigger.days.size == 7 -> everyDay
                else -> trigger.days.sorted().joinToString(" ") { it.getDisplayName(TextStyle.SHORT, locale) }
            }
            "$time · $days"
        }
        is AutomationTrigger.OnNotification -> buildString {
            append(onNotificationFrom).append(' ').append(trigger.appFilter.ifBlank { anyApp })
            if (trigger.textFilter.isNotBlank()) append(" · ").append(containing).append(" \"").append(trigger.textFilter).append('"')
        }
    }

    fun confirmSummary(automation: Automation): String = "${describe(automation.trigger)}\n${automation.prompt}"

    companion object {
        fun forCode(code: String): AutomationStrings = when (AppStrings.resolveEffectiveCode(code)) {
            "ar" -> ARABIC
            "fr" -> FRENCH
            else -> ENGLISH
        }

        private val ENGLISH = AutomationStrings(
            title = "Automations",
            hint = "Ask SkyPilot: \"Every weekday at 8:00, summarize my notifications.\"",
            everyDay = "every day",
            once = "once",
            onNotificationFrom = "Notification from",
            anyApp = "any app",
            containing = "containing",
            confirmTitle = "Create Automation",
            finished = "Finished. Open SkyPilot to see the steps.",
            timedOut = "Stopped after 10 minutes without finishing.",
            failed = "Did not finish:",
            busy = "Skipped because another session was running.",
            couldNotStart = "Android blocked the background start. In SkyPilot, allow the overlay and unrestricted battery use.",
            deleted = "Automation deleted",
            locale = Locale.ENGLISH
        )

        private val ARABIC = AutomationStrings(
            title = "المهام التلقائية",
            hint = "اطلب من SkyPilot: «كل يوم عمل على الساعة 8:00 لخّص إشعاراتي».",
            everyDay = "كل يوم",
            once = "مرة واحدة",
            onNotificationFrom = "عند إشعار من",
            anyApp = "أي تطبيق",
            containing = "يحتوي على",
            confirmTitle = "إنشاء مهمة تلقائية",
            finished = "انتهت المهمة. افتح SkyPilot لرؤية الخطوات.",
            timedOut = "توقفت بعد 10 دقائق دون أن تكتمل.",
            failed = "لم تكتمل المهمة:",
            busy = "تم تخطيها لأن جلسة أخرى كانت تعمل.",
            couldNotStart = "منع أندرويد التشغيل في الخلفية. اسمح لـ SkyPilot بالظهور فوق التطبيقات وباستخدام البطارية دون قيود.",
            deleted = "حُذفت المهمة التلقائية",
            locale = Locale("ar")
        )

        private val FRENCH = AutomationStrings(
            title = "Automatisations",
            hint = "Demandez à SkyPilot : « Chaque jour ouvré à 8:00, résume mes notifications. »",
            everyDay = "chaque jour",
            once = "une fois",
            onNotificationFrom = "Notification de",
            anyApp = "toute application",
            containing = "contenant",
            confirmTitle = "Créer une automatisation",
            finished = "Terminé. Ouvrez SkyPilot pour voir les étapes.",
            timedOut = "Arrêté après 10 minutes sans avoir terminé.",
            failed = "Non terminé :",
            busy = "Ignorée car une autre session était en cours.",
            couldNotStart = "Android a bloqué le démarrage en arrière-plan. Autorisez la superposition et l'utilisation illimitée de la batterie.",
            deleted = "Automatisation supprimée",
            locale = Locale.FRENCH
        )
    }
}
