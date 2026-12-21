package com.skypilot.agent.security

import java.net.URI

/**
 * Defense-in-depth secret scrubber applied to ALL network exceptions, provider error bodies,
 * logs, and UI error banners before display or persistence.
 * Never allows raw API keys, Bearer tokens, query `?key=` values, or JWTs to leak.
 */
object SecretRedactor {

    private const val MARK = "[REDACTED]"
    private const val MAX_SCAN = 32_768

    private val bearerPattern = Regex("""\b(Bearer|Basic|Token|ApiKey|API-Key)\s+[A-Za-z0-9._~+/=\-]{6,}""", RegexOption.IGNORE_CASE)
    private val querySecretPattern = Regex(
        """([?&;](?:key|api[_-]?key|apikey|access[_-]?token|token|secret|sig|signature|x-goog-api-key|x-api-key)=)[^&\s"'<>]+""",
        RegexOption.IGNORE_CASE
    )
    private val headerSecretPattern = Regex(
        """((?:x-goog-api-key|x-api-key|api[_-]?key|access[_-]?token|authorization)"?\s*[:=]\s*"?)(?!Bearer\b|Basic\b|Token\b|ApiKey\b)[^\s"',;&}]{6,}""",
        RegexOption.IGNORE_CASE
    )
    private val providerKeyPatterns = listOf(
        Regex("""\bAIza[0-9A-Za-z_\-]{20,}"""),          // Google / Gemini API keys
        Regex("""\bsk-ant-[A-Za-z0-9_\-]{12,}"""),       // Anthropic keys
        Regex("""\bsk-or-v1-[A-Za-z0-9_\-]{12,}"""),     // OpenRouter keys
        Regex("""\bsk-proj-[A-Za-z0-9_\-]{12,}"""),      // OpenAI project keys
        Regex("""\bsk-[A-Za-z0-9_\-]{12,}"""),           // OpenAI / DeepSeek / compatible keys
        Regex("""\bgsk_[A-Za-z0-9_\-]{16,}"""),          // Groq keys
        Regex("""\bgh[pousr]_[A-Za-z0-9_]{20,}"""),      // GitHub tokens
        Regex("""\bxox[abposr]-[A-Za-z0-9\-]{8,}"""),    // Slack tokens
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}""") // JWTs
    )
    private val urlPattern = Regex("""\b(?:https?|wss?)://[^\s'"<>()]+""", RegexOption.IGNORE_CASE)

    fun redact(raw: String, extraSecrets: Collection<String> = emptyList()): String {
        if (raw.isEmpty()) return raw
        var s = if (raw.length > MAX_SCAN) raw.substring(0, MAX_SCAN) else raw

        // Scrub explicit secrets longest-first so shorter prefixes never leave tails visible
        extraSecrets
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 8 }
            .distinct()
            .sortedByDescending { it.length }
            .forEach { secret ->
                if (s.contains(secret)) {
                    s = s.replace(secret, MARK)
                }
            }

        s = bearerPattern.replace(s) { "${it.groupValues[1]} $MARK" }
        s = querySecretPattern.replace(s) { "${it.groupValues[1]}$MARK" }
        s = headerSecretPattern.replace(s) { "${it.groupValues[1]}$MARK" }
        for (p in providerKeyPatterns) {
            s = p.replace(s, MARK)
        }
        return s
    }

    /**
     * Scrubs secrets AND trims URL paths/queries to `scheme://host[:port]` so provider error
     * messages stay informative without leaking signed URLs or query parameters.
     */
    fun redactErrorMessage(
        raw: String,
        extraSecrets: Collection<String> = emptyList(),
        maxLength: Int = 260
    ): String {
        val scrubbed = redact(raw, extraSecrets)
        val urlCleaned = urlPattern.replace(scrubbed) { m ->
            try {
                val u = URI(m.value)
                val host = u.host ?: return@replace "[url]"
                val port = if (u.port > 0) ":${u.port}" else ""
                val hasRest = !u.path.isNullOrBlank() && u.path != "/" || !u.query.isNullOrBlank()
                "${u.scheme}://$host$port${if (hasRest) "/…" else ""}"
            } catch (_: Throwable) {
                "[url]"
            }
        }
        return urlCleaned.replace(Regex("\\s+"), " ").trim().take(maxLength)
    }
}
