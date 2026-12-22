package com.skypilot.agent.control

import com.skypilot.agent.accessibility.UiTreeExtractor
import org.json.JSONObject

/**
 * 0ms Local Instant Command Router & Spoken Kill-Switch Detector (inspired by Freefall's instant grammar).
 * Handles unambiguous single-step voice/text commands in English, Arabic, Moroccan Darija, and French
 * directly on-device with ZERO network latency and ZERO LLM tokens, while STILL passing through SafetyGuard!
 * Multi-clause requests ("scroll down and click X") return null so they go to the AI model as usual.
 */
object InstantCommandRouter {

    data class InstantCommand(
        val toolName: String,
        val arguments: JSONObject
    )

    private val stopPhrases = setOf(
        "stop", "stop now", "cancel", "abort", "halt", "wait", "hold on", "صبر", "بلاتي", "attends",
        "توقف", "وقف", "حبس", "صافي وقف", "صافي حبس", "الغاء", "الغاء الامر", "الغاء المهمه",
        "arrete", "stoppe", "annule"
    )

    /** Words that may stand next to a stop word without changing what it means. */
    private val stopCompany = setOf(
        "ok", "okay", "now", "please", "it", "that", "hey", "no", "enough", "صافي", "دابا", "الان", "خلاص", "عافاك", "عفاك", "لا", "maintenant", "non", "ca", "suffit"
    )

    private val scrollDownPhrases = setOf(
        "scroll down", "page down", "down",
        "هبط", "نزل", "انزل", "مرر للاسفل", "انزل لتحت", "هبط لتحت",
        "descends", "defiler vers le bas"
    )

    private val scrollUpPhrases = setOf(
        "scroll up", "page up", "up",
        "طلع", "اصعد", "طلع لفوق", "مرر للاعلى",
        "monte", "defiler vers le haut"
    )

    private val backPhrases = setOf(
        "go back", "back", "press back",
        "رجع", "ارجع", "رجع للوراء", "الرجوع", "للخلف",
        "retour", "revenir en arriere"
    )

    private val homePhrases = setOf(
        "go home", "home screen", "press home",
        "الشاشه الرئيسيه", "الصفحه الرئيسيه", "رجع للشاشه الرئيسيه", "اخرج للرئيسيه",
        "accueil", "ecran d'accueil"
    )

    private val volUpPhrases = setOf(
        "volume up", "louder", "increase volume",
        "علي الصوت", "ارفع الصوت", "زيد الصوت", "زيد فالصوت",
        "monte le son", "augmente le volume"
    )

    private val volDownPhrases = setOf(
        "volume down", "quieter", "lower volume", "decrease volume",
        "نقص الصوت", "اخفض الصوت", "نقص فالصوت", "وطي الصوت",
        "baisse le son", "diminue le volume"
    )

    private val flashOnPhrases = setOf(
        "flashlight on", "turn on flashlight", "torch on",
        "شعل الفلاش", "شغل الفلاش", "افتح الفلاش", "شعل الضو",
        "allume la lampe", "allume le flash"
    )

    private val flashOffPhrases = setOf(
        "flashlight off", "turn off flashlight", "torch off",
        "طفي الفلاش", "اطفئ الفلاش", "اغلق الفلاش", "طفي الضو",
        "eteins la lampe", "eteins le flash"
    )

    private val wifiOnPhrases = setOf(
        "wifi on", "turn on wifi", "enable wifi", "wi fi on", "turn on wi fi",
        "شغل الواي فاي", "شعل الويفي", "شغل الويفي", "افتح الواي فاي",
        "active le wifi", "allume le wifi"
    )

    private val wifiOffPhrases = setOf(
        "wifi off", "turn off wifi", "disable wifi", "wi fi off", "turn off wi fi",
        "طفي الواي فاي", "اطفئ الواي فاي", "طفي الويفي", "اغلق الواي فاي",
        "desactive le wifi", "eteins le wifi"
    )

    private val btOnPhrases = setOf(
        "bluetooth on", "turn on bluetooth", "enable bluetooth",
        "شغل البلوتوث", "شعل البلوتوث", "active le bluetooth"
    )

    private val btOffPhrases = setOf(
        "bluetooth off", "turn off bluetooth", "disable bluetooth",
        "طفي البلوتوث", "اطفئ البلوتوث", "desactive le bluetooth"
    )

    private val batteryPhrases = setOf(
        "battery", "battery status", "battery level", "check battery",
        "البطاريه", "شحال فالبطاريه", "نسبه البطاريه", "batterie", "niveau de batterie"
    )

    private val politePrefix = Regex("^(?:please|hey skypilot|skypilot|من فضلك|عفاك|عافاك|s'il te plait|svp)[,\\s]+", RegexOption.IGNORE_CASE)
    private val trailingPunct = Regex("[.!؟?,،;:]+$")
    private val accentMarks = Regex("[\\u0300-\\u036f]")

    private fun normalizePhrase(raw: String): String {
        val decomposed = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
            .replace(accentMarks, "")
        var s = UiTreeExtractor.normalizeSearchText(decomposed)
        s = s.replace(politePrefix, "").replace(trailingPunct, "").trim()
        return s
    }

    fun isSpokenStop(rawText: String): Boolean {
        val norm = normalizePhrase(rawText)
        if (norm.isEmpty()) return false
        if (norm in stopPhrases) return true
        // "Stop stop stop", "صافي، stop دابا": people repeat the word and mix languages when they are in a hurry.
        val words = norm.split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        return words.size <= 20 && words.any { it in stopPhrases } && words.all { it in stopPhrases || it in stopCompany }
    }

    fun match(rawText: String): InstantCommand? {
        if (rawText.isBlank() || rawText.length > 64 || rawText.contains('\n')) return null
        val norm = normalizePhrase(rawText)
        if (norm.isEmpty()) return null

        return when (norm) {
            in scrollDownPhrases -> InstantCommand("scroll", JSONObject().put("direction", "down").put("amount", "medium"))
            in scrollUpPhrases -> InstantCommand("scroll", JSONObject().put("direction", "up").put("amount", "medium"))
            in backPhrases -> InstantCommand("press_key", JSONObject().put("key", "back"))
            in homePhrases -> InstantCommand("press_key", JSONObject().put("key", "home"))
            in volUpPhrases -> InstantCommand("press_key", JSONObject().put("key", "volume_up"))
            in volDownPhrases -> InstantCommand("press_key", JSONObject().put("key", "volume_down"))
            in flashOnPhrases -> InstantCommand("device_control", JSONObject().put("action", "flashlight_on"))
            in flashOffPhrases -> InstantCommand("device_control", JSONObject().put("action", "flashlight_off"))
            in wifiOnPhrases -> InstantCommand("toggle_setting", JSONObject().put("setting", "wifi").put("enabled", true))
            in wifiOffPhrases -> InstantCommand("toggle_setting", JSONObject().put("setting", "wifi").put("enabled", false))
            in btOnPhrases -> InstantCommand("toggle_setting", JSONObject().put("setting", "bluetooth").put("enabled", true))
            in btOffPhrases -> InstantCommand("toggle_setting", JSONObject().put("setting", "bluetooth").put("enabled", false))
            in batteryPhrases -> InstantCommand("device_status", JSONObject())
            else -> null
        }
    }
}
