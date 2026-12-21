package com.skypilot.agent.security

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Centralized hardened OkHttp factory:
 * - Disables HTTP & SSL redirects so Authorization / x-goog-api-key / x-api-key headers can NEVER be
 *   forwarded to unexpected hosts.
 * - Enforces modern TLS cipher suites for all cloud API connections.
 * - Allows cleartext HTTP/WS strictly for loopback (127.0.0.1 / localhost) or private RFC1918 LAN
 *   addresses when the user explicitly configures a self-hosted local server (Ollama / LM Studio / vLLM).
 */
object SecureHttpClient {

    fun buildWebSocketClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun buildRestClient(allowLocalCleartext: Boolean = false): OkHttpClient {
        val specs = if (allowLocalCleartext) {
            listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT)
        } else {
            listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS)
        }
        return OkHttpClient.Builder()
            .connectionSpecs(specs)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun isLocalOrPrivateHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (h.isEmpty()) return false
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2") return true
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 10) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
            if (a == 100 && b in 64..127) return true // Tailscale CGNAT
        }
        return false
    }

    /**
     * Validates a custom endpoint base URL before sending any screen frames or credentials.
     * Cloud endpoints MUST use `https://`. Plain `http://` is permitted ONLY for loopback/LAN servers.
     */
    fun validateEndpointUrl(rawUrl: String): Pair<Boolean, String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false to "Endpoint URL is empty."
        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return false to "Malformed endpoint URL."
        }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return false to "Endpoint URL is missing a host."
        if (!uri.userInfo.isNullOrEmpty()) return false to "Credentials embedded in URLs are not allowed."
        return when (scheme) {
            "https", "wss" -> true to trimmed.trimEnd('/')
            "http", "ws" -> {
                if (isLocalOrPrivateHost(host)) {
                    true to trimmed.trimEnd('/')
                } else {
                    false to "Cleartext HTTP/WS is blocked for remote host '$host'. Use HTTPS/WSS or a local/LAN server."
                }
            }
            else -> false to "Unsupported URL scheme '$scheme'."
        }
    }
}
