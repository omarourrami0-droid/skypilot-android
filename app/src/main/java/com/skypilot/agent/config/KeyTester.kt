package com.skypilot.agent.config

import com.skypilot.agent.security.SecureHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

/** Checks a provider key with the cheapest call each provider offers: listing models costs nothing. */
object KeyTester {
    sealed interface Result {
        data object Works : Result
        data object Rejected : Result
        data object NoNetwork : Result
        data class Other(val httpCode: Int) : Result
    }

    suspend fun test(provider: AiProvider, key: String, localBaseUrl: String = ""): Result = withContext(Dispatchers.IO) {
        val request = try {
            request(provider, key.trim(), localBaseUrl)
        } catch (_: IllegalArgumentException) {
            return@withContext Result.Rejected // a header cannot hold this text, so it is not a key
        }
        try {
            SecureHttpClient.buildRestClient(allowLocalCleartext = provider == AiProvider.LOCAL_COMPAT)
                .newCall(request).execute().use { classify(it.code) }
        } catch (_: IOException) {
            Result.NoNetwork
        }
    }

    fun classify(code: Int): Result = when (code) {
        in 200..299 -> Result.Works
        400, 401, 403 -> Result.Rejected // Gemini answers 400 to a malformed key
        else -> Result.Other(code)
    }

    private fun request(provider: AiProvider, key: String, localBaseUrl: String): Request {
        val b = Request.Builder()
        return when (provider) {
            AiProvider.GEMINI -> b.url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").header("x-goog-api-key", key)
            AiProvider.OPENAI -> b.url("https://api.openai.com/v1/models").header("Authorization", "Bearer $key")
            AiProvider.ANTHROPIC -> b.url("https://api.anthropic.com/v1/models?limit=1").header("x-api-key", key).header("anthropic-version", "2023-06-01")
            AiProvider.OPENROUTER -> b.url("https://openrouter.ai/api/v1/key").header("Authorization", "Bearer $key")
            AiProvider.LOCAL_COMPAT -> b.url(localBaseUrl.trimEnd('/') + "/models").apply { if (key.isNotEmpty()) header("Authorization", "Bearer $key") }
        }.build()
    }
}
