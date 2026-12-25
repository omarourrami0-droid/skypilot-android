package com.skypilot.agent.accessibility

/** Compares what a field shows with what was meant to be typed. "Contains it" is not enough: extra words get sent too. */
object TypedText {
    enum class Match { EXACT, REFORMATTED, EXTRA, DIFFERENT }

    fun compare(shown: String, wanted: String): Match {
        val a = tidy(shown)
        val b = tidy(wanted)
        return when {
            a == b -> Match.EXACT
            // The wheels of a time picker say "16, Minute" while they show 16.
            b.isNotEmpty() && b.all { it.isDigit() } && unit.find(a)?.groupValues?.get(1)?.trimStart('0') == b.trimStart('0') -> Match.EXACT
            core(b).isNotEmpty() && core(a) == core(b) -> Match.REFORMATTED // phone numbers, cards, capitals
            b.isNotEmpty() && a.contains(b) -> Match.EXTRA
            else -> Match.DIFFERENT
        }
    }

    /** A cursor or a selection behind the first letter stands in text that exists, not in front of a grey placeholder. */
    fun cursorProvesText(start: Int, end: Int, length: Int): Boolean = length > 0 && maxOf(start, end) in 1..length

    private val unit = Regex("^(\\d+)\\s*[,،]?\\s*(?:hours?|minutes?|seconds?|h|min|sec|ساعة|ساعات|دقيقة|دقائق|ثانية|ثوان|ثوانٍ|heures?|secondes?)$", RegexOption.IGNORE_CASE)

    private val placeholders = setOf(
        "message", "message yourself", "type a message", "write a message", "text message", "search", "aa",
        "رسالة", "اكتب رسالة", "راسل نفسك", "بحث", "ابحث",
        "envoyer un message", "écrire un message", "saisir un message", "rechercher"
    )

    fun looksLikePlaceholder(shown: String): Boolean = tidy(shown).trimEnd('.', '…').lowercase() in placeholders

    private fun tidy(s: String) = s.replace('\u00A0', ' ').replace(Regex("[\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]"), "").trim()

    private fun core(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()
}
