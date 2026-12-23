package com.skypilot.agent.skills

/**
 * A Markdown file that tells the model how an app works or how to do a certain job:
 * ```
 * ---
 * name: whatsapp
 * description: Find a chat and send a message
 * app: com.whatsapp
 * ---
 * Steps in plain words.
 * ```
 * It is advice and nothing more: it adds no tools, and the guard asks as usual.
 */
data class Skill(val name: String, val description: String, val app: String, val text: String) {
    companion object {
        const val MAX_TEXT = 4_000
        private val nameRule = Regex("[a-z0-9][a-z0-9-]{1,39}")
        private val packageRule = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

        /** Null when a required part is missing or a rule is broken. */
        fun parse(source: String): Skill? {
            val s = source.removePrefix("\uFEFF").replace("\r\n", "\n").trimStart()
            if (!s.startsWith("---\n")) return null
            val end = s.indexOf("\n---", 4)
            if (end < 0) return null
            val head = s.substring(4, end).lines().filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim().trim('"') }
            val text = s.substring(end + 4).trim()
            val name = head["name"].orEmpty()
            val description = head["description"].orEmpty()
            val app = head["app"].orEmpty()
            if (!nameRule.matches(name) || description.isBlank() || description.length > 160 || text.isEmpty() || text.length > MAX_TEXT) return null
            if (app.isNotEmpty() && !packageRule.matches(app)) return null
            return Skill(name, description, app, text)
        }
    }
}
