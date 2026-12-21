package com.skypilot.agent.control

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.skypilot.agent.security.SecretRedactor
import com.skypilot.agent.security.SecureHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Analyzes PDFs or images shared to SkyPilot (via Android Share sheet or `read_document` tool)
 * using Gemini standard multimodal generateContent with bounded streaming reads and header-only auth.
 */
object DocumentAnalyzer {

    private const val MAX_DOC_BYTES = 12 * 1024 * 1024 // 12 MiB hard cap before allocation
    private val allowedMimeTypes = setOf(
        "application/pdf",
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp"
    )

    private val client = SecureHttpClient.buildRestClient(allowLocalCleartext = false)

    @Volatile
    var lastSharedUri: Uri? = null

    @Volatile
    var lastSharedMimeType: String = ""

    @Volatile
    var lastSharedName: String = ""

    fun rememberShared(uri: Uri, mimeType: String, displayName: String) {
        lastSharedUri = uri
        lastSharedMimeType = mimeType
        lastSharedName = displayName.replace(Regex("[\\r\\n\\t\"'`]"), " ").trim().take(80)
    }

    fun isAllowedMimeType(mime: String?): Boolean {
        val m = mime?.trim()?.lowercase()?.substringBefore(';').orEmpty()
        return m in allowedMimeTypes
    }

    fun defaultQuestionForLanguage(uiLang: String): String = when {
        uiLang.startsWith("ar") -> "لخّص هذا المستند أو الصورة بالعربية الفصحى البسيطة، واذكر أهم الأرقام والتواريخ والإجراءات المطلوبة."
        uiLang.startsWith("fr") -> "Résume ce document ou cette image clairement en français, avec les chiffres, dates et actions importantes."
        else -> "Summarize this document or image clearly, highlighting key numbers, dates, and required actions."
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun analyzeUri(
        context: Context,
        apiKey: String,
        uri: Uri,
        mimeType: String,
        question: String = "Summarize this document or image clearly, highlighting key numbers, dates, and required actions."
    ): Pair<Boolean, String> {
        if (apiKey.isBlank()) return false to "Gemini API key is not configured."
        if (!uri.scheme.equals("content", ignoreCase = true)) {
            return false to "Only content:// shared documents are permitted."
        }
        val ownAuthority = "${context.packageName}.fileprovider"
        if (uri.authority.equals(ownAuthority, ignoreCase = true)) {
            return false to "Internal app files cannot be shared back into DocumentAnalyzer."
        }

        val effectiveMime = mimeType.ifBlank {
            context.contentResolver.getType(uri) ?: ""
        }.trim().lowercase().substringBefore(';')
        if (!isAllowedMimeType(effectiveMime)) {
            return false to "Unsupported document type ($effectiveMime). Allowed: PDF, JPEG, PNG, WebP."
        }

        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            return false to "Failed to read document: ${SecretRedactor.redactErrorMessage(t.message.orEmpty())}"
        } ?: return false to "Document is no longer readable."

        val bytes = try {
            stream.use { readBounded(it, MAX_DOC_BYTES) }
        } catch (t: Throwable) {
            return false to "Failed to read document: ${SecretRedactor.redactErrorMessage(t.message.orEmpty())}"
        } ?: return false to "Document exceeds 12 MB safety limit."

        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)

        val bodyJson = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray()
                        .put(JSONObject().put("text", question))
                        .put(
                            JSONObject().put(
                                "inline_data",
                                JSONObject()
                                    .put("mime_type", effectiveMime)
                                    .put("data", b64)
                            )
                        )
                )
            )
        )

        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")
        var lastErr = "Failed to analyze document."
        for (m in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val respText = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val root = JSONObject(respText)
                        val text = root.optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text")
                            .orEmpty()
                            .trim()
                        if (text.isNotEmpty()) return true to text
                    } else {
                        lastErr = "HTTP ${resp.code}"
                    }
                }
            } catch (t: Throwable) {
                lastErr = SecretRedactor.redactErrorMessage(t.message ?: "Network error", listOf(apiKey))
            }
        }
        return false to lastErr
    }
}
