package com.skypilot.agent.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.skypilot.agent.automation.AutomationRules
import com.skypilot.agent.automation.AutomationRunner
import com.skypilot.agent.automation.AutomationStore
import com.skypilot.agent.automation.AutomationTrigger
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.control.SafetyGuard
import com.skypilot.agent.live.AgentStateStore
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

class SkyPilotNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i(TAG, "SkyPilotNotificationService connected")
        thread(name = "automation-load") {
            val automations = AutomationStore(SecurePrefs(this)).load()
            AgentStateStore.update { it.copy(automations = automations) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        val silentKind = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) != 0
        if (silentKind || sbn.packageName == packageName) return
        val automations = AgentStateStore.state.value.automations
        if (automations.none { it.enabled && it.trigger is AutomationTrigger.OnNotification }) return
        val prefs = SecurePrefs(this)
        if (SafetyGuard.isPrivacyShieldedPackage(sbn.packageName, prefs.customProtectedPackages)) return

        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        }
        val now = System.currentTimeMillis()
        val due = automations.firstOrNull {
            AutomationRules.matchesNotification(it, sbn.packageName, label, title, body, now)
        } ?: return
        AutomationStore(prefs).update(due.id) { it.copy(lastRunAtMs = now) }
        AutomationRunner.run(applicationContext, due)
    }

    /** "App: title" of an active notification, so the owner can see who a reply goes to. */
    fun describe(key: String): String? {
        val sbn = try { activeNotifications } catch (_: SecurityException) { null }?.firstOrNull { it.key == key } ?: return null
        return sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(80)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun listActiveNotificationsJson(appFilter: String? = null): JSONArray {
        val arr = JSONArray()
        val list = try { activeNotifications } catch (_: Throwable) { null } ?: return arr
        val needle = appFilter?.trim()?.lowercase().orEmpty()
        val customProtected = try { SecurePrefs(this).customProtectedPackages } catch (_: Throwable) { emptySet() }

        for (sbn in list) {
            if (sbn.packageName == packageName) continue
            // Privacy Shield: never expose notifications from banking, crypto, 2FA, or password managers
            if (SafetyGuard.isPrivacyShieldedPackage(sbn.packageName, customProtected)) continue

            val extras = sbn.notification.extras
            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val rawBigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            val rawBody = rawBigText.ifBlank { rawText }
            if (rawTitle.isBlank() && rawBody.isBlank()) continue

            if (needle.isNotEmpty() &&
                !sbn.packageName.lowercase().contains(needle) &&
                !rawTitle.lowercase().contains(needle)
            ) {
                continue
            }

            val combinedLower = "$rawTitle $rawBody".lowercase()
            val isOtpLike = otpContextRegex.containsMatchIn(combinedLower)
            val title = if (isOtpLike) redactOtpCodes(rawTitle) else rawTitle
            val body = if (isOtpLike) redactOtpCodes(rawBody) else rawBody

            val canReply = findReplyAction(sbn) != null
            arr.put(
                JSONObject()
                    .put("key", sbn.key)
                    .put("package", sbn.packageName)
                    .put("title", title.take(80))
                    .put("body", body.take(280))
                    .put("post_time_ms", sbn.postTime)
                    .put("can_reply", canReply)
                    .apply { if (isOtpLike) put("otp_redacted", true) }
            )
            if (arr.length() >= 25) break
        }
        return arr
    }

    fun replyToNotification(key: String, replyText: String): Pair<Boolean, String> {
        val list = try { activeNotifications } catch (_: Throwable) { null }
            ?: return false to "Notification listener unavailable"
        val sbn = list.firstOrNull { it.key == key }
            ?: return false to "Notification key not found (it may have been dismissed)"
        val customProtected = try { SecurePrefs(this).customProtectedPackages } catch (_: Throwable) { emptySet() }
        if (SafetyGuard.isPrivacyShieldedPackage(sbn.packageName, customProtected)) {
            return false to "Direct reply is blocked for protected financial/auth apps."
        }
        val (action, remoteInput) = findReplyAction(sbn)
            ?: return false to "This notification does not support direct reply"

        return try {
            val fillIn = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillIn, bundle)
            action.actionIntent.send(this, 0, fillIn)
            true to "Replied directly via notification"
        } catch (t: Throwable) {
            Log.e(TAG, "Direct reply failed: ${t.message}")
            false to "Direct reply failed: ${t.message}"
        }
    }

    private fun findReplyAction(sbn: StatusBarNotification): Pair<Notification.Action, RemoteInput>? {
        val actions = sbn.notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val ri = inputs.firstOrNull() ?: continue
            if (action.actionIntent != null) return action to ri
        }
        return null
    }

    companion object {
        private const val TAG = "SkyPilotNotif"

        private val otpContextRegex = Regex(
            """\b(otp|code|verification|verify|passcode|2fa|two[\s-]?factor|security\s+code|login\s+code|one[\s-]?time|pin|auth|confirmation)\b|(?:رمز|كود|تحقق|تأكيد|التحقق|المرور|vérification|authentification)""",
            RegexOption.IGNORE_CASE
        )
        private val otpDigitsRegex = Regex("""(?<!\d)\d{3}[\s\-]?\d{3}(?!\d)|(?<!\d)\d{4,8}(?!\d)""")

        fun redactOtpCodes(text: String): String =
            otpDigitsRegex.replace(text, "[OTP_REDACTED]")

        @Volatile
        var instance: SkyPilotNotificationService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
