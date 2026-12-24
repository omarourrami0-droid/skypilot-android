package com.skypilot.agent.testing

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.OpenAiLiveSettings
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.control.PhoneToolExecutor
import com.skypilot.agent.security.SecureHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Sets a freshly installed debug build up for tools/mobileworld. It does nothing on a real phone: a benchmark runs on an empty
 * emulator where nobody can press "yes", so SkyPilot gets the highest trust level the settings offer, and what it would still ask
 * its owner is approved and written to the log. Results have to say so.
 */
internal object Benchmark {
    private val onEmulator: Boolean
        get() = Build.HARDWARE in setOf("ranchu", "goldfish") && (Build.PRODUCT.contains("sdk") || Build.FINGERPRINT.contains("generic") || Build.FINGERPRINT.contains("emu"))

    fun prepare(app: Context, intent: Intent) {
        if (!onEmulator) {
            Log.w("SkyPilotTest", "Benchmark setup refused: this is not an emulator")
            return
        }
        val prefs = SecurePrefs(app)
        intent.getStringExtra("key")?.let { prefs.apiKey = it }
        intent.getStringExtra("openai_key")?.let { prefs.openaiApiKey = it }
        prefs.openaiLive = prefs.openaiLive.let { OpenAiLiveSettings(intent.getStringExtra("backend") ?: it.backend, intent.getStringExtra("tier") ?: it.tier, intent.getStringExtra("effort") ?: it.effort) }
        prefs.model = LiveModel.valueOf(intent.getStringExtra("live_model") ?: LiveModel.GEMINI_LIVE_1.name)
        intent.getStringExtra("thinking")?.let { prefs.thinkingLevel = ThinkingLevel.fromWire(it) }
        prefs.setupDone = true
        prefs.privacyConsentVersion = SecurePrefs.CURRENT_PRIVACY_CONSENT_VERSION
        prefs.trustLevel = TrustLevel.FULL_AUTHORITY
        PhoneToolExecutor.nobodyToAsk = true
        checkCertificatesAt(intent.getStringExtra("now")?.toLongOrNull() ?: System.currentTimeMillis(), intent.getIntExtra("proxy", 0))
        Log.i("SkyPilotTest", "Benchmark ready, key ${if (prefs.apiKeyFor(prefs.model.provider).isBlank()) "missing" else "set"}, model ${prefs.model.id}")
    }

    /**
     * MobileWorld sets the phone's date to 16 October 2025, when today's certificates were not valid yet. They are checked in full,
     * but against the real time [nowMs] instead of the phone's clock.
     *
     * Other agents of the benchmark run beside the phone, so their model is reachable while the phone is in flight mode. [proxyPort]
     * gives SkyPilot the same: a tunnel through adb that leads to the model's API and nowhere else.
     */
    private fun checkCertificatesAt(nowMs: Long, proxyPort: Int) {
        val since = SystemClock.elapsedRealtime()
        val roots = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Not a server")
            override fun getAcceptedIssuers(): Array<X509Certificate> =
                roots.aliases().toList().mapNotNull { roots.getCertificate(it) as? X509Certificate }.toTypedArray()

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val rules = PKIXParameters(roots).apply {
                    isRevocationEnabled = false
                    date = Date(nowMs + SystemClock.elapsedRealtime() - since)
                }
                var why: Exception? = null
                // A server may send one certificate more than the way to a known root needs.
                for (length in chain.size downTo 1) {
                    try {
                        val path = CertificateFactory.getInstance("X.509").generateCertPath(chain.take(length))
                        CertPathValidator.getInstance("PKIX").validate(path, rules)
                        return
                    } catch (e: Exception) {
                        why = why ?: e
                    }
                }
                throw CertificateException("No valid path to a known root", why)
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
        SecureHttpClient.testSetup = {
            it.sslSocketFactory(tls.socketFactory, trust)
            if (proxyPort > 0) it.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)))
        }
    }
}
