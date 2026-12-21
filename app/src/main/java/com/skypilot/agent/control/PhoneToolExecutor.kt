package com.skypilot.agent.control

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PersistableBundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.skypilot.agent.accessibility.ScreenAnnotator
import com.skypilot.agent.accessibility.ScreenSnapshot
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.ime.SkyPilotImeService
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.MissionStepSummary
import com.skypilot.agent.live.PlanStep
import com.skypilot.agent.live.ToolCallOutcome
import com.skypilot.agent.live.ToolCallRequest
import com.skypilot.agent.notifications.SkyPilotNotificationService
import com.skypilot.agent.overlay.FloatingHudController
import com.skypilot.agent.shizuku.ShizukuBridge
import com.skypilot.agent.storage.MissionHistoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone

/**
 * SkyPilot 3.0 Central Tool Executor:
 * - Code-enforced PolicyEngine + Untrusted Taint + Tamper-resistant Human Confirmation
 * - Epoch-safe element tapping + Balanced UI tree + Diff payloads + Flicker-free composite screenshots
 * - 4-level Arabic/Unicode typing ladder (SET_TEXT -> Sensitive Paste -> Shizuku Paste -> Mini-IME)
 * - 10 Fast-Path direct shortcuts + Live Plan updates + Black-Box Mission recording
 */
class PhoneToolExecutor(
    private val context: Context,
    private val prefs: SecurePrefs,
    private val historyStore: MissionHistoryStore,
    private val onHudHideForCapture: suspend (hide: Boolean) -> Unit,
    private val onPreTapAim: (xPx: Float, yPx: Float, label: String) -> Unit,
    private val onSwipeTrail: (x1: Float, y1: Float, x2: Float, y2: Float) -> Unit,
    private val onRequestConfirmation: suspend (title: String, summary: String, destructive: Boolean) -> FloatingHudController.ConfirmationOutcome,
    private val onStepRecorded: (MissionStepSummary) -> Unit,
    private val onToolVisualFrameSent: () -> Unit = {}
) {

    private val unlockManager = DevicePowerUnlockManager(context, prefs)
    private val loopDetector = LoopDetector()

    @Volatile
    private var lastDeliveredSnap: ScreenSnapshot? = null

    fun resetSessionGuards() {
        loopDetector.reset()
        lastDeliveredSnap = null
    }

    suspend fun execute(request: ToolCallRequest): ToolCallOutcome = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val args = request.arguments
        val a11y = SkyPilotAccessibilityService.instance
        val fgPkg = a11y?.refreshTrueForegroundPackage().orEmpty().ifBlank {
            a11y?.lastForegroundPackage.orEmpty()
        }
        val visiblePkgs = a11y?.getAllVisibleAppPackages().orEmpty()
        val safeArgs = sanitizeArgsForLog(request.name, args, a11y?.isFocusedFieldPassword() == true)
        Log.i(TAG, "Executing tool: ${request.name}($safeArgs) [fg=$fgPkg]")

        // 1. Code-enforced Policy & Prompt Injection Taint evaluation across ALL visible windows
        val policy = SafetyGuard.evaluateTool(
            toolName = request.name,
            args = args,
            trustLevel = prefs.trustLevel,
            foregroundPackage = fgPkg,
            langCode = prefs.uiLanguage,
            visiblePackages = visiblePkgs,
            customProtectedPackages = prefs.customProtectedPackages
        )
        AgentStateStore.update { it.copy(untrustedTaintActive = SafetyGuard.isUntrustedTaintActive()) }

        when (policy.decision) {
            SafetyGuard.DecisionType.BLOCK -> {
                Log.w(TAG, "Tool ${request.name} BLOCKED: ${policy.reason}")
                return@withContext ToolCallOutcome(
                    callId = request.callId,
                    name = request.name,
                    isError = true,
                    resultJson = JSONObject()
                        .put("ok", false)
                        .put("blocked_by_policy", true)
                        .put("error", policy.reason)
                )
            }
            SafetyGuard.DecisionType.REQUIRE_CONFIRMATION -> {
                val decision = onRequestConfirmation(policy.titleArabic, policy.summaryArabic, policy.destructive)
                if (decision != FloatingHudController.ConfirmationOutcome.APPROVED_TOUCH &&
                    decision != FloatingHudController.ConfirmationOutcome.APPROVED_VOICE
                ) {
                    Log.i(TAG, "Tool ${request.name} confirmation declined (${decision.name})")
                    return@withContext ToolCallOutcome(
                        callId = request.callId,
                        name = request.name,
                        isError = true,
                        resultJson = JSONObject()
                            .put("ok", false)
                            .put("confirmation_cancelled", true)
                            .put("status", decision.name.lowercase())
                            .put("error", "User declined or timed out confirming this sensitive action (${policy.titleArabic}). Do not retry without explicit user request.")
                    )
                }
            }
            SafetyGuard.DecisionType.ALLOW -> Unit
        }

        // 2. Multi-pattern Loop Detector (exact repeats, A<->B oscillation, frozen screen, repeated open_app)
        val currentSnap = a11y?.lastSnapshot
        val currentHash = currentSnap?.structuralHash ?: 0
        val currentElemCount = currentSnap?.elements?.size ?: -1
        val loopArgsKey = if (args.has("epoch")) {
            JSONObject(args.toString()).apply { remove("epoch") }.toString()
        } else {
            args.toString()
        }
        val loopVerdict = loopDetector.recordAndEvaluate(request.name, loopArgsKey, currentHash, currentElemCount)
        if (loopVerdict.status != LoopDetector.Status.OK) {
            Log.w(TAG, "Tool ${request.name} loop_status=${loopVerdict.status}: ${loopVerdict.message}")
            return@withContext ToolCallOutcome(
                callId = request.callId,
                name = request.name,
                isError = true,
                resultJson = JSONObject()
                    .put("ok", false)
                    .put("loop_status", loopVerdict.status.name.lowercase())
                    .put("error", loopVerdict.message)
            )
        }

        val outcome = try {
            when (request.name) {
                "see_screen" -> handleSeeScreen(request)
                "read_screen_text" -> handleReadScreenText(request)
                "update_plan" -> handleUpdatePlan(request)
                "tap_element" -> handleTapElement(request)
                "tap_text" -> handleTapText(request)
                "tap" -> handleTap(request)
                "double_tap" -> handleDoubleTap(request)
                "long_press" -> handleLongPress(request)
                "swipe" -> handleSwipe(request)
                "scroll" -> handleScroll(request)
                "type_text" -> handleTypeText(request)
                "press_key" -> handlePressKey(request)
                "whatsapp_send" -> handleWhatsappSend(request)
                "resolve_contact" -> handleResolveContact(request)
                "toggle_setting" -> handleToggleSetting(request)
                "navigate_to" -> handleNavigateTo(request)
                "play_media" -> handlePlayMedia(request)
                "calendar_add" -> handleCalendarAdd(request)
                "share_screenshot" -> handleShareScreenshot(request)
                "read_document" -> handleReadDocument(request)
                "open_settings_page" -> handleOpenSettingsPage(request)
                "open_app" -> handleOpenApp(request)
                "list_apps" -> handleListApps(request)
                "open_url" -> handleOpenUrl(request)
                "wake_and_unlock" -> handleWakeAndUnlock(request)
                "device_status" -> handleDeviceStatus(request)
                "device_control" -> handleDeviceControl(request)
                "search_contacts" -> handleResolveContact(request)
                "make_call" -> handleMakeCall(request)
                "send_sms" -> handleSendSms(request)
                "set_alarm" -> handleSetAlarm(request)
                "set_timer" -> handleSetTimer(request)
                "read_notifications" -> handleReadNotifications(request)
                "reply_notification" -> handleReplyNotification(request)
                "run_shell" -> handleRunShell(request)
                "force_stop_app" -> handleForceStopApp(request)
                "wait_seconds" -> handleWaitSeconds(request)
                "remember_note" -> handleRememberNote(request)
                "recall_notes" -> handleRecallNotes(request)
                else -> errorOutcome(request, "Unknown tool: ${request.name}")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Tool ${request.name} threw: ${t.message}", t)
            errorOutcome(request, "Tool error: ${t.message ?: t.javaClass.simpleName}")
        }

        val elapsedMs = System.currentTimeMillis() - startedAt
        val okFlag = outcome.resultJson.optBoolean("ok", !outcome.isError)
        val changedFlag = outcome.resultJson.optBoolean("screen_changed", false)
        val errText = outcome.resultJson.optString("error").take(120)
        val errPart = if (errText.isNotEmpty()) " err=\"$errText\"" else ""
        Log.i(
            TAG,
            "Tool ${request.name} done -> ok=$okFlag changed=$changedFlag img=${outcome.inlineJpegBytes != null} (${elapsedMs}ms)$errPart"
        )
        outcome
    }

    private fun isPrivacyShieldActive(a11y: SkyPilotAccessibilityService?): Pair<Boolean, String> {
        val visible = a11y?.getAllVisibleAppPackages().orEmpty()
        val custom = prefs.customProtectedPackages
        val shielded = visible.firstOrNull { SafetyGuard.isPrivacyShieldedPackage(it, custom) }
        if (shielded != null) return true to shielded
        val fg = a11y?.trueForegroundPackage?.ifBlank { a11y.lastForegroundPackage }.orEmpty()
        if (fg.isNotEmpty() && SafetyGuard.isPrivacyShieldedPackage(fg, custom)) return true to fg
        return false to ""
    }

    private suspend fun enforceTapTargetConfirmation(
        req: ToolCallRequest,
        targetLabel: String,
        targetResId: String,
        a11y: SkyPilotAccessibilityService?
    ): ToolCallOutcome? {
        val fg = a11y?.refreshTrueForegroundPackage().orEmpty().ifBlank { a11y?.lastForegroundPackage.orEmpty() }
        val decision = SafetyGuard.evaluateTapTarget(
            targetLabel = targetLabel,
            targetResId = targetResId,
            targetPackage = fg,
            trustLevel = prefs.trustLevel,
            langCode = prefs.uiLanguage
        )
        if (decision.decision == SafetyGuard.DecisionType.REQUIRE_CONFIRMATION) {
            val userOutcome = onRequestConfirmation(decision.titleArabic, decision.summaryArabic, decision.destructive)
            if (userOutcome != FloatingHudController.ConfirmationOutcome.APPROVED_TOUCH &&
                userOutcome != FloatingHudController.ConfirmationOutcome.APPROVED_VOICE
            ) {
                return ToolCallOutcome(
                    callId = req.callId,
                    name = req.name,
                    isError = true,
                    resultJson = JSONObject()
                        .put("ok", false)
                        .put("confirmation_cancelled", true)
                        .put("status", userOutcome.name.lowercase())
                        .put("error", "User declined confirming sensitive button tap (${decision.titleArabic}).")
                )
            }
        }
        return null
    }

    /**
     * Captures a fresh, flicker-free annotated JPEG immediately after a visual tool executes,
     * so the model ALWAYS sees the actual result of every tap, swipe, typing, or app launch.
     * Automatically suppresses screen capture when a Privacy-Shielded app (banking/2FA/vault/SkyPilot) is visible.
     */
    private suspend fun capturePostActionFrame(snap: ScreenSnapshot?): ByteArray? {
        if (!unlockManager.isScreenOn()) return null
        val a11y = SkyPilotAccessibilityService.instance
        if (isPrivacyShieldActive(a11y).first) return null
        val jpeg = withTimeoutOrNull(1_800L) {
            val bmp = a11y?.captureScreenSmart(onHudHideForCapture) ?: run {
                if (!ShizukuBridge.isReady()) return@withTimeoutOrNull null
                onHudHideForCapture(true)
                delay(35)
                try { ShizukuBridge.captureScreenBitmap() } finally { onHudHideForCapture(false) }
            } ?: return@withTimeoutOrNull null
            try {
                ScreenAnnotator.encodeFrame(
                    source = bmp,
                    snapshot = snap,
                    drawSetOfMarks = prefs.setOfMarksOverlay,
                    redactSensitiveFields = prefs.privacyBlurEnabled
                )
            } finally {
                bmp.recycle()
            }
        }
        if (jpeg != null) {
            onToolVisualFrameSent()
        }
        return jpeg
    }

    suspend fun captureCurrentFrameForStream(): Pair<ByteArray?, ScreenSnapshot?> = withContext(Dispatchers.IO) {
        if (!unlockManager.isScreenOn()) return@withContext null to null
        val a11y = SkyPilotAccessibilityService.instance
        if (isPrivacyShieldActive(a11y).first) return@withContext null to null
        val snap = a11y?.extractSnapshot()

        val bmp = a11y?.captureScreenSmart(onHudHideForCapture) ?: run {
            onHudHideForCapture(true)
            delay(35)
            try { ShizukuBridge.captureScreenBitmap() } finally { onHudHideForCapture(false) }
        }
        if (bmp == null) return@withContext null to snap
        val jpeg = try {
            ScreenAnnotator.encodeFrame(
                source = bmp,
                snapshot = snap,
                drawSetOfMarks = prefs.setOfMarksOverlay,
                redactSensitiveFields = prefs.privacyBlurEnabled
            )
        } finally {
            bmp.recycle()
        }
        jpeg to snap
    }

    private fun captureThumbFromBitmap(bmp: Bitmap?, snap: ScreenSnapshot?): String {
        if (bmp == null) return ""
        return try {
            // Always redact sensitive password/OTP boxes on saved mission thumbnails regardless of live toggle
            val bytes = ScreenAnnotator.createThumbnailJpeg(bmp, snap)
            historyStore.saveEncryptedThumbnail(bytes)
        } catch (_: Throwable) {
            ""
        }
    }

    private suspend fun handleSeeScreen(req: ToolCallRequest): ToolCallOutcome {
        val includeImg = req.arguments.optBoolean("include_image", true)
        val screenOn = unlockManager.isScreenOn()
        val locked = unlockManager.isDeviceLocked()
        val a11y = SkyPilotAccessibilityService.instance

        if (!screenOn) {
            return okOutcome(
                req,
                JSONObject()
                    .put("screen_on", false)
                    .put("locked", locked)
                    .put("hint", "Screen is OFF. Call wake_and_unlock first.")
            )
        }

        val (shielded, shieldedPkg) = isPrivacyShieldActive(a11y)
        if (shielded) {
            return okOutcome(
                req,
                JSONObject()
                    .put("screen_on", true)
                    .put("locked", locked)
                    .put("privacy_shield_active", true)
                    .put("protected_package", shieldedPkg)
                    .put("elements", JSONArray())
                    .put("screenshot_attached", false)
                    .put("note", "Privacy Shield suppressed screen capture and UI text because a protected app ($shieldedPkg) is visible.")
            )
        }

        val snap = a11y?.extractSnapshot()
        var jpeg: ByteArray? = null
        var thumbId = ""
        if (includeImg) {
            val bmp = a11y?.captureScreenSmart(onHudHideForCapture) ?: run {
                onHudHideForCapture(true)
                delay(35)
                try { ShizukuBridge.captureScreenBitmap() } finally { onHudHideForCapture(false) }
            }
            if (bmp != null) {
                try {
                    jpeg = ScreenAnnotator.encodeFrame(
                        source = bmp,
                        snapshot = snap,
                        drawSetOfMarks = prefs.setOfMarksOverlay,
                        redactSensitiveFields = prefs.privacyBlurEnabled
                    )
                    thumbId = captureThumbFromBitmap(bmp, snap)
                } finally {
                    bmp.recycle()
                }
            }
        }

        lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "see_screen",
                AppStrings.stepSummaryLabel("see_screen", "", prefs.uiLanguage),
                verified = true,
                thumbnailId = thumbId
            )
        )

        val result = (snap?.toSummaryJson() ?: JSONObject().put("elements", JSONArray()))
            .put("screen_on", true)
            .put("locked", locked)
            .put("accessibility_connected", a11y != null)
            .put("shizuku_ready", ShizukuBridge.isReady())
            .put("screenshot_attached", jpeg != null)

        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            resultJson = result,
            isError = false,
            inlineJpegBytes = jpeg
        )
    }

    private fun handleReadScreenText(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val (shielded, shieldedPkg) = isPrivacyShieldActive(a11y)
        if (shielded) {
            return okOutcome(
                req,
                JSONObject()
                    .put("ok", true)
                    .put("privacy_shield_active", true)
                    .put("package", shieldedPkg)
                    .put("char_count", 0)
                    .put("text", "")
                    .put("note", "Privacy Shield suppressed screen text inside protected app ($shieldedPkg).")
            )
        }
        val fullText = a11y.readFullScreenText()
        onStepRecorded(
            MissionStepSummary(
                "read_screen_text",
                AppStrings.stepSummaryLabel("read_screen_text", "", prefs.uiLanguage),
                verified = fullText.isNotEmpty()
            )
        )
        return okOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("package", a11y.trueForegroundPackage.ifBlank { a11y.lastForegroundPackage })
                .put("char_count", fullText.length)
                .put("text", fullText)
        )
    }

    private fun handleUpdatePlan(req: ToolCallRequest): ToolCallOutcome {
        val raw = req.arguments.optString("steps_csv").trim()
        val activeIdx = req.arguments.optInt("active_index", 0)
        val parts = raw.split("|", "\n").map { it.trim() }.filter { it.isNotEmpty() }.take(8)
        val steps = parts.mapIndexed { idx, title ->
            val st = when {
                idx < activeIdx -> PlanStep.Status.DONE
                idx == activeIdx -> PlanStep.Status.ACTIVE
                else -> PlanStep.Status.PENDING
            }
            PlanStep(title = title, status = st)
        }
        AgentStateStore.update { it.copy(planSteps = steps) }
        return okOutcome(req, JSONObject().put("ok", true).put("steps_count", steps.size))
    }

    private suspend fun handleTapElement(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")

        val requestedEpoch = req.arguments.optLong("epoch", -1L).takeIf { it > 0L }
        val snap = a11y.getSnapshotByEpoch(requestedEpoch) ?: a11y.extractSnapshot()

        val id = req.arguments.optInt("id", -1)
        val expectedLabel = req.arguments.optString("expected_label").trim()
        val longPress = req.arguments.optBoolean("long_press", false)
        var el = snap.elements.firstOrNull { it.id == id }
        var autoRecoveredByLabel = false
        var driftedOriginalLabel = ""

        // Verify expected_label against the element at `id`; if IDs shifted, auto-heal via live tree!
        if (expectedLabel.isNotEmpty()) {
            val actualMatchesExpected = el != null && (
                UiTreeExtractor.labelMatchScore(el.primaryLabel(), expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(el.contentDesc, expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(el.text, expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(expectedLabel, el.primaryLabel()) > 0
                )
            if (!actualMatchesExpected) {
                driftedOriginalLabel = el?.primaryLabel().orEmpty()
                val liveMatches = a11y.findElementsByText(expectedLabel, exact = false)
                if (liveMatches.isNotEmpty()) {
                    el = liveMatches.first()
                    autoRecoveredByLabel = true
                    Log.i(TAG, "tap_element id=$id drifted ('$driftedOriginalLabel' != '$expectedLabel'); auto-recovered -> '${el.primaryLabel()}'")
                } else {
                    val freshSnap = a11y.extractSnapshot()
                    val freshJpeg = capturePostActionFrame(freshSnap)
                    lastDeliveredSnap = freshSnap
                    return ToolCallOutcome(
                        callId = req.callId,
                        name = req.name,
                        isError = true,
                        inlineJpegBytes = freshJpeg,
                        resultJson = JSONObject()
                            .put("ok", false)
                            .put("error", "Element id=$id is now '$driftedOriginalLabel' (expected '$expectedLabel') and '$expectedLabel' was not found on screen. Inspect the fresh screenshot and screen_now.")
                            .put("screenshot_attached", freshJpeg != null)
                            .put("screen_now", freshSnap.toSummaryJson())
                    )
                }
            }
        }

        if (el == null) {
            val freshSnap = a11y.extractSnapshot()
            val freshJpeg = capturePostActionFrame(freshSnap)
            lastDeliveredSnap = freshSnap
            return ToolCallOutcome(
                callId = req.callId,
                name = req.name,
                isError = true,
                inlineJpegBytes = freshJpeg,
                resultJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Element id=$id not found in snapshot epoch=${snap.epoch} (${snap.elements.size} elements). Use the fresh screen_now below or tap_text.")
                    .put("screenshot_attached", freshJpeg != null)
                    .put("screen_now", freshSnap.toSummaryJson())
            )
        }

        enforceTapTargetConfirmation(req, el.primaryLabel(), el.viewId, a11y)?.let { return it }

        val (cx, cy) = el.safeTapPoint(snap.screenWidth, snap.screenHeight)

        // Pre-Tap visual aiming reticle (140ms) before touching
        if (prefs.aimReticleEnabled) {
            onPreTapAim(cx.toFloat(), cy.toFloat(), el.primaryLabel())
            delay(140)
        }

        var ok = if (prefs.preferShizuku && ShizukuBridge.isReady() && !longPress) {
            ShizukuBridge.tap(cx, cy) || a11y.tapPx(cx.toFloat(), cy.toFloat())
        } else {
            a11y.tapPx(cx.toFloat(), cy.toFloat(), if (longPress) 750L else 60L)
        }

        delay(320)
        var afterSnap = a11y.extractSnapshot()
        var changed = afterSnap.structuralHash != snap.structuralHash
        var usedFallbackClick = false

        // Self-healing fallback: if coordinate tap didn't change UI, try Accessibility ACTION_CLICK on node bounds
        if (!changed && !longPress) {
            if (a11y.performClickOnBounds(el.boundsPx, false)) {
                usedFallbackClick = true
                ok = true
                delay(260)
                afterSnap = a11y.extractSnapshot()
                changed = afterSnap.structuralHash != snap.structuralHash
            }
        }

        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = afterSnap.toDiffJson(lastDeliveredSnap)
        lastDeliveredSnap = afterSnap

        onStepRecorded(
            MissionStepSummary(
                toolName = "tap_element",
                arabicLabel = AppStrings.stepSummaryLabel("tap_element", el.primaryLabel().take(24), prefs.uiLanguage),
                targetResId = el.viewId.substringAfterLast('/'),
                targetLabel = el.primaryLabel(),
                argsJson = req.arguments.toString(),
                verified = ok && changed
            )
        )

        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok && changed)
                .put("tapped_id", id)
                .put("used_epoch", snap.epoch)
                .put("label", el.primaryLabel())
                .put("auto_recovered_by_label", autoRecoveredByLabel)
                .apply { if (autoRecoveredByLabel && driftedOriginalLabel.isNotEmpty()) put("drifted_id_label", driftedOriginalLabel) }
                .put("used_fallback_click", usedFallbackClick)
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    private suspend fun handleTapText(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val query = req.arguments.optString("text").trim()
        if (query.isEmpty()) return errorOutcome(req, "Missing text parameter for tap_text.")
        val exact = req.arguments.optBoolean("exact", false)
        val occurrence = req.arguments.optInt("occurrence", 0).coerceAtLeast(0)
        val longPress = req.arguments.optBoolean("long_press", false)

        val beforeSnap = a11y.lastSnapshot ?: a11y.extractSnapshot()
        val matches = a11y.findElementsByText(query, exact = exact)
        if (matches.isEmpty()) {
            val freshSnap = a11y.extractSnapshot()
            val freshJpeg = capturePostActionFrame(freshSnap)
            lastDeliveredSnap = freshSnap
            val nearby = freshSnap.elements.map { it.primaryLabel() }.filter { it.isNotBlank() }.distinct().take(16)
            return ToolCallOutcome(
                callId = req.callId,
                name = req.name,
                isError = true,
                inlineJpegBytes = freshJpeg,
                resultJson = JSONObject()
                    .put("ok", false)
                    .put("error", "No visible element matching '$query' found on screen. Inspect the fresh screenshot and visible labels.")
                    .put("visible_sample", JSONArray(nearby))
                    .put("screenshot_attached", freshJpeg != null)
                    .put("screen_now", freshSnap.toSummaryJson())
            )
        }

        val el = matches.getOrElse(occurrence) { matches.first() }
        enforceTapTargetConfirmation(req, el.primaryLabel(), el.viewId, a11y)?.let { return it }
        val (screenW, screenH) = a11y.getScreenDimensions()
        val (cx, cy) = el.safeTapPoint(screenW, screenH)

        if (prefs.aimReticleEnabled) {
            onPreTapAim(cx.toFloat(), cy.toFloat(), el.primaryLabel())
            delay(130)
        }

        var ok = if (prefs.preferShizuku && ShizukuBridge.isReady() && !longPress) {
            ShizukuBridge.tap(cx, cy) || a11y.tapPx(cx.toFloat(), cy.toFloat())
        } else {
            a11y.tapPx(cx.toFloat(), cy.toFloat(), if (longPress) 750L else 60L)
        }

        delay(320)
        var afterSnap = a11y.extractSnapshot()
        var changed = afterSnap.structuralHash != beforeSnap.structuralHash
        var usedFallbackClick = false

        if (!changed && !longPress) {
            if (a11y.performClickOnBounds(el.boundsPx, false)) {
                usedFallbackClick = true
                ok = true
                delay(260)
                afterSnap = a11y.extractSnapshot()
                changed = afterSnap.structuralHash != beforeSnap.structuralHash
            }
        }

        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = afterSnap.toDiffJson(lastDeliveredSnap)
        lastDeliveredSnap = afterSnap

        onStepRecorded(
            MissionStepSummary(
                toolName = "tap_text",
                arabicLabel = AppStrings.stepSummaryLabel("tap_text", el.primaryLabel().take(24), prefs.uiLanguage),
                targetResId = el.viewId.substringAfterLast('/'),
                targetLabel = el.primaryLabel(),
                argsJson = req.arguments.toString(),
                verified = ok && changed
            )
        )

        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok && changed)
                .put("query", query)
                .put("matched_label", el.primaryLabel())
                .put("match_count", matches.size)
                .put("tapped_norm", "(${el.normCenterX},${el.normCenterY})")
                .put("used_fallback_click", usedFallbackClick)
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    private suspend fun handleTap(req: ToolCallRequest): ToolCallOutcome {
        val xNorm = req.arguments.optInt("x", -1)
        val yNorm = req.arguments.optInt("y", -1)
        if (xNorm !in 0..1000 || yNorm !in 0..1000) {
            return errorOutcome(req, "Coordinates must be in 0..1000.")
        }
        val a11y = SkyPilotAccessibilityService.instance
        val (xPx, yPx) = a11y?.normToPx(xNorm, yNorm) ?: ((xNorm * 1080) / 1000 to (yNorm * 2400) / 1000)
        val snapForGuard = a11y?.lastSnapshot ?: a11y?.extractSnapshot()
        val hitEl = snapForGuard?.elements?.firstOrNull { it.boundsPx.contains(xPx, yPx) }
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        val beforeHash = a11y?.lastSnapshot?.structuralHash ?: 0

        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(150)
        }

        val ok = when {
            prefs.preferShizuku && ShizukuBridge.isReady() ->
                ShizukuBridge.tap(xPx, yPx) || (a11y?.tapPx(xPx.toFloat(), yPx.toFloat()) == true)
            a11y != null -> a11y.tapPx(xPx.toFloat(), yPx.toFloat())
            else -> return errorOutcome(req, "Neither Accessibility nor Shizuku is active.")
        }

        delay(320)
        val afterSnap = a11y?.extractSnapshot()
        val changed = afterSnap != null && afterSnap.structuralHash != beforeHash
        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = afterSnap?.toDiffJson(lastDeliveredSnap)
        if (afterSnap != null) lastDeliveredSnap = afterSnap

        onStepRecorded(
            MissionStepSummary(
                "tap",
                AppStrings.stepSummaryLabel("tap", "$xNorm,$yNorm", prefs.uiLanguage),
                argsJson = req.arguments.toString(),
                verified = ok && changed
            )
        )

        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok && changed)
                .put("tapped_norm", "($xNorm,$yNorm)")
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (payload != null) put("screen_now", payload) },
            postJpeg
        )
    }

    private suspend fun handleDoubleTap(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val xNorm = req.arguments.optInt("x", 500)
        val yNorm = req.arguments.optInt("y", 500)
        val (xPx, yPx) = a11y.normToPx(xNorm, yNorm)
        val hitEl = (a11y.lastSnapshot ?: a11y.extractSnapshot()).elements.firstOrNull { it.boundsPx.contains(xPx, yPx) }
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(140)
        }
        val ok = a11y.doubleTapPx(xPx.toFloat(), yPx.toFloat())
        delay(280)
        val after = a11y.extractSnapshot()
        val postJpeg = capturePostActionFrame(after)
        val payload = after.toDiffJson(lastDeliveredSnap)
        lastDeliveredSnap = after
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    private suspend fun handleLongPress(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val xNorm = req.arguments.optInt("x", 500)
        val yNorm = req.arguments.optInt("y", 500)
        val dur = req.arguments.optLong("duration_ms", 700L)
        val (xPx, yPx) = a11y.normToPx(xNorm, yNorm)
        val hitEl = (a11y.lastSnapshot ?: a11y.extractSnapshot()).elements.firstOrNull { it.boundsPx.contains(xPx, yPx) }
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(150)
        }
        val ok = a11y.tapPx(xPx.toFloat(), yPx.toFloat(), dur)
        delay(320)
        val after = a11y.extractSnapshot()
        val postJpeg = capturePostActionFrame(after)
        val payload = after.toDiffJson(lastDeliveredSnap)
        lastDeliveredSnap = after
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    private suspend fun handleSwipe(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
        val x1n = req.arguments.optInt("x1", 500)
        val y1n = req.arguments.optInt("y1", 700)
        val x2n = req.arguments.optInt("x2", 500)
        val y2n = req.arguments.optInt("y2", 300)
        val dur = req.arguments.optInt("duration_ms", 320).coerceIn(80, 2500)
        val beforeHash = a11y?.lastSnapshot?.structuralHash ?: 0

        val (x1, y1) = a11y?.normToPx(x1n, y1n) ?: (540 to 1600)
        val (x2, y2) = a11y?.normToPx(x2n, y2n) ?: (540 to 600)
        if (prefs.aimReticleEnabled) {
            onSwipeTrail(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
        }

        val ok = when {
            prefs.preferShizuku && ShizukuBridge.isReady() ->
                ShizukuBridge.swipe(x1, y1, x2, y2, dur) || (a11y?.swipePx(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur.toLong()) == true)
            a11y != null -> a11y.swipePx(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur.toLong())
            else -> return errorOutcome(req, "Neither Accessibility nor Shizuku is active.")
        }
        delay(340)
        val snap = a11y?.extractSnapshot()
        val changed = snap != null && snap.structuralHash != beforeHash
        val postJpeg = capturePostActionFrame(snap)
        val payload = snap?.toDiffJson(lastDeliveredSnap)
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "swipe",
                AppStrings.stepSummaryLabel("swipe", "", prefs.uiLanguage),
                verified = ok
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (payload != null) put("screen_now", payload) },
            postJpeg
        )
    }

    private suspend fun handleScroll(req: ToolCallRequest): ToolCallOutcome {
        val dir = req.arguments.optString("direction", "down").lowercase()
        val amount = req.arguments.optString("amount", "medium").lowercase()
        val span = when (amount) {
            "small" -> 260
            "large" -> 620
            else -> 440
        }
        val (x1, y1, x2, y2) = when (dir) {
            "down" -> Quad(500, 500 + span / 2, 500, 500 - span / 2)
            "up" -> Quad(500, 500 - span / 2, 500, 500 + span / 2)
            "right" -> Quad(500 + span / 2, 500, 500 - span / 2, 500)
            "left" -> Quad(500 - span / 2, 500, 500 + span / 2, 500)
            else -> Quad(500, 720, 500, 280)
        }
        val fake = ToolCallRequest(
            req.callId,
            "swipe",
            JSONObject().put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2).put("duration_ms", 340)
        )
        return handleSwipe(fake)
    }

    /**
     * 4-Level Unicode/Arabic/Darija Text Input Ladder (Zero Duplicate Submit):
     * 1. Accessibility ACTION_SET_TEXT (with read-back verification)
     * 2. Sensitive Clipboard (EXTRA_IS_SENSITIVE) + Accessibility ACTION_PASTE
     * 3. Shizuku KEYCODE_PASTE (279)
     * 4. Momentary SkyPilotImeService via Shizuku `ime set` + internal broadcast -> restores Samsung Keyboard
     */
    private suspend fun handleTypeText(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val text = req.arguments.optString("text")
        val elementId = req.arguments.optInt("element_id", -1)
        val epoch = req.arguments.optLong("epoch", -1L).takeIf { it > 0L }
        val clearFirst = req.arguments.optBoolean("clear_first", false)
        val submit = req.arguments.optBoolean("submit", false)

        val snap = a11y.getSnapshotByEpoch(epoch) ?: a11y.extractSnapshot()
        val tappedIsPassword = elementId > 0 && snap.elements.firstOrNull { it.id == elementId }?.isPassword == true
        val focusedIsPassword = snap.elements.firstOrNull { it.focused }?.isPassword == true
        if (elementId > 0) {
            snap.elements.firstOrNull { it.id == elementId }?.let { el ->
                val (cxPx, cyPx) = el.safeTapPoint(snap.screenWidth, snap.screenHeight)
                if (prefs.aimReticleEnabled) {
                    onPreTapAim(cxPx.toFloat(), cyPx.toFloat(), el.primaryLabel())
                    delay(120)
                }
                a11y.tapPx(cxPx.toFloat(), cyPx.toFloat(), 60L)
                delay(280)
            }
        }

        // Levels 1 & 2 via AccessibilityService (never submits twice!)
        val typeRes = a11y.typeIntoFocusedField(text, clearFirst, submit)
        var isSensitive = typeRes.isPassword || tappedIsPassword || focusedIsPassword || a11y.isFocusedFieldPassword()
        var ok = typeRes.ok
        var fieldNow = typeRes.fieldNow
        var alreadySubmitted = typeRes.submittedViaIme
        var methodUsed = if (ok) "accessibility" else "none"

        // Level 3: Sensitive Clipboard + Shizuku KEYCODE_PASTE (279) — NEVER use clipboard for password fields!
        if (!ok && !isSensitive && ShizukuBridge.isReady()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val previousClip = try { cm.primaryClip } catch (_: Throwable) { null }
            try {
                val clip = ClipData.newPlainText("SkyPilot", text).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                }
                cm.setPrimaryClip(clip)
                delay(80)
                if (ShizukuBridge.keyEvent(KeyEvent.KEYCODE_PASTE)) {
                    delay(220)
                    val checkSnap = a11y.extractSnapshot()
                    val focused = checkSnap.elements.firstOrNull { it.focused }
                    if (focused != null && focused.isPassword) {
                        isSensitive = true
                    }
                    val verifiedPaste = focused != null && (
                        text.isEmpty() ||
                            (isSensitive && focused.text.isNotEmpty()) ||
                            focused.text.contains(text.take(6))
                        )
                    if (verifiedPaste) {
                        ok = true
                        fieldNow = focused.text
                        methodUsed = "shizuku_paste"
                    }
                }
            } finally {
                try {
                    if (previousClip != null && previousClip.itemCount > 0) {
                        cm.setPrimaryClip(previousClip)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip()
                    }
                } catch (_: Throwable) {}
            }
        }

        // Level 4: Momentary SkyPilotImeService for full Arabic/Unicode injection in stubborn WebViews/games
        if (!ok && ShizukuBridge.isReady()) {
            val prevIme = ShizukuBridge.getCurrentIme()
            if (ShizukuBridge.setIme(SkyPilotImeService.COMPONENT_ID)) {
                try {
                    var waitedMs = 0L
                    while (!SkyPilotImeService.hasInputConnection() && waitedMs < 750L) {
                        delay(75L)
                        waitedMs += 75L
                    }
                    val beforeCommit = SkyPilotImeService.lastCommittedAtMs
                    val committed = SkyPilotImeService.commitTextInProcess(text, submit)
                    delay(200)
                    if (committed || SkyPilotImeService.lastCommittedAtMs > beforeCommit) {
                        ok = true
                        alreadySubmitted = submit
                        fieldNow = if (isSensitive) "[REDACTED]" else text
                        methodUsed = "mini_ime"
                    }
                } finally {
                    val restoreIme = if (prevIme.isNotBlank() && prevIme != "null" && prevIme != SkyPilotImeService.COMPONENT_ID) {
                        prevIme
                    } else {
                        ShizukuBridge.execShell("ime list -s", 3000).stdout
                            .lineSequence()
                            .map { it.trim() }
                            .firstOrNull { it.isNotEmpty() && it != SkyPilotImeService.COMPONENT_ID }
                            .orEmpty()
                    }
                    if (restoreIme.isNotBlank()) {
                        ShizukuBridge.setIme(restoreIme)
                    }
                }
            }
        }

        // Only send Shizuku Enter if submit was requested AND Accessibility/IME did NOT already submit!
        if (ok && submit && !alreadySubmitted && ShizukuBridge.isReady()) {
            delay(100)
            ShizukuBridge.keyEvent(KeyEvent.KEYCODE_ENTER)
            alreadySubmitted = true
        }

        delay(260)
        val afterSnap = a11y.extractSnapshot()
        val changed = afterSnap.structuralHash != snap.structuralHash
        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = afterSnap.toDiffJson(lastDeliveredSnap)
        lastDeliveredSnap = afterSnap

        val stepLabel = if (isSensitive) {
            AppStrings.forCode(prefs.uiLanguage).typingProtectedText
        } else {
            AppStrings.stepSummaryLabel("type_text", text.take(22), prefs.uiLanguage)
        }
        onStepRecorded(MissionStepSummary("type_text", stepLabel, verified = ok))

        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok)
                .put("method", methodUsed)
                .put("typed", if (isSensitive) "[REDACTED]" else text)
                .put("field_now", if (isSensitive) "[REDACTED]" else fieldNow)
                .put("submitted", alreadySubmitted)
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    // ---- 10 Fast-Path Direct Shortcuts ----

    private fun handleResolveContact(req: ToolCallRequest): ToolCallOutcome {
        val query = req.arguments.optString("query").trim()
        val matches = ContactResolver.resolve(context, query, prefs.getAllNotes(), limit = 8)
        val arr = JSONArray()
        matches.forEach { c ->
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("number", c.moroccanNormalized)
                    .put("raw_number", c.rawNumber)
                    .put("whatsapp_digits", c.whatsappDigits)
                    .put("score", c.score)
                    .put("source", c.source)
            )
        }
        return okOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("verified", matches.isNotEmpty())
                .put("count", arr.length())
                .put("contacts", arr)
        )
    }

    private suspend fun handleWhatsappSend(req: ToolCallRequest): ToolCallOutcome {
        val recipient = req.arguments.optString("recipient").trim()
        val message = req.arguments.optString("message").trim()
        val autoTapSend = req.arguments.optBoolean("auto_tap_send", true)
        if (recipient.isEmpty() || message.isEmpty()) {
            return errorOutcome(req, "Missing recipient or message.")
        }

        val matches = ContactResolver.resolve(context, recipient, prefs.getAllNotes(), limit = 3)
        val best = matches.firstOrNull()
            ?: return errorOutcome(req, "Contact '$recipient' not found in Contacts or Memory.")

        val digits = best.whatsappDigits
        if (digits.length < 8) {
            return errorOutcome(req, "Resolved contact '${best.name}' does not have a valid phone number (${best.rawNumber}).")
        }

        val encoded = URLEncoder.encode(message, "UTF-8")
        val waUri = Uri.parse("https://wa.me/$digits?text=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, waUri).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            context.startActivity(Intent(Intent.ACTION_VIEW, waUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        val a11y = SkyPilotAccessibilityService.instance
        var sentTapped = false
        var waErrorDialog: String? = null
        val waPackages = listOf("com.whatsapp", "com.whatsapp.w4b")

        if (a11y != null) {
            // Poll up to 4.5s while WhatsApp transitions DeepLink -> ContactPicker -> Conversation
            val deadline = System.currentTimeMillis() + 4_500L
            delay(500)
            while (System.currentTimeMillis() < deadline) {
                val curPkg = a11y.refreshTrueForegroundPackage()
                val inWa = waPackages.any { curPkg.equals(it, ignoreCase = true) }
                if (inWa) {
                    val errHit = a11y.findVisibleTextContaining(
                        listOf("isn't on whatsapp", "not on whatsapp", "ليس على واتساب", "غير مسجل على واتساب", "n'est pas sur whatsapp"),
                        packageFilter = curPkg
                    )
                    if (errHit != null) {
                        waErrorDialog = errHit
                        break
                    }
                    val sendNode = a11y.findNodeByResourceOrLabel("send", "إرسال", curPkg)
                        ?: a11y.findNodeByResourceOrLabel("send", "Send", curPkg)
                        ?: a11y.findNodeByResourceOrLabel("send", "Envoyer", curPkg)
                    if (sendNode != null) {
                        if (!autoTapSend) {
                            break
                        }
                        delay(180)
                        val rect = android.graphics.Rect()
                        sendNode.getBoundsInScreen(rect)
                        if (prefs.aimReticleEnabled) {
                            val aimLabel = sendNode.text?.toString()?.takeIf { it.isNotBlank() } ?: "Send"
                            onPreTapAim(rect.centerX().toFloat(), rect.centerY().toFloat(), aimLabel)
                            delay(130)
                        }
                        val tapped = sendNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) ||
                            a11y.tapPx(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
                        delay(450)
                        sentTapped = tapped
                        break
                    }
                }
                delay(250)
            }
        } else {
            delay(1500)
        }

        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        if (snap != null) lastDeliveredSnap = snap
        val success = waErrorDialog == null && (sentTapped || !autoTapSend)

        onStepRecorded(
            MissionStepSummary(
                toolName = "whatsapp_send",
                arabicLabel = AppStrings.stepSummaryLabel("whatsapp_send", best.name, prefs.uiLanguage),
                targetLabel = best.name,
                argsJson = JSONObject().put("recipient", best.name).put("message_len", message.length).toString(),
                verified = success
            )
        )

        val result = JSONObject()
            .put("ok", success)
            .put("verified", success)
            .put("resolved_name", best.name)
            .put("number", best.moroccanNormalized)
            .put("send_tapped", sentTapped)
            .put("screenshot_attached", postJpeg != null)
            .apply {
                if (waErrorDialog != null) put("error", "WhatsApp reported: $waErrorDialog")
                else if (autoTapSend && !sentTapped) {
                    put("error", "WhatsApp opened, but the Send button did not appear within 4.5s. Inspect the attached screenshot to tap Send or resolve the prompt.")
                }
                if (snap != null) put("screen_now", snap.toSummaryJson())
            }

        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            resultJson = result,
            isError = !success,
            inlineJpegBytes = postJpeg
        )
    }

    private suspend fun handleToggleSetting(req: ToolCallRequest): ToolCallOutcome {
        val setting = req.arguments.optString("setting").lowercase()
        val enabled = req.arguments.optBoolean("enabled", true)
        val stateInt = if (enabled) 1 else 0
        val enableWord = if (enabled) "enable" else "disable"

        var ok = false
        var note = ""
        if (ShizukuBridge.isReady()) {
            val res = when (setting) {
                "wifi" -> ShizukuBridge.execShell("svc wifi $enableWord")
                "bluetooth" -> ShizukuBridge.execShell("svc bluetooth $enableWord")
                "dnd" -> ShizukuBridge.execShell("cmd notification set_dnd ${if (enabled) "priority" else "off"}")
                "airplane" -> ShizukuBridge.execShell("cmd connectivity airplane-mode $enableWord")
                "auto_rotate" -> ShizukuBridge.execShell("settings put system accelerometer_rotation $stateInt")
                "battery_saver" -> ShizukuBridge.execShell("settings put global low_power $stateInt")
                else -> return errorOutcome(req, "Unsupported setting: $setting")
            }
            ok = res.isSuccess
            note = if (ok) "Applied directly via Shizuku" else res.stderr
        }

        if (!ok) {
            val panelAction = when (setting) {
                "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS
                "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "dnd" -> Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
                "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
                "auto_rotate" -> Settings.ACTION_DISPLAY_SETTINGS
                "battery_saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                else -> Settings.ACTION_SETTINGS
            }
            context.startActivity(Intent(panelAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            delay(400)
            note = "Opened Settings panel (Shizuku fallback)"
            ok = true
        }

        val stateLbl = when (AppStrings.resolveEffectiveCode(prefs.uiLanguage)) {
            "ar" -> if (enabled) "تشغيل" else "إيقاف"
            "fr" -> if (enabled) "activé" else "désactivé"
            else -> if (enabled) "on" else "off"
        }
        onStepRecorded(
            MissionStepSummary(
                "toggle_setting",
                AppStrings.stepSummaryLabel("toggle_setting", "$setting ($stateLbl)", prefs.uiLanguage),
                verified = ok
            )
        )
        return okOutcome(req, JSONObject().put("ok", ok).put("verified", ok).put("setting", setting).put("enabled", enabled).put("note", note))
    }

    private suspend fun handleNavigateTo(req: ToolCallRequest): ToolCallOutcome {
        val dest = req.arguments.optString("destination").trim()
        val mode = req.arguments.optString("mode", "driving").lowercase()
        if (dest.isEmpty()) return errorOutcome(req, "Missing destination.")
        val encoded = Uri.encode(dest)
        val uri = if (mode == "search") {
            Uri.parse("geo:0,0?q=$encoded")
        } else {
            val modeCode = when (mode) {
                "walking" -> "w"
                "transit" -> "r"
                else -> "d"
            }
            Uri.parse("google.navigation:q=$encoded&mode=$modeCode")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        delay(800)
        val a11y = SkyPilotAccessibilityService.instance
        a11y?.waitForForegroundPackage("com.google.android.apps.maps", 2_500L)
        delay(300)
        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "navigate_to",
                AppStrings.stepSummaryLabel("navigate_to", dest, prefs.uiLanguage),
                verified = true
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("destination", dest)
                .put("mode", mode)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    private fun resolveInstalledPackage(candidates: List<String>): String? {
        val pm = context.packageManager
        return candidates.firstOrNull { pkg ->
            try { pm.getLaunchIntentForPackage(pkg) != null } catch (_: Throwable) { false }
        }
    }

    private suspend fun handlePlayMedia(req: ToolCallRequest): ToolCallOutcome {
        val query = req.arguments.optString("query").trim()
        val app = req.arguments.optString("app", "youtube").lowercase()
        if (query.isEmpty()) return errorOutcome(req, "Missing media query.")
        val encoded = URLEncoder.encode(query, "UTF-8")

        val ytPkg = resolveInstalledPackage(
            listOf("com.android.youtube.premium", "com.google.android.youtube")
        )
        val targetPkg: String?
        val intent = when (app) {
            "spotify" -> {
                targetPkg = "com.spotify.music"
                Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded"))
            }
            "ytmusic" -> {
                targetPkg = "com.google.android.apps.youtube.music"
                Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=$encoded")).apply {
                    setPackage(targetPkg)
                }
            }
            else -> {
                targetPkg = ytPkg ?: "com.google.android.youtube"
                Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(targetPkg)
                    putExtra("query", query)
                }
            }
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        val a11y = SkyPilotAccessibilityService.instance
        if (!targetPkg.isNullOrBlank()) {
            a11y?.waitForForegroundPackage(targetPkg, 3_000L)
        } else {
            delay(850)
        }
        delay(450)
        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "play_media",
                AppStrings.stepSummaryLabel("play_media", query.take(24), prefs.uiLanguage),
                verified = true
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("query", query)
                .put("app", app)
                .put("package", targetPkg.orEmpty())
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    private fun handleCalendarAdd(req: ToolCallRequest): ToolCallOutcome {
        val title = req.arguments.optString("title").trim()
        if (title.isEmpty()) return errorOutcome(req, "Missing event title.")
        val startMs = req.arguments.optLong("start_epoch_ms", 0L).let {
            if (it > 0L) it else System.currentTimeMillis() + 3_600_000L
        }
        val durationMin = req.arguments.optInt("duration_minutes", 60).coerceIn(5, 1440)
        val endMs = startMs + durationMin * 60_000L
        val location = req.arguments.optString("location")
        val description = req.arguments.optString("description")

        val hasWrite = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        if (hasWrite) {
            try {
                val calendarId = resolveWritableCalendarId()
                if (calendarId != null) {
                    val values = ContentValues().apply {
                        put(CalendarContract.Events.DTSTART, startMs)
                        put(CalendarContract.Events.DTEND, endMs)
                        put(CalendarContract.Events.TITLE, title)
                        put(CalendarContract.Events.DESCRIPTION, description)
                        put(CalendarContract.Events.EVENT_LOCATION, location)
                        put(CalendarContract.Events.CALENDAR_ID, calendarId)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    }
                    val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                    if (uri != null) {
                        onStepRecorded(
                            MissionStepSummary(
                                "calendar_add",
                                AppStrings.stepSummaryLabel("calendar_add", title, prefs.uiLanguage),
                                verified = true
                            )
                        )
                        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("inserted_directly", true).put("calendar_id", calendarId).put("title", title))
                    }
                }
            } catch (_: Throwable) {}
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        onStepRecorded(
            MissionStepSummary(
                "calendar_add",
                AppStrings.stepSummaryLabel("calendar_add", title, prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("inserted_directly", false).put("title", title))
    }

    private fun resolveWritableCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val selectionArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        val sortOrder = "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars.VISIBLE} DESC, ${CalendarContract.Calendars._ID} ASC"
        return try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun handleShareScreenshot(req: ToolCallRequest): ToolCallOutcome {
        val targetApp = req.arguments.optString("target_app").trim().lowercase()
        val caption = req.arguments.optString("caption").trim()
        val a11y = SkyPilotAccessibilityService.instance
        val (shielded, shieldedPkg) = isPrivacyShieldActive(a11y)
        if (shielded) {
            return errorOutcome(req, "Cannot share screenshot while protected app ($shieldedPkg) is visible.")
        }

        val snap = a11y?.extractSnapshot()
        val bmp = a11y?.captureScreenSmart(onHudHideForCapture) ?: ShizukuBridge.captureScreenBitmap()
            ?: return errorOutcome(req, "Could not capture screenshot.")

        val shareDir = File(context.cacheDir, "shared_shots").apply { mkdirs() }
        // Prune prior temporary screenshots so old captures never linger in cache
        shareDir.listFiles()?.forEach { old -> try { old.delete() } catch (_: Throwable) {} }
        val file = File(shareDir, "skypilot_shot_${System.currentTimeMillis()}.png")
        val redacted = try {
            ScreenAnnotator.redactBitmapCopy(bmp, snap)
        } finally {
            bmp.recycle()
        }
        try {
            FileOutputStream(file).use { out -> redacted.compress(Bitmap.CompressFormat.PNG, 95, out) }
        } finally {
            redacted.recycle()
        }

        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val pkg = when {
            targetApp.contains("whats") || targetApp.contains("واتس") -> "com.whatsapp"
            targetApp.contains("tele") || targetApp.contains("تلغ") -> "org.telegram.messenger"
            targetApp.contains("gmail") || targetApp.contains("جيميل") -> "com.google.android.gm"
            else -> null
        }

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            if (caption.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, caption)
            if (pkg != null) setPackage(pkg)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(send)
        } catch (_: Throwable) {
            val chooser = Intent.createChooser(
                send.setPackage(null),
                AppStrings.stepSummaryLabel("share_screenshot", "", prefs.uiLanguage)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }
        delay(500)
        onStepRecorded(
            MissionStepSummary(
                "share_screenshot",
                AppStrings.stepSummaryLabel("share_screenshot", "", prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("target_app", targetApp.ifBlank { "chooser" }))
    }

    private fun handleReadDocument(req: ToolCallRequest): ToolCallOutcome {
        val uri = DocumentAnalyzer.lastSharedUri
            ?: return errorOutcome(req, "No PDF or image has been shared to SkyPilot yet. Use Android's Share menu -> SkyPilot.")
        val question = req.arguments.optString("question").ifBlank {
            DocumentAnalyzer.defaultQuestionForLanguage(prefs.uiLanguage)
        }
        val (ok, summary) = DocumentAnalyzer.analyzeUri(context, prefs.apiKey, uri, DocumentAnalyzer.lastSharedMimeType, question)
        onStepRecorded(
            MissionStepSummary(
                "read_document",
                AppStrings.stepSummaryLabel("read_document", DocumentAnalyzer.lastSharedName, prefs.uiLanguage),
                verified = ok
            )
        )
        return if (ok) {
            okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("document_name", DocumentAnalyzer.lastSharedName).put("summary", summary))
        } else {
            errorOutcome(req, summary)
        }
    }

    private suspend fun handleOpenSettingsPage(req: ToolCallRequest): ToolCallOutcome {
        val page = req.arguments.optString("page", "main").lowercase()
        val pkg = req.arguments.optString("package_name").trim()

        val intent = when (page) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "notifications" -> if (pkg.isNotEmpty()) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
            "apps" -> if (pkg.isNotEmpty()) {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            } else {
                Intent(Settings.ACTION_APPLICATION_SETTINGS)
            }
            "storage" -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "developer" -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
        delay(650)
        val snap = SkyPilotAccessibilityService.instance?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "open_settings_page",
                AppStrings.stepSummaryLabel("open_settings_page", page, prefs.uiLanguage),
                verified = true
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("page", page)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    // ---- Existing Core Tools (upgraded with verified + diff + Shizuku UserService) ----

    private suspend fun handlePressKey(req: ToolCallRequest): ToolCallOutcome {
        val key = req.arguments.optString("key").lowercase()
        val a11y = SkyPilotAccessibilityService.instance
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val ok = when (key) {
            "volume_up" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                true
            }
            "volume_down" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                true
            }
            "media_play_pause" -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "media_next" -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            "media_previous" -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "enter" -> if (ShizukuBridge.isReady()) ShizukuBridge.keyEvent(66) else false
            "delete" -> if (ShizukuBridge.isReady()) ShizukuBridge.keyEvent(67) else false
            else -> {
                val a11yOk = a11y?.performSystemKey(key) == true
                if (!a11yOk && ShizukuBridge.isReady()) {
                    val code = when (key) {
                        "back" -> 4
                        "home" -> 3
                        "recents" -> 187
                        "lock_screen" -> 223
                        else -> -1
                    }
                    if (code > 0) ShizukuBridge.keyEvent(code) else false
                } else a11yOk
            }
        }
        delay(280)
        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        val payload = snap?.toDiffJson(lastDeliveredSnap)
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "press_key",
                AppStrings.stepSummaryLabel("press_key", key, prefs.uiLanguage),
                verified = ok
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok)
                .put("key", key)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (payload != null) put("screen_now", payload) },
            postJpeg
        )
    }

    private fun dispatchMediaKey(audio: AudioManager, keyCode: Int): Boolean {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true
    }

    private suspend fun handleOpenApp(req: ToolCallRequest): ToolCallOutcome {
        val rawQuery = req.arguments.optString("query").trim()
        if (rawQuery.isEmpty()) return errorOutcome(req, "Missing app query.")
        val normalized = resolveAppQueryAlias(rawQuery)

        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val allApps = pm.queryIntentActivities(launcherIntent, 0)
            .map { ri ->
                val pkg = ri.activityInfo.packageName
                val lbl = ri.loadLabel(pm).toString().trim()
                Triple(ri, pkg, lbl)
            }
            .distinctBy { it.second }

        val ranked = allApps.mapNotNull { entry ->
            val (_, pkg, lbl) = entry
            val pkgLower = pkg.lowercase()
            val lblNorm = UiTreeExtractor.normalizeSearchText(lbl)
            val score = when {
                pkgLower == normalized -> 100
                lblNorm == normalized -> 96
                UiTreeExtractor.labelMatchScore(lbl, normalized) >= 88 -> 88
                lblNorm.contains(normalized) -> 76
                pkgLower.contains(normalized.replace(" ", "")) -> 68
                else -> 0
            }
            if (score > 0) score to entry else null
        }.sortedWith(
            compareByDescending<Pair<Int, Triple<android.content.pm.ResolveInfo, String, String>>> { it.first }
                .thenBy { it.second.third.length }
        )

        if (ranked.isEmpty()) {
            val sample = allApps.map { it.third }.sorted().take(24)
            return errorOutcome(
                req,
                "App '$rawQuery' (resolved='$normalized') not found. Call list_apps or pick from installed apps: ${sample.joinToString(", ")}"
            )
        }

        val (_, pkg, label) = ranked.first().second
        val otherMatches = JSONArray()
        ranked.drop(1).take(4).forEach { (_, entry) ->
            otherMatches.put(JSONObject().put("name", entry.third).put("package", entry.second))
        }

        val a11y = SkyPilotAccessibilityService.instance
        val currentFg = a11y?.refreshTrueForegroundPackage().orEmpty()
        if (currentFg.equals(pkg, ignoreCase = true)) {
            val snap = a11y?.extractSnapshot()
            val postJpeg = capturePostActionFrame(snap)
            lastDeliveredSnap = snap
            return okVisualOutcome(
                req,
                JSONObject()
                    .put("ok", true)
                    .put("verified", true)
                    .put("already_open", true)
                    .put("app_name", label)
                    .put("package", pkg)
                    .apply { if (otherMatches.length() > 0) put("other_matches", otherMatches) }
                    .put("screenshot_attached", postJpeg != null)
                    .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
                postJpeg
            )
        }

        val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val launched = if (launch != null) {
            context.startActivity(launch)
            true
        } else if (ShizukuBridge.isReady()) {
            val safePkg = pkg.replace(Regex("[^a-zA-Z0-9._]"), "")
            if (safePkg.isNotEmpty()) {
                ShizukuBridge.execShell("monkey -p $safePkg -c android.intent.category.LAUNCHER 1").isSuccess
            } else false
        } else false

        val arrived = if (launched && a11y != null) {
            a11y.waitForForegroundPackage(pkg, maxWaitMs = 3_500L)
        } else {
            delay(1_100L)
            launched
        }
        // Give cold-started Activity a moment to render its first interactive frame
        delay(380)

        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "open_app",
                AppStrings.stepSummaryLabel("open_app", label, prefs.uiLanguage),
                targetLabel = label,
                argsJson = req.arguments.toString(),
                verified = launched && arrived
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", launched)
                .put("verified", launched && arrived)
                .put("arrived_in_foreground", arrived)
                .put("app_name", label)
                .put("package", pkg)
                .apply { if (otherMatches.length() > 0) put("other_matches", otherMatches) }
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    private fun handleListApps(req: ToolCallRequest): ToolCallOutcome {
        val filter = req.arguments.optString("filter").trim().lowercase()
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .filter { filter.isEmpty() || it.first.lowercase().contains(filter) || it.second.lowercase().contains(filter) }
            .sortedBy { it.first.lowercase() }
            .take(80)

        val arr = JSONArray()
        apps.forEach { (name, pkg) -> arr.put(JSONObject().put("name", name).put("package", pkg)) }
        return okOutcome(req, JSONObject().put("count", arr.length()).put("apps", arr))
    }

    private suspend fun handleOpenUrl(req: ToolCallRequest): ToolCallOutcome {
        val url = req.arguments.optString("url").trim()
        if (url.isEmpty()) return errorOutcome(req, "Missing URL.")
        val parsed = try { Uri.parse(url) } catch (_: Throwable) { null }
            ?: return errorOutcome(req, "Invalid URL.")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        val host = parsed.host?.lowercase().orEmpty()
        if (scheme != "https" || host.isEmpty()) {
            return errorOutcome(req, "Blocked non-HTTPS or deep-link URI in open_url. Only https:// web pages are permitted.")
        }
        val blockedOutboxHosts = setOf("wa.me", "api.whatsapp.com", "chat.whatsapp.com", "t.me", "telegram.me")
        if (host in blockedOutboxHosts || blockedOutboxHosts.any { host.endsWith(".$it") }) {
            return errorOutcome(req, "Blocked messaging deep link via open_url. Use whatsapp_send so confirmation policy applies.")
        }
        val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        delay(850)
        val snap = SkyPilotAccessibilityService.instance?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "open_url",
                AppStrings.stepSummaryLabel("open_url", host.take(28), prefs.uiLanguage),
                argsJson = JSONObject().put("host", host).toString(),
                verified = true
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("url", url)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    private suspend fun handleWakeAndUnlock(req: ToolCallRequest): ToolCallOutcome {
        val (ok, msg) = unlockManager.wakeAndUnlock()
        delay(380)
        val stillLocked = unlockManager.isDeviceLocked()
        // Never capture or stream the lock screen / keyguard keypad if unlock did not finish
        val snap = if (!stillLocked) SkyPilotAccessibilityService.instance?.extractSnapshot() else null
        val postJpeg = if (!stillLocked) capturePostActionFrame(snap) else null
        if (snap != null) lastDeliveredSnap = snap
        onStepRecorded(
            MissionStepSummary(
                "wake_and_unlock",
                AppStrings.stepSummaryLabel("wake_and_unlock", "", prefs.uiLanguage),
                verified = ok && !stillLocked
            )
        )
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", ok)
                .put("verified", ok && !stillLocked)
                .put("message", msg)
                .put("screen_on", unlockManager.isScreenOn())
                .put("locked", stillLocked)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", snap.toSummaryJson()) },
            postJpeg
        )
    }

    private fun handleDeviceStatus(req: ToolCallRequest): ToolCallOutcome {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mediaVol = (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val ringVol = (am.getStreamVolume(AudioManager.STREAM_RING) * 100) / am.getStreamMaxVolume(AudioManager.STREAM_RING).coerceAtLeast(1)

        onStepRecorded(
            MissionStepSummary(
                "device_status",
                AppStrings.stepSummaryLabel("device_status", "$batteryPct%", prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(
            req,
            JSONObject()
                .put("battery_percent", batteryPct)
                .put("charging", charging)
                .put("screen_on", unlockManager.isScreenOn())
                .put("locked", unlockManager.isDeviceLocked())
                .put("media_volume_percent", mediaVol)
                .put("ring_volume_percent", ringVol)
                .put("trust_level", prefs.trustLevel.id)
                .put("foreground_package", SkyPilotAccessibilityService.instance?.let { it.trueForegroundPackage.ifBlank { it.lastForegroundPackage } }.orEmpty())
                .put("accessibility_connected", SkyPilotAccessibilityService.isConnected())
                .put("notifications_connected", SkyPilotNotificationService.isConnected())
                .put("shizuku_ready", ShizukuBridge.isReady())
                .put("shizuku_user_service", ShizukuBridge.isUserServiceBound())
        )
    }

    private fun handleDeviceControl(req: ToolCallRequest): ToolCallOutcome {
        val action = req.arguments.optString("action").lowercase()
        val value = req.arguments.optString("value")
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        return when (action) {
            "set_media_volume" -> {
                val pct = value.toIntOrNull()?.coerceIn(0, 100) ?: 50
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * pct) / 100, AudioManager.FLAG_SHOW_UI)
                okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("media_volume_percent", pct))
            }
            "set_ring_volume" -> {
                val pct = value.toIntOrNull()?.coerceIn(0, 100) ?: 50
                val max = am.getStreamMaxVolume(AudioManager.STREAM_RING)
                am.setStreamVolume(AudioManager.STREAM_RING, (max * pct) / 100, AudioManager.FLAG_SHOW_UI)
                okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("ring_volume_percent", pct))
            }
            "flashlight_on", "flashlight_off" -> {
                val enable = action == "flashlight_on"
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = cm.cameraIdList.firstOrNull { id ->
                    cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return errorOutcome(req, "No flashlight found on device.")
                cm.setTorchMode(camId, enable)
                okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("flashlight", enable))
            }
            "get_clipboard" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = try { cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty() } catch (_: Throwable) { "" }
                okOutcome(req, JSONObject().put("ok", true).put("clipboard", clip.take(2000)).put("note", if (clip.isEmpty()) "Clipboard may be empty or restricted in background on Android 10+." else ""))
            }
            "set_clipboard" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("SkyPilot", value).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                }
                cm.setPrimaryClip(clip)
                okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("copied_length", value.length))
            }
            "set_brightness" -> {
                val pct = value.toIntOrNull()?.coerceIn(5, 100) ?: 60
                val level = (pct * 255) / 100
                if (ShizukuBridge.isReady()) {
                    ShizukuBridge.execShell("settings put system screen_brightness_mode 0")
                    val r = ShizukuBridge.execShell("settings put system screen_brightness $level")
                    okOutcome(req, JSONObject().put("ok", r.isSuccess).put("verified", r.isSuccess).put("brightness_percent", pct))
                } else {
                    errorOutcome(req, "Changing brightness directly requires Shizuku; otherwise swipe quick_settings.")
                }
            }
            "open_wifi_settings" -> {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                okOutcome(req, JSONObject().put("ok", true))
            }
            "open_bluetooth_settings" -> {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                okOutcome(req, JSONObject().put("ok", true))
            }
            "open_settings" -> {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                okOutcome(req, JSONObject().put("ok", true))
            }
            else -> errorOutcome(req, "Unsupported device_control action: $action")
        }
    }

    private fun handleMakeCall(req: ToolCallRequest): ToolCallOutcome {
        val raw = req.arguments.optString("target").trim()
        if (raw.isEmpty()) return errorOutcome(req, "Missing call target.")

        var number = raw
        var resolvedName = raw
        if (!raw.any { it.isDigit() }) {
            val best = ContactResolver.resolve(context, raw, prefs.getAllNotes(), limit = 1).firstOrNull()
                ?: return errorOutcome(req, "Contact '$raw' not found.")
            number = best.moroccanNormalized
            resolvedName = best.name
        }

        if (!validPhoneNumberRegex.matches(number.trim())) {
            return errorOutcome(req, "Blocked non-standard phone number or USSD/MMI code ($number).")
        }

        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val intent = Intent(if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
            data = Uri.parse("tel:${Uri.encode(number)}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        onStepRecorded(
            MissionStepSummary(
                "make_call",
                AppStrings.stepSummaryLabel("make_call", resolvedName, prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("name", resolvedName).put("number", number).put("direct_call", hasCallPerm))
    }

    private fun handleSendSms(req: ToolCallRequest): ToolCallOutcome {
        val rawRecipient = req.arguments.optString("number").trim()
        val message = req.arguments.optString("message").trim()
        val direct = req.arguments.optBoolean("direct_send", false)
        if (rawRecipient.isEmpty() || message.isEmpty()) return errorOutcome(req, "Missing number or message.")

        val number = if (rawRecipient.any { it.isDigit() }) {
            ContactResolver.normalizeMoroccanPhone(rawRecipient).first
        } else {
            ContactResolver.resolve(context, rawRecipient, prefs.getAllNotes(), limit = 1).firstOrNull()?.moroccanNormalized
                ?: return errorOutcome(req, "Contact '$rawRecipient' not found.")
        }

        val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        onStepRecorded(
            MissionStepSummary(
                "send_sms",
                AppStrings.stepSummaryLabel("send_sms", number, prefs.uiLanguage),
                verified = true
            )
        )
        return if (direct && hasSms) {
            val sms = context.getSystemService(SmsManager::class.java)
            sms.sendTextMessage(number, null, message, null, null)
            okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("sent_directly", true).put("to", number))
        } else {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("sent_directly", false).put("note", "Opened SMS composer pre-filled."))
        }
    }

    private fun handleSetAlarm(req: ToolCallRequest): ToolCallOutcome {
        val hour = req.arguments.optInt("hour", 7).coerceIn(0, 23)
        val minute = req.arguments.optInt("minute", 0).coerceIn(0, 59)
        val label = req.arguments.optString("label", "SkyPilot")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        onStepRecorded(
            MissionStepSummary(
                "set_alarm",
                AppStrings.stepSummaryLabel("set_alarm", "$hour:${String.format(Locale.US, "%02d", minute)}", prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("hour", hour).put("minute", minute).put("label", label))
    }

    private fun handleSetTimer(req: ToolCallRequest): ToolCallOutcome {
        val seconds = req.arguments.optInt("seconds", 60).coerceAtLeast(1)
        val label = req.arguments.optString("label", "SkyPilot")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        onStepRecorded(
            MissionStepSummary(
                "set_timer",
                AppStrings.stepSummaryLabel("set_timer", "${seconds}s", prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("seconds", seconds).put("label", label))
    }

    private fun handleReadNotifications(req: ToolCallRequest): ToolCallOutcome {
        val svc = SkyPilotNotificationService.instance
            ?: return errorOutcome(req, "Notification Access permission is not enabled for SkyPilot.")
        val filter = req.arguments.optString("app_filter").ifBlank { null }
        val arr = svc.listActiveNotificationsJson(filter)
        onStepRecorded(
            MissionStepSummary(
                "read_notifications",
                AppStrings.stepSummaryLabel("read_notifications", "${arr.length()}", prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("count", arr.length()).put("notifications", arr))
    }

    private fun handleReplyNotification(req: ToolCallRequest): ToolCallOutcome {
        val svc = SkyPilotNotificationService.instance
            ?: return errorOutcome(req, "Notification Access permission is not enabled.")
        val key = req.arguments.optString("notification_key")
        val reply = req.arguments.optString("reply_text")
        if (key.isBlank() || reply.isBlank()) return errorOutcome(req, "Missing notification_key or reply_text.")
        val (ok, msg) = svc.replyToNotification(key, reply)
        onStepRecorded(
            MissionStepSummary(
                "reply_notification",
                AppStrings.stepSummaryLabel("reply_notification", "", prefs.uiLanguage),
                verified = ok
            )
        )
        return okOutcome(req, JSONObject().put("ok", ok).put("verified", ok).put("message", msg))
    }

    private fun handleRunShell(req: ToolCallRequest): ToolCallOutcome {
        val cmd = req.arguments.optString("command").trim()
        if (!ShizukuBridge.isReady()) {
            return errorOutcome(req, "Shizuku is not active or not authorized. Start Shizuku via Wireless Debugging.")
        }
        val res = ShizukuBridge.execShell(cmd, 12_000L)
        onStepRecorded(
            MissionStepSummary(
                "run_shell",
                AppStrings.stepSummaryLabel("run_shell", cmd.take(24), prefs.uiLanguage),
                verified = res.isSuccess
            )
        )
        return okOutcome(
            req,
            JSONObject()
                .put("ok", res.isSuccess)
                .put("verified", res.isSuccess)
                .put("exit_code", res.exitCode)
                .put("stdout", res.stdout.take(8000))
                .put("stderr", res.stderr.take(2000))
        )
    }

    private fun handleForceStopApp(req: ToolCallRequest): ToolCallOutcome {
        val pkg = req.arguments.optString("package_name").trim()
        if (pkg.isEmpty()) return errorOutcome(req, "Missing package_name.")
        if (!ShizukuBridge.isReady()) return errorOutcome(req, "Shizuku is required to force-stop apps.")
        val res = ShizukuBridge.forceStop(pkg)
        onStepRecorded(
            MissionStepSummary(
                "force_stop_app",
                AppStrings.stepSummaryLabel("force_stop_app", pkg, prefs.uiLanguage),
                verified = res.isSuccess
            )
        )
        return okOutcome(req, JSONObject().put("ok", res.isSuccess).put("verified", res.isSuccess).put("package", pkg).put("stderr", res.stderr))
    }

    private suspend fun handleWaitSeconds(req: ToolCallRequest): ToolCallOutcome {
        val sec = req.arguments.optDouble("seconds", 1.5).coerceIn(0.3, 10.0)
        delay((sec * 1000).toLong())
        val snap = SkyPilotAccessibilityService.instance?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        val payload = snap?.toDiffJson(lastDeliveredSnap)
        if (snap != null) lastDeliveredSnap = snap
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("waited_seconds", sec)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (payload != null) put("screen_now", payload) },
            postJpeg
        )
    }

    private fun handleRememberNote(req: ToolCallRequest): ToolCallOutcome {
        val key = req.arguments.optString("key").trim()
        val value = req.arguments.optString("value").trim()
        if (key.isEmpty() || value.isEmpty()) return errorOutcome(req, "Missing key or value.")
        prefs.saveNote(key, value)
        AgentStateStore.update { it.copy(memoryNotes = prefs.getAllNotes()) }
        onStepRecorded(
            MissionStepSummary(
                "remember_note",
                AppStrings.stepSummaryLabel("remember_note", key, prefs.uiLanguage),
                verified = true
            )
        )
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("saved_key", key))
    }

    private fun handleRecallNotes(req: ToolCallRequest): ToolCallOutcome {
        val notes = prefs.getAllNotes()
        val obj = JSONObject()
        notes.forEach { (k, v) -> obj.put(k, v) }
        return okOutcome(req, JSONObject().put("count", notes.size).put("notes", obj))
    }

    private fun okOutcome(req: ToolCallRequest, json: JSONObject) = ToolCallOutcome(
        callId = req.callId,
        name = req.name,
        resultJson = json,
        isError = false
    )

    private fun okVisualOutcome(req: ToolCallRequest, json: JSONObject, jpeg: ByteArray?) = ToolCallOutcome(
        callId = req.callId,
        name = req.name,
        resultJson = json,
        isError = false,
        inlineJpegBytes = jpeg
    )

    private fun errorOutcome(req: ToolCallRequest, message: String) = ToolCallOutcome(
        callId = req.callId,
        name = req.name,
        resultJson = JSONObject().put("ok", false).put("error", message),
        isError = true
    )

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

    companion object {
        private const val TAG = "PhoneToolExecutor"

        private val appPrefixRegex = Regex("^(تطبيق|برنامج|لعبه|لعبة|ابليكاسيون|app|application|game)\\s+", RegexOption.IGNORE_CASE)

        private val appAliasMap = mapOf(
            "واتساب" to "whatsapp",
            "واتس" to "whatsapp",
            "واتس اب" to "whatsapp",
            "يوتيوب" to "youtube",
            "يوتوب" to "youtube",
            "يوتيوب ميوزك" to "yt music",
            "انستغرام" to "instagram",
            "انستاغرام" to "instagram",
            "انستا" to "instagram",
            "فيسبوك" to "facebook",
            "فايسبوك" to "facebook",
            "تيك توك" to "tiktok",
            "تيكتوك" to "tiktok",
            "تلغرام" to "telegram",
            "تيليغرام" to "telegram",
            "كروم" to "chrome",
            "المتصفح" to "chrome",
            "الاعدادات" to "settings",
            "اعدادات" to "settings",
            "بارامتر" to "settings",
            "parametres" to "settings",
            "الكاميرا" to "camera",
            "كاميرا" to "camera",
            "الصور" to "gallery",
            "المعرض" to "gallery",
            "معرض" to "gallery",
            "معرض الصور" to "gallery",
            "غاليري" to "gallery",
            "galerie" to "gallery",
            "الخرائط" to "maps",
            "خرائط" to "maps",
            "مابس" to "maps",
            "جيميل" to "gmail",
            "اوتلوك" to "outlook",
            "اوت لوك" to "outlook",
            "الساعه" to "clock",
            "ساعه" to "clock",
            "المنبه" to "clock",
            "الهاتف" to "phone",
            "الاتصال" to "phone",
            "الرسائل" to "messages",
            "رسائل" to "messages",
            "جهات الاتصال" to "contacts",
            "الحاسبه" to "calculator",
            "اله حاسبه" to "calculator",
            "شطرنج" to "chess",
            "الشطرنج" to "chess",
            "echecs" to "chess",
            "échecs" to "chess",
            "سبوتيفاي" to "spotify",
            "المتجر" to "play store",
            "متجر" to "play store",
            "بلاي ستور" to "play store",
            "الطقس" to "weather",
            "الجو" to "weather",
            "meteo" to "weather",
            "الملفات" to "files",
            "ملفات" to "files",
            "fichiers" to "files",
            "الملاحظات" to "notes",
            "ملاحظات" to "notes",
            "التقويم" to "calendar",
            "calendrier" to "calendar",
            "سناب شات" to "snapchat",
            "سناب" to "snapchat",
            "تويتر" to "x",
            "شيزوكو" to "shizuku"
        )

        /**
         * Normalizes Arabic/Darija/French/English app launch queries, strips leading filler words
         * ("تطبيق ", "لعبة "), and maps common spoken aliases to English app names.
         */
        fun resolveAppQueryAlias(rawQuery: String): String {
            var norm = UiTreeExtractor.normalizeSearchText(rawQuery)
            norm = norm.replace(appPrefixRegex, "").trim()
            appAliasMap[norm]?.let { return it }
            if (norm.startsWith("ال") && norm.length > 3) {
                appAliasMap[norm.removePrefix("ال")]?.let { return it }
            }
            return norm
        }

        private val validPhoneNumberRegex = Regex("""^\+?[0-9][0-9\s\-()]{2,20}$""")
        private val sensitiveLogKeyRegex = Regex("(password|pin|secret|token|key|otp)", RegexOption.IGNORE_CASE)

        fun sanitizeArgsForLog(toolName: String, args: JSONObject, focusedFieldIsPassword: Boolean = false): String {
            if (args.length() == 0) return ""
            val parts = ArrayList<String>(args.length())
            val keys = args.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rawVal = args.opt(k)?.toString().orEmpty()
                val redact = sensitiveLogKeyRegex.containsMatchIn(k) ||
                    (toolName == "type_text" && k == "text") ||
                    (toolName == "remember_note" && k == "value") ||
                    (toolName == "device_control" && k == "value" && args.optString("action") == "set_clipboard")
                val safeVal = when {
                    toolName == "type_text" && k == "text" -> if (focusedFieldIsPassword) "[REDACTED]" else "[len=${rawVal.length}]"
                    redact -> "[REDACTED]"
                    else -> rawVal.replace('\n', ' ').take(48)
                }
                parts.add("$k=$safeVal")
            }
            return parts.joinToString(", ")
        }
    }
}
