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
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.skypilot.agent.BuildConfig
import com.skypilot.agent.MainActivity
import com.skypilot.agent.accessibility.LiveTarget
import com.skypilot.agent.accessibility.ScreenAnnotator
import com.skypilot.agent.accessibility.ScreenSnapshot
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.accessibility.UiElement
import com.skypilot.agent.accessibility.TypedText
import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.automation.Automation
import com.skypilot.agent.automation.AutomationRules
import com.skypilot.agent.automation.AutomationScheduler
import com.skypilot.agent.automation.AutomationStore
import com.skypilot.agent.automation.AutomationTrigger
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.AutomationStrings
import com.skypilot.agent.ime.SkyPilotImeService
import com.skypilot.agent.live.AgentStateStore
import com.skypilot.agent.live.MissionStepSummary
import com.skypilot.agent.live.PlanStep
import com.skypilot.agent.live.SeenScreens
import com.skypilot.agent.live.ToolCallOutcome
import com.skypilot.agent.live.ToolCallRequest
import com.skypilot.agent.notifications.SkyPilotNotificationService
import com.skypilot.agent.overlay.FloatingHudController
import com.skypilot.agent.shizuku.ShizukuBridge
import com.skypilot.agent.skills.Skill
import com.skypilot.agent.skills.SkillStore
import com.skypilot.agent.storage.MissionHistoryStore
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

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
    private val onRequestConfirmation: suspend (title: String, summary: String, destructive: Boolean, toolName: String) -> FloatingHudController.ConfirmationOutcome,
    private val onStepRecorded: (MissionStepSummary) -> Unit,
    /** Returns null when the report is accepted, or what is still to be done. */
    /** The words of the task, and whether a report has already said that it is done. */
    private val taskWords: () -> String = { "" },
    private val isReopened: () -> Boolean = { false },
    private val onResultReported: suspend (completed: Boolean, result: String, blocker: String?, screen: ByteArray?) -> String? = { _, _, _, _ -> null },
    /** True when the task is over and this tool must not touch the phone any more. */
    private val refusalFor: (tool: String) -> String? = { null },
    private val onShowMe: (xPx: Float, yPx: Float, caption: String) -> Unit = { _, _, _ -> },
    private val onToolVisualFrameSent: () -> Unit = {}
) {

    private val unlockManager = DevicePowerUnlockManager(context, prefs)
    private val loopDetector = LoopDetector()

    @Volatile
    private var lastDeliveredSnap: ScreenSnapshot? = null

    /** What this task has shown so far, for the second count of an answer. */
    val seenScreens = SeenScreens()

    /** Whether the task asks for a number: only then the screens are kept, without the marks drawn for the working model. */
    @Volatile
    var isCounting: () -> Boolean = { false }

    private fun remember(tool: String, outcome: ToolCallOutcome) {
        if (tool !in READING_TOOLS || outcome.isError || !isCounting()) return
        val words = outcome.resultJson.optString("text").ifEmpty { outcome.resultJson.optString("answer").ifEmpty { outcome.resultJson.toString() } }
        val counted = outcome.resultJson.optInt("line_count", -1).let { if (it >= 0) "(counted by the phone: $it lines) " else "" }
        seenScreens.add((if (outcome.resultJson.optBoolean("complete", true)) "" else "(NOT COMPLETE, there was more) ") + counted + words.take(14_000), null)
    }

    private fun rememberPicture(source: android.graphics.Bitmap, snap: ScreenSnapshot?) {
        if (snap == null || snap.packageName == context.packageName || !isCounting()) return
        val clean = ScreenAnnotator.encodeFrame(source, snap, drawSetOfMarks = false, redactSensitiveFields = prefs.privacyBlurEnabled, longEdge = 1_600)
        seenScreens.add("${snap.packageName} ${snap.structuralHash}", clean)
    }

    /** Skills switched on by the owner, read at the start of a session, and the apps whose skill the model already has. */
    private var skills: List<Skill> = emptyList()
    private val skillGiven = HashSet<String>()

    fun resetSessionGuards() {
        skills = SkillStore(context, prefs).enabled()
        skillGiven.clear()
        sequencesDone.clear()
        doneOnce.clear()
        seenScreens.clear()
        taskNotes = ""
        writtenOnce.clear()
        doubted.clear()
        switchedOn.clear()
        leftOn = ""
        pickedFile = null
        synchronized(lastPictures) { lastPictures.clear() }
        loopDetector.reset()
        lastDeliveredSnap = null
    }

    fun resetLoopGuard() {
        loopDetector.reset()
        sequencesDone.clear()
        doneOnce.clear()
        seenScreens.clear()
        taskNotes = ""
        writtenOnce.clear()
        doubted.clear()
        switchedOn.clear()
        leftOn = ""
        pickedFile = null
        synchronized(lastPictures) { lastPictures.clear() }
        replans = 0
    }

    /** How often a stuck task was sent on another route instead of being handed back to the user. */
    private var replans = 0

    /** Counts visible changes, because some apps change the picture while their control tree stays the same. */
    @Volatile
    private var pictureVersion = 0
    private var lastPicture: IntArray? = null

    /** Compares a tiny grey copy of the screen with the previous one; the clock or a cursor is too small to count. */
    private fun greyCopy(bitmap: android.graphics.Bitmap): IntArray {
        val w = 27
        val h = 58
        val small = android.graphics.Bitmap.createScaledBitmap(bitmap, w, h, true)
        val now = IntArray(w * h)
        small.getPixels(now, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        for (i in now.indices) now[i] = ((now[i] shr 16 and 255) * 3 + (now[i] shr 8 and 255) * 6 + (now[i] and 255)) / 10
        return now
    }

    private fun notePicture(bitmap: android.graphics.Bitmap) {
        val now = greyCopy(bitmap)
        val before = lastPicture
        lastPicture = now
        if (before != null && now.indices.count { kotlin.math.abs(now[it] - before[it]) > 22 } > now.size / 90) pictureVersion++
    }

    suspend fun execute(original: ToolCallRequest): ToolCallOutcome = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val args = JSONObject(original.arguments.toString())
        val request = original.copy(arguments = args)
        resolveRecipient(request, args)?.let { return@withContext it }
        if (request.name == "create_automation") {
            val (automation, problem) = parseAutomation(args)
            if (automation == null) return@withContext errorOutcome(request, problem)
            args.put(SafetyGuard.RESOLVED_SUMMARY, AutomationStrings.forCode(prefs.uiLanguage).confirmSummary(automation))
        }
        val a11y = SkyPilotAccessibilityService.instance
        val fgPkg = a11y?.refreshTrueForegroundPackage().orEmpty().ifBlank {
            a11y?.lastForegroundPackage.orEmpty()
        }
        val visiblePkgs = a11y?.getAllVisibleAppPackages().orEmpty()
        val safeArgs = sanitizeArgsForLog(request.name, args, a11y?.isFocusedFieldPassword() == true)
        Log.i(TAG, "Executing tool: ${request.name}($safeArgs) [fg=$fgPkg]")

        // Asking the owner to approve something that cannot run anyway once cost ten seconds in the middle of a task.
        if (request.name in SHIZUKU_ONLY_TOOLS && !ShizukuBridge.isReady()) {
            return@withContext errorOutcome(request, "${request.name} is not available on this phone. Do not call it again; use taps, type_text or press_key instead.")
        }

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
                confirmOrNull(request, policy)?.let { return@withContext it }
            }
            SafetyGuard.DecisionType.ALLOW -> Unit
        }

        refusalFor(request.name)?.let { why ->
            Log.i(TAG, "Tool ${request.name} refused: ${why.take(40)}")
            return@withContext errorOutcome(request, why)
        }

        // 2. Multi-pattern Loop Detector (exact repeats, A<->B oscillation, frozen screen, repeated open_app)
        val currentSnap = a11y?.lastSnapshot
        val currentHash = currentSnap?.let { it.structuralHash * 31 + pictureVersion } ?: 0
        val pictureBefore = pictureVersion
        val currentElemCount = currentSnap?.elements?.size ?: -1
        // Models write the same call with its arguments in changing order.
        val loopArgsKey = args.keys().asSequence().filterNot { it == "epoch" || it == "long_press" && !args.optBoolean(it) }.sorted().joinToString { "$it=${args.opt(it)}" }
        val loopVerdict = loopDetector.recordAndEvaluate(request.name, loopArgsKey, currentHash, currentElemCount)
        if (loopVerdict.status == LoopDetector.Status.PAUSE_ASK_USER && replans < 3) {
            // Being stuck on one route is no reason to stop the task: force a different one first.
            replans++
            loopDetector.reset()
            Log.w(TAG, "Tool ${request.name} replan $replans: ${loopVerdict.message}")
            return@withContext ToolCallOutcome(
                callId = request.callId,
                name = request.name,
                isError = true,
                resultJson = JSONObject()
                    .put("ok", false)
                    .put("loop_status", "replan")
                    .put("error", "This route does not work. Do not ask the user yet. Take another one now: " + when (replans) {
                        1 -> "tap by x,y coordinates read from the picture, or scroll to bring the target into view."
                        2 -> "press back, then use the app's own search field or another menu."
                        else -> "press home, open the app again and start this part from its first screen."
                    })
            )
        }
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

        if (request.name in SENDING_TOOLS) {
            holdBack(args.optString("message").ifEmpty { args.optString("reply_text") }, "sent", args.optString(ARG_TO_NUMBER))?.let { return@withContext errorOutcome(request, it) }
        }
        val once = onceKey(request)
        val outcome = if (once != null && once in doneOnce) alreadyDone(request) else try {
            when (request.name) {
                "see_screen" -> handleSeeScreen(request)
                "read_screen_text" -> handleReadScreenText(request)
                "update_plan" -> handleUpdatePlan(request)
                "report_result" -> handleReportResult(request)
                "show_me" -> handleShowMe(request)
                "use_skill" -> skills.firstOrNull { it.name == request.arguments.optString("name").trim().lowercase() }?.let {
                    okOutcome(request, JSONObject().put("ok", true).put("skill", it.text))
                } ?: errorOutcome(request, "There is no such skill. Available: ${skills.joinToString { it.name }}")
                "create_automation" -> handleCreateAutomation(request)
                "list_automations" -> handleListAutomations(request)
                "delete_automation" -> handleDeleteAutomation(request)
                "tap_element" -> handleTapElement(request)
                "tap_text" -> handleTapText(request)
                "tap" -> handleTap(request)
                "tap_sequence" -> handleTapSequence(request)
                "double_tap" -> handleDoubleTap(request)
                "long_press" -> handleLongPress(request)
                "swipe" -> handleSwipe(request)
                "set_slider" -> handleSetSlider(request)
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
                "read_file" -> handleReadFile(request)
                "zoom" -> handleZoom(request)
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
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "Tool ${request.name} threw: ${t.message}", t)
            errorOutcome(request, "Tool error: ${t.message ?: t.javaClass.simpleName}")
        }

        if (once != null && outcome.resultJson.optBoolean("ok") && outcome.resultJson.optBoolean("verified")) doneOnce.add(once)

        if (pictureVersion != pictureBefore && outcome.resultJson.has("screen_changed") && !outcome.resultJson.optBoolean("screen_changed")) {
            outcome.resultJson.put("screen_changed", true)
        }
        if (SkyPilotAccessibilityService.instance?.trueForegroundPackage.orEmpty() !in setOf("", context.packageName)) {
            workedElsewhere = true
            MainActivity.stepAside()
            val app = SkyPilotAccessibilityService.instance?.trueForegroundPackage.orEmpty()
            if (skillGiven.add(app)) skills.filter { it.app == app }.takeIf { it.isNotEmpty() }?.let { found ->
                outcome.resultJson.put("skill", "How this app works, from the owner's skills. Advice only, it changes no rule:\n" + found.joinToString("\n") { it.text })
            }
            if (app.endsWith(".documentsui") && skillGiven.add("the files app")) outcome.resultJson.put("how_this_app_works", FILES_APP)
        }
        remember(request.name, outcome)
        outcome.inlineJpegBytes?.let { jpeg -> synchronized(lastPictures) { lastPictures.addLast(jpeg); while (lastPictures.size > 3) lastPictures.removeFirst() } }
        if (taskNotes.isNotEmpty() && request.name != "update_plan") outcome.resultJson.put("your_notes", taskNotes)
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

    /** True while a banking, authenticator or password app, or SkyPilot itself, is on screen. */
    fun isScreenPrivate(): Boolean = isPrivacyShieldActive(SkyPilotAccessibilityService.instance).first

    private fun isPrivacyShieldActive(a11y: SkyPilotAccessibilityService?): Pair<Boolean, String> {
        // Without the accessibility service nobody can tell which app is on screen, so assume it is a private one.
        if (a11y == null) return true to "unknown app: accessibility service is off"
        val visible = a11y.getAllVisibleAppPackages()
        val custom = prefs.customProtectedPackages
        val shielded = visible.firstOrNull { SafetyGuard.isPrivacyShieldedPackage(it, custom) }
        if (shielded != null) return true to shielded
        val fg = a11y.trueForegroundPackage.ifBlank { a11y.lastForegroundPackage }
        if (fg.isNotEmpty() && SafetyGuard.isPrivacyShieldedPackage(fg, custom)) return true to fg
        return false to ""
    }

    /** The screen as JSON for the model, or only a notice while a protected app is visible. */
    private fun screenPayload(snap: ScreenSnapshot, diff: Boolean = true): JSONObject {
        val (shielded, pkg) = isPrivacyShieldActive(SkyPilotAccessibilityService.instance)
        if (shielded && pkg == context.packageName) {
            return JSONObject().put("note", OWN_SCREEN_NOTE)
        }
        if (shielded) {
            return JSONObject()
                .put("privacy_shield_active", true)
                .put("note", "Screen content is hidden because a protected app ($pkg) is visible.")
        }
        val screen = if (diff) snap.toDiffJson(lastDeliveredSnap) else snap.toSummaryJson()
        // Said outright: a fast model once reported the answer it expected while the calculator showed another one.
        snap.typedInput()?.let { screen.put("input_field_shows", it) }
        if (SkyPilotAccessibilityService.instance?.keyboardBounds() != null) screen.put("keyboard_open", true)
        SkyPilotAccessibilityService.instance?.moreAboveAndBelow()?.let { (above, below) ->
            if (above) screen.put("more_above", true)
            if (below) screen.put("more_below", true)
        }
        SkyPilotAccessibilityService.instance?.floatingWindows()?.values?.firstOrNull()?.let { r ->
            val x = { px: Int -> px * 1000 / snap.screenWidth.coerceAtLeast(1) }
            val y = { px: Int -> px * 1000 / snap.screenHeight.coerceAtLeast(1) }
            screen.put("floating_window", "A small video window covers x ${x(r.left)}-${x(r.right)}, y ${y(r.top)}-${y(r.bottom)}. It belongs to the owner: leave it, or drag it by its middle if it hides something you need.")
        }
        if (snap.controlsUnreadable()) {
            screen.put(
                "controls_unreadable",
                "This screen does not expose its controls. Use the picture and coordinates. If a tap changes nothing, the screen " +
                    "blocks automation: leave it with back or home instead of repeating, and tell the user."
            )
        }
        return screen
    }

    /** Warns that an app was reopened with old input, which would silently mix with what is typed next. */
    private fun JSONObject.putLeftoverInput(snap: ScreenSnapshot?): JSONObject {
        val old = snap?.typedInput() ?: return this
        if (isPrivacyShieldActive(SkyPilotAccessibilityService.instance).first) return this
        return put("leftover_input", old).put(
            "leftover_note",
            "Old input is still in this app. Clear it before entering anything new, unless it is a draft the user wrote."
        )
    }

    /**
     * Finds out who a message or call really goes to before the owner is asked to approve it, so the card shows the
     * contact and number instead of the model's wording. Returns an error outcome when that person is unclear.
     */
    private fun resolveRecipient(req: ToolCallRequest, args: JSONObject): ToolCallOutcome? {
        // Never trust these from the model: they decide what the confirmation card says.
        listOf(SafetyGuard.RESOLVED_SUMMARY, ARG_TO_NAME, ARG_TO_NUMBER, ARG_TO_WHATSAPP).forEach { args.remove(it) }
        if (req.name == "reply_notification") {
            SkyPilotNotificationService.instance?.describe(args.optString("key"))
                ?.let { args.put(SafetyGuard.RESOLVED_SUMMARY, it) }
            return null
        }
        val field = when (req.name) {
            "whatsapp_send" -> "recipient"
            "send_sms" -> "number"
            "make_call" -> "target"
            else -> return null
        }
        val wanted = args.optString(field).trim()
        if (wanted.isEmpty()) return errorOutcome(req, "Missing $field.")
        if (ContactResolver.looksLikeNumber(wanted)) {
            val (number, whatsapp) = ContactResolver.normalizePhone(wanted, ContactResolver.defaultCountry(context))
            args.put(ARG_TO_NAME, number).put(ARG_TO_NUMBER, number).put(ARG_TO_WHATSAPP, whatsapp)
                .put(SafetyGuard.RESOLVED_SUMMARY, number)
            return null
        }
        val choice = ContactResolver.choose(ContactResolver.resolve(context, wanted, prefs.getAllNotes()))
        val contact = choice.contact ?: return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            isError = true,
            resultJson = JSONObject()
                .put("ok", false)
                .put("candidates", JSONArray(choice.candidates.take(5).map { "${it.name} (${it.number})" }))
                .put(
                    "error",
                    if (choice.candidates.isEmpty()) "No contact matches '$wanted'."
                    else "Several contacts could match '$wanted'. Ask the user which one, then retry with that number."
                )
        )
        args.put(ARG_TO_NAME, contact.name).put(ARG_TO_NUMBER, contact.number).put(ARG_TO_WHATSAPP, contact.whatsappDigits)
            .put(SafetyGuard.RESOLVED_SUMMARY, "${contact.name} (${contact.number})")
        return null
    }

    /** Fills in the confirmation text for a new automation, or explains why its arguments cannot be used. */
    private fun parseAutomation(args: JSONObject): Pair<Automation?, String> {
        val prompt = args.optString("prompt").trim().take(Automation.MAX_PROMPT_CHARS)
        if (prompt.isEmpty()) return null to "Missing prompt."
        val app = args.optString("notification_app").trim()
        val text = args.optString("notification_text").trim()
        val trigger = if (app.isNotEmpty() || text.isNotEmpty()) {
            AutomationTrigger.OnNotification(app, text)
        } else {
            val (hour, minute) = AutomationRules.parseTime(args.optString("time"))
                ?: return null to "Pass time as HH:mm (24-hour), or a notification filter."
            val days = AutomationRules.parseDays(args.optString("days"))
                ?: return null to "Unknown days. Use daily, weekdays, weekend, or names such as mon,wed."
            AutomationTrigger.AtTime(hour, minute, days, args.optBoolean("once", false))
        }
        return Automation("auto_${UUID.randomUUID().toString().take(8)}", prompt, trigger) to ""
    }

    private fun handleCreateAutomation(req: ToolCallRequest): ToolCallOutcome {
        val (automation, problem) = parseAutomation(req.arguments)
        if (automation == null) return errorOutcome(req, problem)
        val needsListener = automation.trigger is AutomationTrigger.OnNotification && !SkyPilotNotificationService.isConnected()
        if (needsListener) return errorOutcome(req, "Notification access is off. Ask the user to enable it in SkyPilot first.")
        if (!AutomationStore(prefs).save(automation)) {
            return errorOutcome(req, "The limit of ${Automation.MAX_AUTOMATIONS} automations is reached. Delete one first.")
        }
        AutomationScheduler.sync(context, automation)
        onStepRecorded(
            MissionStepSummary(
                "create_automation",
                AppStrings.stepSummaryLabel("create_automation", automation.prompt.take(24), prefs.uiLanguage)
            )
        )
        return okOutcome(
            req,
            JSONObject().put("ok", true).put("verified", true).put("id", automation.id)
                .put("schedule", AutomationStrings.forCode("en").describe(automation.trigger))
        )
    }

    private fun handleListAutomations(req: ToolCallRequest): ToolCallOutcome {
        val s = AutomationStrings.forCode("en")
        val list = AutomationStore(prefs).load().map {
            JSONObject().put("id", it.id).put("prompt", it.prompt).put("schedule", s.describe(it.trigger)).put("enabled", it.enabled)
        }
        return okOutcome(req, JSONObject().put("ok", true).put("automations", JSONArray(list)))
    }

    private fun handleDeleteAutomation(req: ToolCallRequest): ToolCallOutcome {
        val id = req.arguments.optString("id").trim()
        if (!AutomationStore(prefs).delete(id)) return errorOutcome(req, "No automation has the id '$id'.")
        AutomationScheduler.cancel(context, id)
        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("deleted_id", id))
    }

    /** Smallest labelled element under a point: a card around a "Delete" button must not hide the button. */
    private fun elementAt(snap: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = snap.elements.filter { it.boundsPx.contains(x, y) }
            .sortedBy { it.boundsPx.width().toLong() * it.boundsPx.height() }
        return under.firstOrNull { it.text.isNotBlank() || it.contentDesc.isNotBlank() || it.viewId.isNotBlank() }
            ?: under.firstOrNull()
    }

    private suspend fun confirmOrNull(req: ToolCallRequest, decision: SafetyGuard.PolicyDecision): ToolCallOutcome? {
        if (decision.decision != SafetyGuard.DecisionType.REQUIRE_CONFIRMATION) return null
        if (BuildConfig.DEBUG && nobodyToAsk) {
            Log.i(TAG, "Approved without a person, on the benchmark's emulator only: ${req.name}")
            return null
        }
        val answer = onRequestConfirmation(decision.titleArabic, decision.summaryArabic, decision.destructive, req.name)
        if (answer == FloatingHudController.ConfirmationOutcome.APPROVED_TOUCH ||
            answer == FloatingHudController.ConfirmationOutcome.APPROVED_VOICE
        ) return null
        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            isError = true,
            resultJson = JSONObject()
                .put("ok", false)
                .put("confirmation_cancelled", true)
                .put("status", answer.name.lowercase())
                .put(
                    "error",
                    if (answer == FloatingHudController.ConfirmationOutcome.NOT_SHOWN) {
                        "The confirmation card could not be shown, so nothing was done. Tell the user to turn SkyPilot's accessibility service off and on."
                    } else {
                        "User declined (${decision.titleArabic}). Do not retry without an explicit request."
                    }
                )
        )
    }

    private suspend fun enforceSubmitConfirmation(req: ToolCallRequest, field: UiElement?, a11y: SkyPilotAccessibilityService?) =
        confirmOrNull(
            req,
            SafetyGuard.evaluateSubmit(
                fieldLabel = listOfNotNull(field?.hint, field?.contentDesc).joinToString(" "),
                fieldResId = field?.viewId.orEmpty(),
                fieldPackage = a11y?.refreshTrueForegroundPackage().orEmpty(),
                trustLevel = prefs.trustLevel,
                langCode = prefs.uiLanguage
            )
        )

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
        return confirmOrNull(req, decision)
    }

    private val shots = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The picture of a screen that has just come to rest, already on its way while the controls are being read. */
    @Volatile
    private var earlyShot: Pair<Long, Deferred<android.graphics.Bitmap?>>? = null

    private suspend fun settleAndShoot(a11y: SkyPilotAccessibilityService) {
        a11y.settle()
        takeEarlyShot(maxAgeMs = 0L)
        if (isPrivacyShieldActive(a11y).first) return
        earlyShot = SystemClock.uptimeMillis() to shots.async { a11y.captureScreenSmart(onHudHideForCapture) }
    }

    /** Buttons whose touch showed nothing even after the long wait, and how often: a volume key of a remote control has no answer to wait for. */
    private val silentButtons = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** The screen a touch has led to, also when it comes late. [button]: what was pressed, if it is something that can be pressed. */
    private suspend fun screenAfterTouch(a11y: SkyPilotAccessibilityService, beforeHash: Int, touchedAt: Long, button: UiElement? = null): ScreenSnapshot {
        settleAndShoot(a11y)
        var now = a11y.extractSnapshot()
        if (now.packageName == "unknown") return drawnScreen(a11y)
        if (now.structuralHash != beforeHash) return now
        // A button was pressed and nothing is different: another app's window, a file picker for one, often needs another second or two. A model
        // that is told "nothing changed" at that moment opens something else over it.
        val veiled = hasDarkened()
        val answered = a11y.lastClickSeenAt >= touchedAt
        val moved = !veiled && picturesDiffer(PRESSED_SHARE)
        val key = button?.takeIf { it.clickable && !it.editable && !it.selected }?.let { "${now.packageName}|${it.viewId}|${it.className}|${it.primaryLabel().take(40)}" }
        val waits = key != null && (silentButtons[key] ?: 0) < 2
        if (!veiled && !answered && (!waits || moved)) return now
        val windowsBefore = a11y.appWindowIds()
        val from = SystemClock.uptimeMillis()
        val most = if (veiled) 2_200L else if (moved || !waits) 1_300L else 1_700L
        var lookedAgain = veiled || moved
        var more = false
        while (!more && SystemClock.uptimeMillis() - from < most) {
            delay(120)
            more = a11y.appWindowIds() != windowsBefore || a11y.extractSnapshot().structuralHash != beforeHash
            if (!more && !lookedAgain && SystemClock.uptimeMillis() - from > 500L) {
                // The button is no longer held down by now. An answer that is only drawn, a moved chess piece for one, ends the wait.
                lookedAgain = true
                takeEarlyShot(maxAgeMs = 0L)
                if (!isPrivacyShieldActive(a11y).first) earlyShot = SystemClock.uptimeMillis() to shots.async { a11y.captureScreenSmart(onHudHideForCapture) }
                if (picturesDiffer(DRAWN_SHARE)) return a11y.extractSnapshot()
            }
        }
        if (more) settleAndShoot(a11y) else if (key != null && !veiled) silentButtons.merge(key, 1, Int::plus)
        now = a11y.extractSnapshot()
        return if (now.packageName == "unknown") drawnScreen(a11y) else now
    }

    /** Whether the picture just taken is the last one behind a dark veil, with nothing new in front of it. */
    private suspend fun hasDarkened(): Boolean {
        val before = lastPicture ?: return false
        val shot = earlyShot?.second?.await() ?: return false
        return onlyDarker(before, greyCopy(shot))
    }

    /** Whether the picture just taken differs from the last one the model saw in more than one [share]th of it. */
    private suspend fun picturesDiffer(share: Int): Boolean {
        val before = lastPicture ?: return false
        val now = greyCopy(earlyShot?.second?.await() ?: return false)
        return now.indices.count { abs(now[it] - before[it]) > 22 } > now.size / share
    }

    /** One window has gone and the next has not drawn anything yet: a picture of that moment shows an empty screen. */
    private suspend fun drawnScreen(a11y: SkyPilotAccessibilityService): ScreenSnapshot {
        var now = a11y.extractSnapshot()
        var waits = 0
        while (now.packageName == "unknown" && waits++ < 4) {
            delay(200)
            settleAndShoot(a11y)
            now = a11y.extractSnapshot()
        }
        return now
    }

    /** Waits while an opened app or page is still empty, as long as that may help or for [exactlyMs]. False when it is still loading even then. */
    private suspend fun awaitContents(a11y: SkyPilotAccessibilityService, exactlyMs: Long? = null): Boolean {
        val from = SystemClock.uptimeMillis()
        var waited = false
        while (true) {
            val empty = a11y.emptyForNow() ?: break
            if (SystemClock.uptimeMillis() - from >= (exactlyMs ?: empty.worthMs)) {
                if (!empty.loading && exactlyMs == null) a11y.rememberWordless()
                return !empty.loading
            }
            waited = true
            delay(200)
        }
        if (waited) delay(300) // the first words are there, the rest of the page follows
        return true
    }

    private fun JSONObject.putLoading(drawn: Boolean): JSONObject =
        if (drawn) this else put("still_loading", true).put("next", "It is open but still loading. If the picture shows nothing useful yet, use wait_seconds; do not open it a second time.")

    /** Stars, ticks and follows this task has put on, by the name of the control. */
    private val switchedOn = java.util.Collections.synchronizedSet(HashSet<String>())
    private var leftOn = ""

    /** A model that does "all of them" meets its own finished ones again and switches them off. Said once for each; whoever means it calls again. */
    private fun alreadyOn(el: UiElement): String? {
        val place = "${el.primaryLabel()}@${el.normCenterX / 10},${el.normCenterY / 10}"
        if (!el.selected && el.checked != true || switchKey(el) !in switchedOn || leftOn == place) return null
        leftOn = place
        return "Nothing was touched: this '${el.primaryLabel().take(40)}' is on already, and touching it would switch it off. If it is meant to be off, repeat exactly the same call. " +
            "Otherwise go on with one that is not on; there may be more further down."
    }

    private fun switchKey(el: UiElement) = "${el.viewId}|${el.className}|" + el.contentDesc.ifEmpty { if (el.viewId.isEmpty()) el.text else "" }

    /** What a touch has switched. A model does not see a small star change, and pressed it again. */
    private fun JSONObject.putSwitched(before: UiElement, screenBefore: ScreenSnapshot, after: ScreenSnapshot): JSONObject {
        if (after.packageName != screenBefore.packageName) return this
        val now = LiveTarget.sameControl(before, after.elements) ?: return this
        if (now.selected != before.selected) put("now_selected", now.selected)
        if (now.checked != before.checked && now.checked != null) put("now_checked", now.checked)
        // One of several, like a tab: choosing it has let another one go. Pressing it again does something else than switching it off.
        val oneOfSeveral = LiveTarget.letGo(screenBefore.elements, after.elements)
        if (!oneOfSeveral && (now.selected && !before.selected || now.checked == true && before.checked == false)) switchedOn.add(switchKey(before))
        if (before.selected && !now.selected || before.checked == true && now.checked == false) put("switched", "This was on before and is off now.")
        return this
    }

    /** Hands the early picture out once. One that is too old shows another moment, so it is thrown away. */
    private suspend fun takeEarlyShot(maxAgeMs: Long = 450L): android.graphics.Bitmap? {
        val (at, shot) = earlyShot ?: return null
        earlyShot = null
        val fresh = SystemClock.uptimeMillis() - at <= maxAgeMs
        val picture = shot.await()
        if (fresh) return picture
        picture?.recycle()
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
        if (isPrivacyShieldActive(a11y).first) {
            takeEarlyShot()?.recycle()
            return null
        }
        val jpeg = withTimeoutOrNull(1_800L) {
            val bmp = takeEarlyShot() ?: a11y?.captureScreenSmart(onHudHideForCapture) ?: run {
                if (!ShizukuBridge.isReady()) return@withTimeoutOrNull null
                onHudHideForCapture(true)
                delay(35)
                try { ShizukuBridge.captureScreenBitmap() } finally { onHudHideForCapture(false) }
            } ?: return@withTimeoutOrNull null
            try {
                notePicture(bmp)
                rememberPicture(bmp, snap)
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
        if (shielded && shieldedPkg == context.packageName) {
            return okOutcome(req, JSONObject().put("screen_on", true).put("locked", locked).put("note", OWN_SCREEN_NOTE))
        }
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

        val result = (snap?.let { screenPayload(it, diff = false) } ?: JSONObject().put("elements", JSONArray()))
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

    private suspend fun handleReadScreenText(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val (shielded, shieldedPkg) = isPrivacyShieldActive(a11y)
        if (shielded && shieldedPkg == context.packageName) return okOutcome(req, JSONObject().put("ok", true).put("text", "").put("note", OWN_SCREEN_NOTE))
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
        var fullText = a11y.readFullScreenText()
        var complete: Boolean? = null
        var place = ""
        if (req.arguments.optBoolean("whole_page", false)) {
            val until = SystemClock.uptimeMillis() + WHOLE_PAGE_MS
            val newestLast = a11y.moreAboveAndBelow() == (true to false)
            // To the beginning first: a chat opens at its newest message. Only through the list itself, since pulling a page down reloads it.
            var ups = 0
            while (ups < 15 && SystemClock.uptimeMillis() < until && a11y.moreAboveAndBelow()?.first == true && a11y.scrollPage("up")) {
                ups++
                a11y.settle(firstMs = 350L)
            }
            val fromStart = a11y.moreAboveAndBelow()?.first != true
            val page = PageText().apply { add(a11y.readFullScreenText().lines()) }
            var toEnd = false
            for (i in 1..MAX_PAGES) {
                if (SystemClock.uptimeMillis() > until) break
                val before = a11y.extractSnapshot().structuralHash
                if (!a11y.scrollPage("down")) {
                    val (ax, ay) = a11y.normToPx(500, 780)
                    val (bx, by) = a11y.normToPx(500, 260)
                    a11y.dragPx(ax.toFloat(), ay.toFloat(), bx.toFloat(), by.toFloat())
                }
                a11y.settle(firstMs = 350L)
                if (isPrivacyShieldActive(a11y).first) break
                if (a11y.extractSnapshot().structuralHash == before) {
                    delay(700) // many lists load more only when their end is reached
                    if (a11y.extractSnapshot().structuralHash == before && a11y.moreAboveAndBelow()?.second != true) { toEnd = true; break }
                }
                page.add(a11y.readFullScreenText().lines())
            }
            fullText = page.text(MAX_PAGE_TEXT)
            complete = fromStart && toEnd && fullText.length < MAX_PAGE_TEXT
            // Left at its end, the first "More options" on the screen belonged to another post than the one just read about.
            if (toEnd && !newestLast && a11y.moreAboveAndBelow()?.first == true) {
                val back = SystemClock.uptimeMillis() + WAY_BACK_MS
                while (SystemClock.uptimeMillis() < back && a11y.moreAboveAndBelow()?.first == true) {
                    if (!a11y.scrollPage("up")) break
                    delay(80)
                }
                a11y.settle(firstMs = 200L)
            }
            place = a11y.moreAboveAndBelow().let { m ->
                when {
                    m == null -> ""
                    !m.first -> "at its beginning"
                    !m.second -> "at its end; scroll up before touching anything you read further up"
                    else -> "somewhere in the middle; scroll to what you want to touch"
                }
            }
        }
        onStepRecorded(
            MissionStepSummary(
                "read_screen_text",
                AppStrings.stepSummaryLabel("read_screen_text", "", prefs.uiLanguage),
                verified = fullText.isNotEmpty()
            )
        )
        val snap = if (complete == null) null else a11y.extractSnapshot()
        val picture = snap?.let { capturePostActionFrame(it) }
        if (snap != null) lastDeliveredSnap = snap
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("package", a11y.trueForegroundPackage.ifBlank { a11y.lastForegroundPackage })
                .put("char_count", fullText.length)
                .put("text", fullText)
                .apply {
                    if (complete != null) put("complete", complete)
                    if (complete == false) put("note", "This is not everything: the page is longer than what could be read in one go.")
                    if (complete == null && a11y.moreAboveAndBelow()?.let { it.first || it.second } == true) put("note", "This is only what is visible, there is more above or below. whole_page=true reads all of it in one step.")
                    if (place.isNotEmpty()) put("the_list_stands_now", place)
                    if (snap != null) put("screenshot_attached", picture != null).put("screen_now", screenPayload(snap, diff = false))
                },
            picture
        )
    }

    /** Text that was meant to be sent but is still waiting in its field. */
    @Volatile
    private var unsentText: String? = null

    /** Text that did not get into its field at the last attempt. */
    private var untypedText: String? = null

    /** SkyPilot has been in another app since the last finished task. */
    private var workedElsewhere = false

    private suspend fun handleShowMe(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val (w, h) = a11y.getScreenDimensions()
        val x = req.arguments.optInt("x", -1)
        val y = req.arguments.optInt("y", -1)
        if (x !in 0..1000 || y !in 0..1000) return errorOutcome(req, "x and y must be 0..1000 on the picture's grid.")
        onShowMe(x * w / 1000f, y * h / 1000f, req.arguments.optString("caption").trim().take(80))
        delay(400)
        return okOutcome(req, JSONObject().put("ok", true).put("note", "The user sees the pointer there. Nothing was tapped."))
    }

    /** How the model got to its last answer, for the second opinion. */
    @Volatile
    var lastWorking: String = ""
        private set

    /** What the last report said about lists and about finding nothing. */
    var lastItems = ""
        private set
    var lastNothingFound = false
        private set

    /** The last report was made on a page that asks for a password. */
    var lastAtLogin = false
        private set

    private suspend fun handleReportResult(req: ToolCallRequest): ToolCallOutcome {
        lastItems = req.arguments.optString("items").trim().take(300)
        lastNothingFound = req.arguments.optBoolean("nothing_found", false)
        lastWorking = req.arguments.optString("working").trim().take(600)
        delay(700) // let a message leave or a page finish loading before it is judged
        val snap = SkyPilotAccessibilityService.instance?.extractSnapshot()
        val jpeg = capturePostActionFrame(snap)
        lastDeliveredSnap = snap
        lastAtLogin = snap?.elements?.any { it.isPassword && it.editable } == true
        // Ending on SkyPilot's own screen after working in another app is always an accident, usually one "back" too many.
        val leftForOwnScreen = workedElsewhere && isPrivacyShieldActive(SkyPilotAccessibilityService.instance).second == context.packageName
        val untyped = untypedText?.takeIf { want -> snap?.elements?.none { TypedText.compare(it.text, want) == TypedText.Match.EXACT } == true }
        val unsent = unsentText?.takeIf { TypedText.compare(snap?.typedInput().orEmpty(), it) == TypedText.Match.EXACT }
        val missing = onResultReported(
            req.arguments.optBoolean("completed", false),
            bareNumber(req.arguments.optString("result").trim().take(300)),
            unsent?.let { "The text \"${it.take(60)}\" is still in the input field, so it was not sent. Tap the app's send button once." }
                ?: untyped?.let { "The text \"${it.take(60)}\" was never written: typing it failed. Call type_text again with clear_first=true and look at field_now." }
                ?: OWN_SCREEN_NOTE.takeIf { leftForOwnScreen },
            jpeg
        ) ?: return okOutcome(
            req.also { workedElsewhere = false; untypedText = null },
            JSONObject().put("ok", true).put("accepted", true)
                .put("next", "The task is over. Say the result in one short sentence, then wait silently. Do not touch the phone until the user asks for something new.")
        )
        return okVisualOutcome(
            req,
            JSONObject().put("ok", true).put("accepted", false).put("instruction", missing)
                .put("screenshot_attached", jpeg != null)
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
            jpeg
        )
    }

    private val lastPictures = ArrayDeque<ByteArray>()

    /** The last screens the working model saw, for the advisor. */
    fun recentPictures(): List<ByteArray> = synchronized(lastPictures) { lastPictures.toList() }

    private val writtenOnce = java.util.Collections.synchronizedSet(HashSet<String>())
    private val doubted = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Two mistakes that cannot be taken back once a message is out: a date in the wrong year, and the same message a second time after a
     * check has opened the task again. Each is stopped once; whoever means it calls again. A form has several fields: there one warning
     * for all of them is enough, because a mail once went out half empty after each field had been refused.
     */
    private fun holdBack(text: String, verb: String, where: String, inForm: Boolean = false): String? {
        val words = text.trim().lowercase()
        if (words.length < 8) return null
        val today = java.time.LocalDate.now()
        val odd = farDate(words, today, taskWords())
        if (odd != null && doubted.add("year $words")) {
            return "Nothing was $verb. The text says $odd, but today is $today and the request does not name ${odd.year}. Correct the year, or do it again unchanged if ${odd.year} is really meant."
        }
        val key = "$words|$where"
        if (isReopened() && key in writtenOnce && doubted.add(if (inForm) "again in a form" else "again $key")) {
            return "Nothing was $verb. You wrote exactly this before in this task. Look whether it has gone out (the chat, the Sent folder): then it is done, report it. Only if it really did not arrive, do it again."
        }
        writtenOnce.add(key)
        return null
    }

    /** What the model wrote down for later in this task. It comes back with every result, because older screens are forgotten. */
    @Volatile
    var taskNotes = ""
        private set

    private fun handleUpdatePlan(req: ToolCallRequest): ToolCallOutcome {
        if (req.arguments.has("notes")) taskNotes = req.arguments.optString("notes").trim().take(900)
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
        val expectedLabel = req.arguments.optString("expected_label").trim()
        val read = a11y.getSnapshotByEpoch(requestedEpoch) ?: a11y.extractSnapshot()
        // The same number means another element on another screen; only a label can still identify it.
        if (requestedEpoch != null && read.epoch != requestedEpoch && expectedLabel.isEmpty()) {
            return staleScreenOutcome(req, a11y, requestedEpoch)
        }

        val id = req.arguments.optInt("id", -1)
        val longPress = req.arguments.optBoolean("long_press", false)
        // The number was read from one screen, the touch lands on another: what is there now decides, and is what the owner is asked about.
        val snap = a11y.liveSnapshot()
        val numbered = read.elements.firstOrNull { it.id == id }
        var el = if (snap === read) numbered else numbered?.let { LiveTarget.pick(read.elements, snap.elements, it) }
        var autoRecoveredByLabel = false
        var driftedOriginalLabel = ""

        // Several icons without a name side by side: the number alone once sent a mail five times instead of attaching a file to it.
        if (el != null && el.isUnnamedIcon() && expectedLabel.none { it.isLetterOrDigit() } && iconsBeside(snap, el).size > 1) return unnamedIconOutcome(req, a11y, snap, el, "")

        // Verify expected_label against the element at `id`; if IDs shifted, auto-heal via live tree!
        if (expectedLabel.isNotEmpty()) {
            val actualMatchesExpected = numbered != null && (
                UiTreeExtractor.labelMatchScore(numbered.primaryLabel(), expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(numbered.contentDesc, expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(numbered.text, expectedLabel) > 0 ||
                    UiTreeExtractor.labelMatchScore(expectedLabel, numbered.primaryLabel()) > 0
                )
            if (!actualMatchesExpected) {
                driftedOriginalLabel = numbered?.primaryLabel().orEmpty()
                val liveMatches = a11y.findElementsByText(expectedLabel, exact = false)
                val there = el
                val inside = there != null && there.clickable && !there.editable && liveMatches.any {
                    !it.editable && there.boundsPx.contains(it.boundsPx.centerX(), it.boundsPx.centerY())
                }
                if (inside) {
                    // The number was right: the words belong to something inside that row.
                } else if (liveMatches.isNotEmpty()) {
                    el = liveMatches.first()
                    autoRecoveredByLabel = true
                    Log.i(TAG, "tap_element id=$id drifted ('$driftedOriginalLabel' != '$expectedLabel'); auto-recovered -> '${el.primaryLabel()}'")
                } else if (there?.isUnnamedIcon() == true) {
                    return unnamedIconOutcome(req, a11y, snap, there, expectedLabel)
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
                            .put("screen_now", screenPayload(freshSnap, diff = false))
                    )
                }
            }
        }

        if (el == null && numbered != null) return staleScreenOutcome(req, a11y, read.epoch, numbered.primaryLabel())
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
                    .put("screen_now", screenPayload(freshSnap, diff = false))
            )
        }

        if (!longPress) alreadyOn(el)?.let { return visualError(req, a11y, it) }
        enforceTapTargetConfirmation(req, el.primaryLabel(), el.viewId, a11y)?.let { return it }

        val (cx, cy) = a11y.touchPoint(el) ?: return hiddenOutcome(req, a11y, el)

        // Pre-Tap visual aiming reticle (140ms) before touching
        if (prefs.aimReticleEnabled) {
            onPreTapAim(cx.toFloat(), cy.toFloat(), el.primaryLabel())
            delay(prefs.pointerTravelMs)
        }

        val touchedAt = SystemClock.uptimeMillis()
        var ok = if (prefs.preferShizuku && ShizukuBridge.isReady() && !longPress) {
            a11y.pastOwnWindows(cx.toFloat(), cy.toFloat()) { ShizukuBridge.tap(cx, cy) } || a11y.tapPx(cx.toFloat(), cy.toFloat())
        } else {
            a11y.tapPx(cx.toFloat(), cy.toFloat(), if (longPress) 750L else 60L)
        }

        var afterSnap = screenAfterTouch(a11y, snap.structuralHash, touchedAt, button = el)
        var changed = afterSnap.structuralHash != snap.structuralHash
        var usedFallbackClick = false

        // Only when the gesture itself failed: a slow screen looks unchanged, and a second tap could order or send twice.
        if (!ok && !longPress) {
            if (a11y.performClickOnBounds(el.boundsPx, false)) {
                usedFallbackClick = true
                ok = true
                delay(260)
                takeEarlyShot(maxAgeMs = 0L)?.recycle()
                afterSnap = a11y.extractSnapshot()
                changed = afterSnap.structuralHash != snap.structuralHash
            }
        }

        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = screenPayload(afterSnap)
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
                .put("touched", el.primaryLabel().take(60))
                .putSwitched(el, snap, afterSnap)
                .put("auto_recovered_by_label", autoRecoveredByLabel)
                .apply { if (autoRecoveredByLabel && driftedOriginalLabel.isNotEmpty()) put("drifted_id_label", driftedOriginalLabel) }
                .put("used_fallback_click", usedFallbackClick)
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    /** Shows the row of the icon enlarged, so that the next touch can be a certain one. */
    /** A mail app's "Send" is often only a drawing: where the drawings are saves guessing at coordinates. */
    private fun namelessIcons(snap: ScreenSnapshot): String {
        val icons = snap.elements.filter { it.isUnnamedIcon() && it.normRight - it.normLeft < 200 }.take(10)
        return if (icons.isEmpty()) "" else " There are icons without a name, at " + icons.joinToString { "(${it.normCenterX}, ${it.normCenterY})" } +
            ". If it is one of them, decide by the drawing in the picture (zoom shows it larger) and use tap(x, y) with exactly these numbers."
    }

    private fun iconsBeside(snap: ScreenSnapshot, el: UiElement) = snap.elements.filter { it.isUnnamedIcon() && abs(it.normCenterY - el.normCenterY) < 30 }.sortedBy { it.normCenterX }

    private suspend fun unnamedIconOutcome(req: ToolCallRequest, a11y: SkyPilotAccessibilityService, snap: ScreenSnapshot, el: UiElement, wanted: String): ToolCallOutcome {
        val row = iconsBeside(snap, el)
        val picture = magnified(a11y, snap, 0, el.normCenterY - 35, 1000, el.normCenterY + 35) ?: capturePostActionFrame(snap)
        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            isError = true,
            inlineJpegBytes = picture,
            resultJson = JSONObject()
                .put("ok", false)
                .put("error", "Nothing was touched: element id=${el.id} is an icon without a name" + (if (wanted.isEmpty()) "" else ", so nobody can tell whether it is '$wanted'") +
                    ". The picture shows its row enlarged, with the x coordinates on top. Icons without a name in this row: " +
                    row.joinToString { "x=${it.normCenterX}" } + ", all at y=${el.normCenterY}. Decide by the drawing which one you need (a paper clip attaches, a paper plane sends), then use tap(x, y).")
                .put("screenshot_attached", picture != null)
        )
    }

    /** A part of the screen at full sharpness. Null while something private is visible. */
    private suspend fun magnified(a11y: SkyPilotAccessibilityService, snap: ScreenSnapshot, left: Int, top: Int, right: Int, bottom: Int): ByteArray? {
        if (!unlockManager.isScreenOn() || isPrivacyShieldActive(a11y).first) return null
        val bmp = withTimeoutOrNull(1_800L) { a11y.captureScreenSmart(onHudHideForCapture) } ?: return null
        return try {
            ScreenAnnotator.magnify(bmp, snap, left, top, right, bottom)
        } finally {
            bmp.recycle()
        }
    }

    private suspend fun handleZoom(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val factor = req.arguments.optDouble("factor", 3.0).coerceIn(1.5, 6.0)
        val half = (500 / factor).toInt()
        val x = req.arguments.optInt("x", 500).coerceIn(half, 1000 - half)
        val y = req.arguments.optInt("y", 500).coerceIn(half, 1000 - half)
        val picture = magnified(a11y, a11y.extractSnapshot(), x - half, y - half, x + half, y + half) ?: return errorOutcome(req, "This part of the screen cannot be shown.")
        onToolVisualFrameSent()
        return okVisualOutcome(req, JSONObject().put("ok", true).put("shows", "x ${x - half}..${x + half}, y ${y - half}..${y + half}")
            .put("note", "The numbers along the edges are the coordinates tap(x, y) takes.").put("screenshot_attached", true), picture)
    }

    /** Touching it anyway would press the floating window: a video once swallowed a "3" and an "=" of a calculation. */
    private suspend fun hiddenOutcome(req: ToolCallRequest, a11y: SkyPilotAccessibilityService, el: UiElement): ToolCallOutcome {
        val fresh = a11y.extractSnapshot()
        val jpeg = capturePostActionFrame(fresh)
        lastDeliveredSnap = fresh
        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            isError = true,
            inlineJpegBytes = jpeg,
            resultJson = JSONObject()
                .put("ok", false)
                .put("error", "'${el.primaryLabel()}' is hidden by a floating window, so nothing was touched. ${TapSequence.MOVE_IT}")
                .put("screenshot_attached", jpeg != null)
                .put("screen_now", screenPayload(fresh, diff = false))
        )
    }

    private suspend fun staleScreenOutcome(req: ToolCallRequest, a11y: SkyPilotAccessibilityService, epoch: Long, gone: String = ""): ToolCallOutcome {
        val fresh = a11y.extractSnapshot()
        val jpeg = capturePostActionFrame(fresh)
        lastDeliveredSnap = fresh
        return ToolCallOutcome(
            callId = req.callId,
            name = req.name,
            isError = true,
            inlineJpegBytes = jpeg,
            resultJson = JSONObject()
                .put("ok", false)
                .put("error", if (gone.isEmpty()) "Screen epoch $epoch is too old, so nothing was done. Choose the element again from screen_now."
                    else "Nothing was touched: '${gone.take(60)}' belongs to an earlier screen (epoch $epoch) and is not there any more. Look at screen_now; perhaps what you wanted has already happened.")
                .put("screenshot_attached", jpeg != null)
                .put("screen_now", screenPayload(fresh, diff = false))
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

        val beforeSnap = a11y.liveSnapshot()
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
                    .put("error", "No visible element matching '$query' found on screen. Inspect the fresh screenshot and visible labels." + namelessIcons(freshSnap))
                    .put("visible_sample", JSONArray(nearby))
                    .put("screenshot_attached", freshJpeg != null)
                    .put("screen_now", screenPayload(freshSnap, diff = false))
            )
        }

        // Whoever counts, counts from the top. Asked for the fifth of three, nothing is touched: it used to be the first one.
        val inOrder = if (req.arguments.has("occurrence")) LiveTarget.inReadingOrder(matches) else emptyList()
        val counted = occurrence > 0 || inOrder.count { it.inList } > 1
        val el = (if (counted) LiveTarget.number(occurrence, inOrder) else matches.first()) ?: return visualError(
            req, a11y, "Nothing was touched: there are only ${inOrder.size} matches for '$query' on this screen, counted from 0: " +
                inOrder.take(12).mapIndexed { i, m -> "$i '${m.primaryLabel().take(30)}' at y=${m.normCenterY}" }.joinToString("; ") + ". Scroll if the one you want is further down."
        )
        if (!longPress) alreadyOn(el)?.let { return visualError(req, a11y, it) }
        enforceTapTargetConfirmation(req, el.primaryLabel(), el.viewId, a11y)?.let { return it }
        val (cx, cy) = a11y.touchPoint(el) ?: return hiddenOutcome(req, a11y, el)

        if (prefs.aimReticleEnabled) {
            onPreTapAim(cx.toFloat(), cy.toFloat(), el.primaryLabel())
            delay(prefs.pointerTravelMs)
        }

        val touchedAt = SystemClock.uptimeMillis()
        var ok = if (prefs.preferShizuku && ShizukuBridge.isReady() && !longPress) {
            a11y.pastOwnWindows(cx.toFloat(), cy.toFloat()) { ShizukuBridge.tap(cx, cy) } || a11y.tapPx(cx.toFloat(), cy.toFloat())
        } else {
            a11y.tapPx(cx.toFloat(), cy.toFloat(), if (longPress) 750L else 60L)
        }

        var afterSnap = screenAfterTouch(a11y, beforeSnap.structuralHash, touchedAt, button = el)
        var changed = afterSnap.structuralHash != beforeSnap.structuralHash
        var usedFallbackClick = false

        if (!ok && !longPress) {
            if (a11y.performClickOnBounds(el.boundsPx, false)) {
                usedFallbackClick = true
                ok = true
                delay(260)
                takeEarlyShot(maxAgeMs = 0L)?.recycle()
                afterSnap = a11y.extractSnapshot()
                changed = afterSnap.structuralHash != beforeSnap.structuralHash
            }
        }

        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = screenPayload(afterSnap)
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
                .put("match_count", if (counted) inOrder.size else matches.size)
                .putSwitched(el, beforeSnap, afterSnap)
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
        // Required even with Shizuku: without it there is no way to check what is being tapped.
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val (xPx, yPx) = a11y.normToPx(xNorm, yNorm)
        val beforeSnap = a11y.extractSnapshot()
        val hitEl = elementAt(beforeSnap, xPx, yPx)
        hitEl?.let { on -> alreadyOn(on)?.let { return visualError(req, a11y, it) } }
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        val beforeHash = beforeSnap.structuralHash

        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(prefs.pointerTravelMs)
        }

        val touchedAt = SystemClock.uptimeMillis()
        val ok = when {
            prefs.preferShizuku && ShizukuBridge.isReady() ->
                a11y.pastOwnWindows(xPx.toFloat(), yPx.toFloat()) { ShizukuBridge.tap(xPx, yPx) } || a11y.tapPx(xPx.toFloat(), yPx.toFloat())
            else -> a11y.tapPx(xPx.toFloat(), yPx.toFloat())
        }

        val afterSnap = screenAfterTouch(a11y, beforeHash, touchedAt, button = hitEl)
        val changed = afterSnap.structuralHash != beforeHash
        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = screenPayload(afterSnap)
        lastDeliveredSnap = afterSnap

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
                .apply { hitEl?.let { put("touched", if (it.isUnnamedIcon()) "icon without a name at $xNorm,$yNorm" else it.primaryLabel().take(60)).putSwitched(it, beforeSnap, afterSnap) } }
                .put("screen_changed", changed)
                .put("screenshot_attached", postJpeg != null)
                .put("screen_now", payload),
            postJpeg
        )
    }

    /** What each row of touches of this task brought up, to notice when the same one is entered again. */
    private val sequencesDone = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun labelsIn(screen: JSONObject): List<String> {
        val shown = screen.optJSONArray("elements") ?: return emptyList()
        return (0 until shown.length()).mapNotNull { shown.optJSONObject(it)?.optString("label")?.trim()?.takeIf(String::isNotEmpty) }
    }

    private suspend fun handleTapSequence(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val raw = req.arguments.optString("steps")
        val parsed = TapSequence.parse(raw)
        parsed.problem?.let { return errorOutcome(req, it) }
        val before = a11y.extractSnapshot()
        var lookingMs = 0L
        val hands = object : TapSequence.Hands {
            override fun app(): String =
                if (isPrivacyShieldActive(a11y).first) "" else a11y.refreshTrueForegroundPackage()

            override fun find(step: TapSequence.Step): TapSequence.Target? {
                val from = System.currentTimeMillis()
                return locate(step).also { lookingMs += System.currentTimeMillis() - from }
            }

            private val known = HashMap<TapSequence.Step, UiElement>()
            private var windowsThen = emptySet<Int>()

            private fun locate(step: TapSequence.Step): TapSequence.Target? = when (step) {
                is TapSequence.Step.Label -> {
                    val windowsNow = a11y.appWindowIds()
                    if (windowsNow != windowsThen) known.clear()
                    windowsThen = windowsNow
                    // Only the whole label or a whole word of it: a near match may do for one touch, not for a row of them.
                    val el = known[step]?.takeIf { it.isStillThere() } ?: a11y.findElementsByText(step.text, exact = true).firstOrNull()
                        ?: a11y.findElementsByText(step.text).firstOrNull { el ->
                            maxOf(UiTreeExtractor.labelMatchScore(el.text, step.text), UiTreeExtractor.labelMatchScore(el.contentDesc, step.text)) >= WHOLE_WORD
                        }
                    if (el != null) known[step] = el else known.remove(step)
                    el?.let {
                        val at = a11y.touchPoint(it)
                        TapSequence.Target(it.primaryLabel(), it.viewId, at?.first ?: 0, at?.second ?: 0, covered = at == null)
                    }
                }
                is TapSequence.Step.Wait -> null
                is TapSequence.Step.Point -> {
                    val (x, y) = a11y.normToPx(step.x, step.y)
                    val el = elementAt(a11y.extractSnapshot(), x, y)
                    TapSequence.Target(el?.primaryLabel().orEmpty(), el?.viewId.orEmpty(), x, y)
                }
            }

            override fun now() = SystemClock.uptimeMillis()

            override suspend fun touch(target: TapSequence.Target, at: Long): Long? {
                if (prefs.aimReticleEnabled) onPreTapAim(target.x.toFloat(), target.y.toFloat(), target.label)
                return a11y.tapAt(target.x.toFloat(), target.y.toFloat(), at)
            }

            override suspend fun pause(ms: Long) = delay(ms)

            override suspend fun noticed(at: Long, within: Long): TapSequence.Notice {
                while (a11y.lastClickSeenAt < at) {
                    if (SystemClock.uptimeMillis() > at + within) {
                        return if (a11y.lastChangeSeenAt >= at) TapSequence.Notice.CHANGED else TapSequence.Notice.NOTHING
                    }
                    delay(10)
                }
                return TapSequence.Notice.PRESSED
            }
        }
        val startedAt = System.currentTimeMillis()
        val app = hands.app()
        val lag = prefs.clockLagMs(app)
        val report = TapSequence.run(parsed.steps, hands, lag)
        Log.i(TAG, "Sequence: ${report.done.size} touched, waits ${report.waits}, pressed again ${report.again}, in ${System.currentTimeMillis() - startedAt}ms, looking took ${lookingMs}ms")

        settleAndShoot(a11y)
        val after = a11y.extractSnapshot()
        val changed = after.structuralHash != before.structuralHash
        val postJpeg = capturePostActionFrame(after)
        val payload = screenPayload(after)
        lastDeliveredSnap = after
        val complete = report.why == null
        val shown = TapSequence.soleWait(parsed.steps)?.takeIf { complete }?.let { wanted ->
            val now = ClockLag.shownMs(after.elements.flatMap { listOf(it.text, it.contentDesc) })
            val earlier = ClockLag.shownMs(before.elements.flatMap { listOf(it.text, it.contentDesc) })
            ClockLag.learn(lag, wanted, earlier, now)?.let { prefs.setClockLagMs(app, it) }
            Log.i(TAG, "Clock: wanted ${wanted}ms, shown ${now}ms, lag $lag -> ${prefs.clockLagMs(app)}ms")
            now
        }
        if (report.done.isNotEmpty()) {
            onStepRecorded(
                MissionStepSummary(
                    "tap_sequence",
                    AppStrings.stepSummaryLabel("tap_sequence", TapSequence.preview(raw).take(40), prefs.uiLanguage),
                    argsJson = req.arguments.toString(),
                    verified = complete && changed
                )
            )
        }
        val result = JSONObject()
            .put("ok", complete)
            .put("touched", JSONArray(report.done))
            .put("screenshot_attached", postJpeg != null)
            .put("screen_now", payload)
        // First of all what came of it: among thirty controls a fast model once missed the result and calculated it seven times.
        val appeared = TapSequence.appeared(labelsIn(before.toSummaryJson()), labelsIn(payload))
        if (complete && appeared.isNotEmpty()) {
            result.put("now_on_the_screen", JSONArray(appeared))
            if (sequencesDone.put(raw.trim(), appeared) == appeared) {
                result.put("note", "You did exactly this before, with the same result. Do not do it again. If this is what was asked for, report it.")
            }
        }
        result.put("screen_changed", changed)
        if (report.waits.isNotEmpty()) result.put("measured_waits_ms", JSONArray(report.waits))
        shown?.let { result.put("the_app_shows_seconds", it / 1000.0) }
        report.why?.let { result.put("error", it) }
        return ToolCallOutcome(callId = req.callId, name = req.name, isError = !complete, inlineJpegBytes = postJpeg, resultJson = result)
    }

    private suspend fun handleDoubleTap(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val xNorm = req.arguments.optInt("x", 500)
        val yNorm = req.arguments.optInt("y", 500)
        val (xPx, yPx) = a11y.normToPx(xNorm, yNorm)
        val hitEl = elementAt(a11y.extractSnapshot(), xPx, yPx)
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(prefs.pointerTravelMs)
        }
        val ok = a11y.doubleTapPx(xPx.toFloat(), yPx.toFloat())
        settleAndShoot(a11y)
        val after = a11y.extractSnapshot()
        val postJpeg = capturePostActionFrame(after)
        val payload = screenPayload(after)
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
        val hitEl = elementAt(a11y.extractSnapshot(), xPx, yPx)
        enforceTapTargetConfirmation(req, hitEl?.primaryLabel().orEmpty(), hitEl?.viewId.orEmpty(), a11y)?.let { return it }
        if (prefs.aimReticleEnabled) {
            onPreTapAim(xPx.toFloat(), yPx.toFloat(), "")
            delay(prefs.pointerTravelMs)
        }
        val ok = a11y.tapPx(xPx.toFloat(), yPx.toFloat(), dur)
        settleAndShoot(a11y)
        val after = a11y.extractSnapshot()
        val postJpeg = capturePostActionFrame(after)
        val payload = screenPayload(after)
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
            ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val x1n = req.arguments.optInt("x1", 500)
        val y1n = req.arguments.optInt("y1", 700)
        val x2n = req.arguments.optInt("x2", 500)
        val y2n = req.arguments.optInt("y2", 300)
        val dur = req.arguments.optInt("duration_ms", 320).coerceIn(80, 2500)
        val beforeHash = a11y.lastSnapshot?.structuralHash ?: 0

        val (saidX1, y1) = a11y.normToPx(x1n, y1n)
        val (x2, y2) = a11y.normToPx(x2n, y2n)
        // Starting inside the strip of Android's back gesture would leave the app instead of moving something in it.
        val edge = a11y.backGestureWidth()
        val width = a11y.normToPx(1000, 0).first
        val x1 = if (edge > 0 && abs(x2 - saidX1) > abs(y2 - y1)) saidX1.coerceIn(edge + 8, (width - edge - 8).coerceAtLeast(edge + 8)) else saidX1
        // Android treats a swipe that barely moves as a tap, so it gets the same check as a tap.
        val density = context.resources.displayMetrics.density
        if (kotlin.math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()) < MIN_SWIPE_DP * density) {
            val hit = elementAt(a11y.extractSnapshot(), x1, y1)
            enforceTapTargetConfirmation(req, hit?.primaryLabel().orEmpty(), hit?.viewId.orEmpty(), a11y)?.let { return it }
        }
        if (prefs.aimReticleEnabled) {
            onSwipeTrail(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
        }

        val ok = when {
            prefs.preferShizuku && ShizukuBridge.isReady() ->
                a11y.pastOwnWindows(x1.toFloat(), y1.toFloat()) { ShizukuBridge.swipe(x1, y1, x2, y2, dur) } || a11y.swipePx(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur.toLong())
            else -> a11y.swipePx(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur.toLong())
        }
        settleAndShoot(a11y)
        val snap = a11y.extractSnapshot()
        val changed = snap.structuralHash != beforeHash
        val postJpeg = capturePostActionFrame(snap)
        val payload = screenPayload(snap)
        lastDeliveredSnap = snap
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
        val a11y = SkyPilotAccessibilityService.instance ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val said = "${req.arguments.optString("direction")} ${req.arguments.optString("amount")}".lowercase()
        val dir = listOf("down", "up", "right", "left").firstOrNull { it in said }
            ?: return errorOutcome(req, "direction must be one of: down, up, left, right. Nothing was scrolled.")
        val large = "large" in said
        val until = req.arguments.optString("until_text").trim()
        val toEnd = req.arguments.optBoolean("to_end", false)
        val searching = until.isNotEmpty() || toEnd
        val place = if (req.arguments.has("x") && req.arguments.has("y")) a11y.normToPx(req.arguments.optInt("x"), req.arguments.optInt("y")) else null
        val deadline = SystemClock.uptimeMillis() + SEARCH_SCROLL_MS
        fun found() = until.isNotEmpty() && a11y.findElementsByText(until, exact = false).any { !it.editable }

        val span = if (large || searching) 620 else if ("small" in said) 260 else 440
        val (x1, y1, x2, y2) = when (dir) {
            "down" -> Quad(500, 500 + span / 2, 500, 500 - span / 2)
            "up" -> Quad(500, 500 - span / 2, 500, 500 + span / 2)
            "right" -> Quad(500 + span / 2, 500, 500 - span / 2, 500)
            else -> Quad(500 - span / 2, 500, 500 + span / 2, 500)
        }.let { q ->
            // A strip of choices or a side list is pulled where it lies.
            if (place == null) q
            else if (dir == "left" || dir == "right") q.copy(b = req.arguments.optInt("y").coerceIn(40, 960), d = req.arguments.optInt("y").coerceIn(40, 960))
            else q.copy(a = req.arguments.optInt("x").coerceIn(60, 940), c = req.arguments.optInt("x").coerceIn(60, 940))
        }
        var hash = a11y.extractSnapshot().structuralHash
        var moved = false
        var atEnd = false
        var there = found()
        var pages = 0
        while (!there && !atEnd && pages < (if (searching) MAX_PAGES else 1) && SystemClock.uptimeMillis() < deadline) {
            pages++
            // Whole pages go through the list itself. It has no momentum, and it knows when it has reached its end.
            if (!((large || searching || place != null) && a11y.scrollPage(dir, place))) {
                val (ax, ay) = a11y.normToPx(x1, y1)
                val (bx, by) = a11y.normToPx(x2, y2)
                if (prefs.aimReticleEnabled) onSwipeTrail(ax.toFloat(), ay.toFloat(), bx.toFloat(), by.toFloat())
                a11y.dragPx(ax.toFloat(), ay.toFloat(), bx.toFloat(), by.toFloat())
            }
            a11y.settle(firstMs = 350L)
            val now = a11y.extractSnapshot().structuralHash
            if (now != hash) moved = true
            else if (searching) {
                delay(700)
                val later = a11y.extractSnapshot().structuralHash
                if (later == hash) atEnd = true else moved = true
            } else atEnd = true
            hash = a11y.extractSnapshot().structuralHash
            there = found()
        }
        settleAndShoot(a11y)
        val snap = a11y.extractSnapshot()
        val picture = capturePostActionFrame(snap)
        val payload = screenPayload(snap)
        lastDeliveredSnap = snap
        onStepRecorded(MissionStepSummary("scroll", AppStrings.stepSummaryLabel("scroll", dir, prefs.uiLanguage), verified = moved || there))
        return okVisualOutcome(
            req,
            JSONObject().put("ok", true).put("screen_changed", moved).put("end_reached", atEnd)
                .apply { if (toEnd && until.isEmpty() && pages > 2) put("passed_unseen", "${pages - 2} pages went by unseen. To do something with every entry, go page by page with amount=large, or read them all with read_screen_text(whole_page=true).") }
                .apply { if (until.isNotEmpty()) put("found", there) }
                .apply { if (until.isNotEmpty() && !there) put("note", "'$until' did not appear ${if (atEnd) "up to the end in this direction" else "within $pages pages"}. Try the other direction, other words, or the app's own search.") }
                .put("screenshot_attached", picture != null)
                .put("screen_now", payload),
            picture
        )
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
        val submit = req.arguments.optBoolean("submit", false)

        val read = a11y.getSnapshotByEpoch(epoch) ?: a11y.extractSnapshot()
        if (epoch != null && read.epoch != epoch && elementId > 0) return staleScreenOutcome(req, a11y, epoch)
        val snap = a11y.liveSnapshot()
        val focusedIsPassword = snap.elements.firstOrNull { it.focused }?.isPassword == true
        val field = if (elementId > 0) {
            val numbered = read.elements.firstOrNull { it.id == elementId }
                ?: return errorOutcome(req, "Element id=$elementId is not on this screen, so nothing was typed.")
            if (snap === read) numbered else LiveTarget.pick(read.elements, snap.elements, numbered) ?: return staleScreenOutcome(req, a11y, read.epoch, numbered.primaryLabel())
        } else {
            snap.elements.firstOrNull { it.focused && it.editable } ?: snap.elements.firstOrNull { it.editable }
        }
        val tappedIsPassword = elementId > 0 && field?.isPassword == true
        var wanted: android.view.accessibility.AccessibilityNodeInfo? = null
        if (elementId > 0 && field != null) {
            // Focusing taps the element. That is harmless on a text field but not on a button.
            if (!field.editable) {
                enforceTapTargetConfirmation(req, field.primaryLabel(), field.viewId, a11y)?.let { return it }
            }
            val (cxPx, cyPx) = a11y.touchPoint(field) ?: return hiddenOutcome(req, a11y, field)
            wanted = a11y.editableAt(cxPx, cyPx)
            if (prefs.aimReticleEnabled) {
                onPreTapAim(cxPx.toFloat(), cyPx.toFloat(), field.primaryLabel())
                delay(prefs.pointerTravelMs)
            }
            a11y.tapPx(cxPx.toFloat(), cyPx.toFloat(), 60L)
            settleAndShoot(a11y)
            // The keyboard is up once the field is really ready. A search box may first open another page, which takes longer.
            for (i in 0 until 14) if (a11y.keyboardBounds() == null) delay(100) else break
        }
        val looksLikeSearch = searchFieldRegex.containsMatchIn("${field?.hint} ${field?.contentDesc} ${field?.viewId?.substringAfterLast('/')}")
        if (!looksLikeSearch) holdBack(text, "typed", field?.viewId.orEmpty() + field?.hint.orEmpty(), inForm = !submit && snap.elements.count { it.editable } > 1)?.let { return visualError(req, a11y, it) }
        if (submit) enforceSubmitConfirmation(req, field, a11y)?.let { return it }
        // Whoever searches for something new never wants it glued to the last search.
        val clearFirst = req.arguments.optBoolean("clear_first", false) || looksLikeSearch

        // Levels 1 & 2 via AccessibilityService (never submits twice!)
        val typingAt = System.currentTimeMillis()
        var typeRes = a11y.typeIntoFocusedField(text, clearFirst, submit, wanted)
        for (attempt in 1..2) {
            if (typeRes.ok || typeRes.fieldChanged || typeRes.fieldNow.isNotEmpty() || typeRes.submittedViaIme) break
            // Touching a search box often opens another page with the real one: it was not there yet a moment ago.
            delay(600)
            typeRes = a11y.typeIntoFocusedField(text, clearFirst = true, submit, wanted)
        }
        val typedAt = System.currentTimeMillis()
        var isSensitive = typeRes.isPassword || tappedIsPassword || focusedIsPassword || a11y.isFocusedFieldPassword()
        var ok = typeRes.ok
        var fieldNow = typeRes.fieldNow
        var alreadySubmitted = typeRes.submittedViaIme
        var methodUsed = if (ok) "accessibility" else "none"
        // Another attempt inserts at the cursor: it would duplicate text that already landed, or keep text meant to go.
        val mayRetry = !typeRes.fieldChanged && !(clearFirst && typeRes.fieldNow.isNotEmpty())

        // Level 3: Sensitive Clipboard + Shizuku KEYCODE_PASTE (279) — NEVER use clipboard for password fields!
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip = try { cm.primaryClip } catch (_: Throwable) { null }
        // An unreadable clipboard cannot be restored: Level 4 types without it.
        if (!ok && mayRetry && !isSensitive && previousClip != null && ShizukuBridge.isReady()) {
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
                    } else if (focused != null && focused.text != typeRes.fieldNow) {
                        return okOutcome(req, JSONObject().put("ok", false).put("field_now", focused.text)
                            .put("error", "The field changed the pasted text. Check field_now before typing again."))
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
        if (!ok && mayRetry && ShizukuBridge.isReady()) {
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
        if (ok && submit && !alreadySubmitted && !typeRes.enterAddsLine && ShizukuBridge.isReady()) {
            delay(100)
            ShizukuBridge.keyEvent(KeyEvent.KEYCODE_ENTER)
            alreadySubmitted = true
        }

        unsentText = if (ok && submit && !alreadySubmitted && !isSensitive) text else null
        untypedText = if (!ok && !isSensitive) text else null
        delay(260)
        val afterSnap = a11y.extractSnapshot()
        val changed = afterSnap.structuralHash != snap.structuralHash
        val snappedAt = System.currentTimeMillis()
        val postJpeg = capturePostActionFrame(afterSnap)
        val payload = screenPayload(afterSnap)
        Log.i(TAG, "Tool type_text timing: typing=${typedAt - typingAt}ms, until snapshot=${snappedAt - typedAt}ms, " +
            "picture=${System.currentTimeMillis() - snappedAt}ms")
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
                .apply { if (typeRes.reformatted) put("note", "The field reformatted the text. Check field_now.") }
                .put("method", methodUsed)
                .put("typed", if (isSensitive) "[REDACTED]" else text)
                .put("field_now", if (isSensitive) "[REDACTED]" else fieldNow)
                .put("submitted", alreadySubmitted)
                .apply {
                    val before = field?.takeIf { clearFirst && ok && !isSensitive && !looksLikeSearch && !it.isPassword && it.text != it.hint && !isPrivacyShieldActive(a11y).first }?.text?.trim().orEmpty()
                    if (before.isNotEmpty() && before != text.trim()) put("replaced", "The field held \"${before.take(60)}\" before. If the app had filled that in itself, put it back.")
                    if (typeRes.enterAddsLine) put("next", "Not sent: Enter adds a line in this app. Check field_now, then tap its send button once.")
                    if (!ok) put("next", "field_now is not what was asked. Do not send it. Call type_text again with clear_first=true.")
                }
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
                    .put("number", c.number)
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
                .apply { if (matches.isEmpty()) put("note", NO_CONTACT_NOTE) }
        )
    }

    private suspend fun handleWhatsappSend(req: ToolCallRequest): ToolCallOutcome {
        val message = req.arguments.optString("message").trim()
        val autoTapSend = req.arguments.optBoolean("auto_tap_send", true)
        if (message.isEmpty()) return errorOutcome(req, "Missing message.")
        if (context.packageManager.getLaunchIntentForPackage("com.whatsapp") == null) {
            return errorOutcome(req, "WhatsApp is not installed on this phone, so nothing was sent. Use send_sms, or ask the user which app they mean.")
        }
        val name = req.arguments.optString(ARG_TO_NAME)
        val digits = req.arguments.optString(ARG_TO_WHATSAPP)
        if (digits.length < 8) {
            return errorOutcome(req, "The number of '$name' has no country code, and WhatsApp needs one. Ask the user for the full number.")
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
        var sentVerified = false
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
                    // By id only: a label search would also match a chat bubble that contains the word "send".
                    val sendNode = a11y.findNodeByResourceOrLabel("send", null, curPkg)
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
                            delay(prefs.pointerTravelMs)
                        }
                        val tapped = sendNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) ||
                            a11y.tapPx(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
                        sentTapped = tapped
                        // WhatsApp empties the message box once the message has left.
                        for (attempt in 1..8) {
                            if (!tapped) break
                            delay(250)
                            val entry = a11y.findNodeByResourceOrLabel("entry", null, curPkg) ?: continue
                            val left = if (entry.isShowingHintText) "" else entry.text?.toString().orEmpty()
                            if (!left.contains(message.take(12))) {
                                sentVerified = true
                                break
                            }
                        }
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
        val success = waErrorDialog == null && (sentVerified || !autoTapSend)

        onStepRecorded(
            MissionStepSummary(
                toolName = "whatsapp_send",
                arabicLabel = AppStrings.stepSummaryLabel("whatsapp_send", name, prefs.uiLanguage),
                targetLabel = name,
                argsJson = JSONObject().put("recipient", name).put("message_len", message.length).toString(),
                verified = sentVerified
            )
        )

        val result = JSONObject()
            .put("ok", success)
            .put("verified", sentVerified)
            .put("resolved_name", name)
            .put("number", req.arguments.optString(ARG_TO_NUMBER))
            .put("send_tapped", sentTapped)
            .put("screenshot_attached", postJpeg != null)
            .apply {
                if (waErrorDialog != null) put("error", "WhatsApp reported: $waErrorDialog")
                else if (sentTapped && !sentVerified) {
                    put("error", "Send was tapped but the message still appears unsent. Check the screenshot; do not send it again blindly.")
                } else if (autoTapSend && !sentTapped) {
                    put("error", "WhatsApp opened, but the Send button did not appear within 4.5s. Inspect the attached screenshot to tap Send or resolve the prompt.")
                }
                if (snap != null) put("screen_now", screenPayload(snap, diff = false))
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
        if (SystemSwitches.isOn(context, setting) == enabled) {
            // Told outright: a model that did not know this once switched it off and on again.
            ok = true
            note = "It was already ${if (enabled) "on" else "off"}. Nothing had to be changed; do not touch it."
        }
        if (!ok && ShizukuBridge.isReady()) {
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
            ok = SkyPilotAccessibilityService.instance?.let { SystemSwitches.flipInQuickSettings(context, it, setting, enabled) } == true
            if (ok) note = "Switched in the quick settings panel and verified."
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
            note = "NOT changed yet: opened a settings page. Flip the switch there. If it is not on this page, use press_key quick_settings."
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
        return okOutcome(req, JSONObject().put("ok", true).put("verified", ok).put("setting", setting).put("requested_state", enabled).put("user_action_required", !ok).put("note", note))
    }

    private suspend fun handleNavigateTo(req: ToolCallRequest): ToolCallOutcome {
        val dest = req.arguments.optString("destination").trim()
        val mode = req.arguments.optString("mode", "driving").lowercase()
        if (dest.isEmpty()) return errorOutcome(req, "Missing destination.")
        if (Regex("^(https?://|www\\.)", RegexOption.IGNORE_CASE).containsMatchIn(dest)) return errorOutcome(req, "That is a web address, not a place. Use open_url.")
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
        val snap = a11y?.let { drawnScreen(it) }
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
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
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
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
            postJpeg
        )
    }

    private suspend fun handleCalendarAdd(req: ToolCallRequest): ToolCallOutcome {
        val title = req.arguments.optString("title").trim()
        if (title.isEmpty()) return errorOutcome(req, "Missing event title.")
        val saidStart = req.arguments.optString("start").trim()
        val startMs = when {
            saidStart.isNotEmpty() -> LocalTime.parse(saidStart) ?: return errorOutcome(req, "start must look like 2026-03-31 14:30. Nothing was added.")
            req.arguments.optLong("start_epoch_ms", 0L) > 0L -> req.arguments.optLong("start_epoch_ms")
            else -> return errorOutcome(req, "Missing start, for example 2026-03-31 14:30. Nothing was added.")
        }
        val saidEnd = req.arguments.optString("end").trim()
        val endMs = if (saidEnd.isNotEmpty()) LocalTime.parse(saidEnd)?.takeIf { it > startMs } ?: return errorOutcome(req, "end must look like 2026-03-31 15:30 and lie after start. Nothing was added.")
        else startMs + req.arguments.optInt("duration_minutes", 60).coerceIn(5, 1440) * 60_000L
        val readable = "${LocalTime.readable(startMs)} to ${LocalTime.readable(endMs)}"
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
                        return okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("inserted_directly", true).put("calendar_id", calendarId).put("title", title).put("saved_as", readable))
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
        return addInCalendarApp(req, intent, title, readable)
    }

    /**
     * The phone has no calendar this app may write to, so the calendar's own editor is opened with everything filled in, and the event is
     * saved there: that is what was asked for. An editor left open was often forgotten, and the next event never got into it.
     */
    private suspend fun addInCalendarApp(req: ToolCallRequest, intent: Intent, title: String, readable: String): ToolCallOutcome {
        val filledIn = "The calendar's editor is open with everything filled in, but the event is NOT saved yet. Compare the date and time with the request, then press Save (or the tick) once."
        val calendars = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.toSet()
        val a11y = SkyPilotAccessibilityService.instance
        // An editor of its own: an unsaved one that somebody left open would only be brought to the front again, with the old event in it.
        intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        if (a11y == null) {
            context.startActivity(intent)
            return okOutcome(req, JSONObject().put("ok", true).put("verified", false).put("user_action_required", true).put("note", filledIn).put("title", title).put("filled_in", readable))
        }
        val words = UiTreeExtractor.normalizeSearchText(title)
        fun holds() = a11y.extractSnapshot().elements.any { it.editable && UiTreeExtractor.normalizeSearchText(it.text) == words }
        val before = a11y.refreshTrueForegroundPackage()
        // Already filled in and on the screen, from a call before or by the owner: whose dates these are, nobody knows, so it is not saved blindly.
        val already = before in calendars && holds()
        if (!already) context.startActivity(intent)
        val ready = withTimeoutOrNull(5_000L) {
            while (!(a11y.refreshTrueForegroundPackage() in calendars && holds())) delay(200)
            true
        } == true
        var saved = false
        var note = if (ready) filledIn else "The calendar did not show this event. Look at the picture: if the phone asks which calendar to use, that has to be answered first."
        if (ready && !already) {
            a11y.settle(firstMs = 200L)
            val save = a11y.extractSnapshot().elements.filter { it.clickable && !it.editable && !it.disabled && isSaveButton(it.text, it.contentDesc, it.viewId) }.singleOrNull()
            val at = save?.let { a11y.touchPoint(it) }
            if (save != null && at != null) {
                enforceTapTargetConfirmation(req, save.primaryLabel(), save.viewId, a11y)?.let { return it }
                if (a11y.tapPx(at.first.toFloat(), at.second.toFloat(), 60L)) {
                    // Gone twice in a row, and the calendar or the app of before is in front: a question of the phone or a call hides an editor, too.
                    var gone = 0
                    val until = SystemClock.uptimeMillis() + 3_000L
                    while (gone < 2 && SystemClock.uptimeMillis() < until) {
                        delay(220)
                        gone = if (holds() || a11y.refreshTrueForegroundPackage().let { it !in calendars && it != before }) 0 else gone + 1
                    }
                    saved = gone >= 2
                    note = if (saved) "Saved. The calendar may show another day or month now: that is normal, do not add the event again."
                        else "Save was pressed, but it could not be seen whether the event is saved. If the calendar asks something, answer it. Look at that day in the calendar before you add the event again."
                }
            }
        }
        val snap = a11y.extractSnapshot()
        val picture = capturePostActionFrame(snap)
        lastDeliveredSnap = snap
        onStepRecorded(MissionStepSummary("calendar_add", AppStrings.stepSummaryLabel("calendar_add", title, prefs.uiLanguage), verified = saved))
        return okVisualOutcome(
            req,
            JSONObject().put("ok", true).put("verified", saved).put("title", title).put(if (saved) "saved_as" else "filled_in", readable).put("note", note)
                .apply { if (!saved) put("user_action_required", true) }
                .put("screenshot_attached", picture != null)
                .put("screen_now", screenPayload(snap, diff = false)),
            picture
        )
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
            targetApp.isBlank() -> null
            else -> InstalledApps.launchable(context).filter { UiTreeExtractor.labelMatchScore(it.label, targetApp) >= 58 }.minByOrNull { it.label.length }?.packageName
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
        return okOutcome(req, JSONObject().put("ok", true).put("verified", false).put("user_action_required", true).put("note", "Opened the share screen. Nothing is sent yet.").put("target_app", targetApp.ifBlank { "chooser" }))
    }

    /** The file last picked in the system's picker, kept until another one is asked for. */
    private var pickedFile: Triple<String, String, ByteArray>? = null

    private suspend fun handleReadFile(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val wanted = req.arguments.optString("name").trim().substringAfterLast('/')
        val waiting = ReadFileActivity.picked
        val uri: Uri? = when {
            pickedFile != null && (wanted.isEmpty() || pickedFile!!.first.equals(wanted, ignoreCase = true)) -> null
            wanted.isEmpty() -> (if (waiting?.isCompleted == true) waiting.await() else null) ?: return errorOutcome(req, "Give the name of the file.")
            else -> pickFile(a11y, wanted) ?: return visualError(
                req, a11y, (if (searchedStorage) "'$wanted' was not found in the phone's storage" else "'$wanted' is not in the folder the file picker opened") +
                    ". If the picker is still open, go to the right folder there (menu at the top left, or its search), " +
                    "tap the file, and call read_file without a name: that gives you its contents. If the file does not exist, press back."
            )
        }
        if (uri != null) {
            ReadFileActivity.picked = null
            pickedFile = withContext(Dispatchers.IO) { load(uri) } ?: return errorOutcome(req, "This file cannot be read, or it is larger than 12 MB.")
        }
        val (name, mime, bytes) = pickedFile!!
        val question = req.arguments.optString("question").trim()
        val contents = FileContents.read(name, mime, bytes, req.arguments.optString("inside"))
        onStepRecorded(MissionStepSummary("read_file", AppStrings.stepSummaryLabel("read_file", name.take(24), prefs.uiLanguage), verified = true))
        val answer = JSONObject().put("file", name)
        if (contents.text != null) {
            return okOutcome(req, answer.put("ok", true).put("verified", true).put("text", contents.text).apply {
                contents.lines?.let { put("line_count", it) }
                if (contents.note.isNotEmpty()) put("note", contents.note)
            })
        }
        if (contents.note.isNotEmpty()) return errorOutcome(req, contents.note)
        val (ok, words) = withContext(Dispatchers.IO) {
            DocumentAnalyzer.analyzeBytes(prefs.apiKeyFor(com.skypilot.agent.config.AiProvider.GEMINI), bytes, mime, DocumentAnalyzer.exactly(question, counting = question.isNotEmpty() && isCounting()))
        }
        return if (ok) okOutcome(req, answer.put("ok", true).put("verified", true).put("answer", words).apply {
            DocumentAnalyzer.numbered(words).takeIf { it > 2 }?.let { put("numbered_items_counted_by_the_phone", it) }
        }) else errorOutcome(req, "$words Open the file on the screen instead, read it page by page, and use zoom for small print.")
    }

    private suspend fun visualError(req: ToolCallRequest, a11y: SkyPilotAccessibilityService, message: String): ToolCallOutcome {
        val snap = a11y.extractSnapshot()
        val picture = capturePostActionFrame(snap)
        lastDeliveredSnap = snap
        return ToolCallOutcome(
            callId = req.callId, name = req.name, isError = true, inlineJpegBytes = picture,
            resultJson = JSONObject().put("ok", false).put("error", message).put("screenshot_attached", picture != null).put("screen_now", screenPayload(snap, diff = false))
        )
    }

    /** Opens the system's file picker at Downloads and presses the file there, as the owner would. */
    private suspend fun pickFile(a11y: SkyPilotAccessibilityService, wanted: String): Uri? {
        val answer = kotlinx.coroutines.CompletableDeferred<Uri?>()
        ReadFileActivity.picked = answer
        context.startActivity(Intent(context, ReadFileActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        for (i in 0 until 40) if (a11y.refreshTrueForegroundPackage().endsWith(".documentsui")) break else delay(100)
        // The picker comes up empty and fills a second or two later: an empty list is no answer yet.
        fun files() = a11y.extractSnapshot().elements.count { it.primaryLabel().contains(Regex("\\.[A-Za-z0-9]{2,5}\\b")) }
        for (i in 0 until 40) if (files() > 0) break else delay(150)
        // Only while the picker is in front: behind it may be a mail with an attachment of the same name.
        fun row() = if (answer.isCompleted || !a11y.refreshTrueForegroundPackage().endsWith(".documentsui")) null
            else a11y.findElementsByText(wanted, exact = false).filter { !it.editable }.minByOrNull { abs(it.primaryLabel().length - wanted.length) }
        suspend fun press(el: UiElement) = a11y.touchPoint(el)?.let { (x, y) -> a11y.tapPx(x.toFloat(), y.toFloat()) }
        /** Looks through this folder, [pages] screens of it. */
        suspend fun inFolder(pages: Int): Pair<Boolean, Uri?> {
            for (page in 0 until pages) {
                a11y.settle(firstMs = 250L)
                if (answer.isCompleted) return true to answer.await()
                row()?.let { press(it); return true to withTimeoutOrNull(5_000L) { answer.await() } }
                if (!a11y.scrollPage("down")) {
                    delay(600)
                    if (!a11y.scrollPage("down")) break
                }
            }
            return false to null
        }
        searchedStorage = false
        inFolder(3).let { (found, uri) -> if (found) return uri }
        // Not here: the picker's own search goes through the whole storage.
        val search = a11y.findNodeByResourceOrLabel("option_menu_search", null)
        val typed = search?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true && run {
            delay(500)
            a11y.typeIntoFocusedField(wanted, clearFirst = true, submit = true).ok
        }
        if (!typed) return inFolder(MAX_PAGES).second
        searchedStorage = true
        // It may first offer the words themselves as an earlier search: pressing those starts it, pressing the file gives it back.
        val until = SystemClock.uptimeMillis() + STORAGE_SEARCH_MS
        var presses = 0
        while (SystemClock.uptimeMillis() < until && presses < 3 && !answer.isCompleted) {
            a11y.settle(firstMs = 700L)
            val el = row() ?: continue
            presses++
            press(el)
            withTimeoutOrNull(1_800L) { answer.await() }?.let { return it }
        }
        return if (answer.isCompleted) answer.await() else null
    }

    /** Whether the last look for a file went through the whole storage. */
    private var searchedStorage = false

    private fun load(uri: Uri): Triple<String, String, ByteArray>? = try {
        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
        val bytes = context.contentResolver.openInputStream(uri)?.use { DocumentAnalyzer.readBounded(it, FileContents.MAX_BYTES) }
        bytes?.let { Triple(name, context.contentResolver.getType(uri).orEmpty(), it) }
    } catch (e: java.io.IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun handleReadDocument(req: ToolCallRequest): ToolCallOutcome {
        val uri = DocumentAnalyzer.lastSharedUri
            ?: return errorOutcome(req, "Nothing has been shared to SkyPilot. To read a file that is on the phone call read_file with its name.")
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

    /** Without CLEAR_TASK Android only brings back whichever settings page was open last. */
    private fun settingsHome(): Intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)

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
            else -> settingsHome()
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
        delay(300)
        // Until SkyPilot's own window is gone the screen counts as private and the model would get nothing.
        val a11y = SkyPilotAccessibilityService.instance
        withTimeoutOrNull(2_500L) {
            while (a11y?.refreshTrueForegroundPackage() == context.packageName) delay(100)
        }
        delay(350)
        val snap = a11y?.let { drawnScreen(it) }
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
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
            postJpeg
        )
    }

    // ---- Existing Core Tools (upgraded with verified + diff + Shizuku UserService) ----

    private suspend fun handlePressKey(req: ToolCallRequest): ToolCallOutcome {
        val key = req.arguments.optString("key").lowercase()
        val a11y = SkyPilotAccessibilityService.instance
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        if (key == "enter") {
            val focused = a11y?.extractSnapshot()?.elements?.firstOrNull { it.focused }
            val denied = if (focused == null || focused.editable) enforceSubmitConfirmation(req, focused, a11y)
            else enforceTapTargetConfirmation(req, focused.primaryLabel(), focused.viewId, a11y)
            denied?.let { return it }
        }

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
        val snap = a11y?.let { drawnScreen(it) }
        val postJpeg = capturePostActionFrame(snap)
        val payload = snap?.let { screenPayload(it) }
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

    /** "Email" is what an app does, not what it is called: the phone knows which ones do it, and which one the owner has chosen for it. */
    private fun appsOfKind(word: String): List<String> {
        val (words, kind) = APP_KINDS.entries.firstOrNull { (words, _) -> word in words } ?: return emptyList()
        val pm = context.packageManager
        val wanted = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, kind)
        return try {
            val chosen = when (kind) {
                Intent.CATEGORY_APP_BROWSER -> pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
                Intent.CATEGORY_APP_MESSAGING -> android.provider.Telephony.Sms.getDefaultSmsPackage(context)
                else -> pm.resolveActivity(wanted, 0)?.activityInfo?.packageName
            }
            // Not every app says what kind it is; a mail app called "Mail" is one all the same.
            val named = InstalledApps.launchable(context).filter { app -> words.any { UiTreeExtractor.labelMatchScore(app.label, it) >= 74 } }.map { it.packageName }
            (listOfNotNull(chosen) + pm.queryIntentActivities(wanted, 0).map { it.activityInfo.packageName } + named).distinct()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    private suspend fun handleOpenApp(req: ToolCallRequest): ToolCallOutcome {
        val rawQuery = req.arguments.optString("query").trim()
        if (rawQuery.isEmpty()) return errorOutcome(req, "Missing app query.")
        val normalized = resolveAppQueryAlias(rawQuery)

        val pm = context.packageManager
        val allApps = InstalledApps.launchable(context)

        val ranked = allApps.mapNotNull { entry ->
            val (pkg, lbl) = entry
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
            compareByDescending<Pair<Int, InstalledApps.App>> { it.first }
                .thenBy { it.second.label.length }
        )

        val byKind = if (ranked.isEmpty()) appsOfKind(normalized).mapNotNull { pkg -> allApps.firstOrNull { it.packageName == pkg } } else emptyList()
        if (ranked.isEmpty() && byKind.isEmpty()) {
            val sample = allApps.map { it.label }.sorted().take(24)
            return errorOutcome(
                req,
                "App '$rawQuery' (resolved='$normalized') not found. Call list_apps or pick from installed apps: ${sample.joinToString(", ")}"
            )
        }

        val (pkg, label) = byKind.firstOrNull() ?: ranked.first().second
        val otherMatches = JSONArray()
        (byKind.drop(1) + ranked.drop(1).map { it.second }).take(4).forEach { entry ->
            otherMatches.put(JSONObject().put("name", entry.label).put("package", entry.packageName))
        }

        val a11y = SkyPilotAccessibilityService.instance
        val currentFg = a11y?.refreshTrueForegroundPackage().orEmpty()
        val open = a11y?.takeIf { currentFg.equals(pkg, ignoreCase = true) }?.extractSnapshot()
        // An app that is just closing still counts as the one in front, but its screen can no longer be read.
        if (open != null && open.packageName.equals(pkg, ignoreCase = true)) {
            val postJpeg = capturePostActionFrame(open)
            lastDeliveredSnap = open
            return okVisualOutcome(
                req,
                JSONObject()
                    .put("ok", true)
                    .put("verified", true)
                    .put("already_open", true)
                    .put("note", "It was open already, so nothing has changed. To leave this page, press back or use the app's own tabs and menus.")
                    .put("app_name", label)
                    .put("package", pkg)
                    .apply { if (otherMatches.length() > 0) put("other_matches", otherMatches) }
                    .put("screenshot_attached", postJpeg != null)
                    .putLeftoverInput(open)
                    .put("screen_now", screenPayload(open, diff = false)),
                postJpeg
            )
        }

        // The Files app opens at whatever was looked at last, mostly a filtered view. Its storage shows all real folders, and its search finds everything.
        val storage = if (!pkg.endsWith(".documentsui")) null else Intent(Intent.ACTION_VIEW).setPackage(pkg)
            .setDataAndType(android.provider.DocumentsContract.buildRootUri("com.android.externalstorage.documents", "primary"), android.provider.DocumentsContract.Root.MIME_TYPE_ITEM)
            .takeIf { it.resolveActivity(pm) != null }
        val launch = (storage ?: pm.getLaunchIntentForPackage(pkg))?.apply {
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
        val drawn = a11y == null || awaitContents(a11y)

        val snap = a11y?.let { drawnScreen(it) }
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
                .putLoading(drawn)
                .putLeftoverInput(snap)
                .put("app_name", label)
                .put("package", pkg)
                .apply { if (otherMatches.length() > 0) put("other_matches", otherMatches) }
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
            postJpeg
        )
    }

    private fun handleListApps(req: ToolCallRequest): ToolCallOutcome {
        val filter = req.arguments.optString("filter").trim().lowercase()
        val apps = InstalledApps.launchable(context)
            .map { it.label to it.packageName }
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
            // The browser then uses the tab it opened for SkyPilot before, instead of piling up twenty of them.
            putExtra(android.provider.Browser.EXTRA_APPLICATION_ID, context.packageName)
        }
        context.startActivity(intent)
        delay(850)
        val drawn = SkyPilotAccessibilityService.instance?.let { awaitContents(it) } != false
        val snap = SkyPilotAccessibilityService.instance?.let { drawnScreen(it) }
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
                .putLoading(drawn)
                .put("screenshot_attached", postJpeg != null)
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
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
                .apply { if (snap != null) put("screen_now", screenPayload(snap, diff = false)) },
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

    private suspend fun handleDeviceControl(req: ToolCallRequest): ToolCallOutcome {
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
                val pct = value.toIntOrNull()?.coerceIn(0, 100) ?: 60
                val level = (pct * 255) / 100
                if (ShizukuBridge.isReady()) {
                    ShizukuBridge.execShell("settings put system screen_brightness_mode 0")
                    val r = ShizukuBridge.execShell("settings put system screen_brightness $level")
                    okOutcome(req, JSONObject().put("ok", r.isSuccess).put("verified", r.isSuccess).put("brightness_percent", pct))
                } else {
                    val done = SkyPilotAccessibilityService.instance?.let { SystemSwitches.setBrightness(context, it, pct) } == true
                    if (done) okOutcome(req, JSONObject().put("ok", true).put("verified", true).put("brightness_percent", pct))
                    else errorOutcome(req, "The brightness could not be set directly. Use press_key quick_settings and drag the brightness slider.")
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
                context.startActivity(settingsHome().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                okOutcome(req, JSONObject().put("ok", true))
            }
            else -> errorOutcome(req, "Unsupported device_control action: $action")
        }
    }

    private fun handleMakeCall(req: ToolCallRequest): ToolCallOutcome {
        val number = req.arguments.optString(ARG_TO_NUMBER)
        val resolvedName = req.arguments.optString(ARG_TO_NAME)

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
        return okOutcome(req, JSONObject().put("ok", true).put("verified", hasCallPerm).put("name", resolvedName).put("number", number).put("direct_call", hasCallPerm)
            .apply { if (!hasCallPerm) put("user_action_required", true).put("note", "Opened the dialer. The user has to press Call.") })
    }

    private fun handleSendSms(req: ToolCallRequest): ToolCallOutcome {
        val message = req.arguments.optString("message").trim()
        if (message.isEmpty()) return errorOutcome(req, "Missing message.")
        val number = req.arguments.optString(ARG_TO_NUMBER)
        val name = req.arguments.optString(ARG_TO_NAME)
        val direct = req.arguments.optBoolean("direct_send", true) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

        if (direct) {
            @Suppress("DEPRECATION") // The replacement does not exist before Android 12.
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(SmsManager::class.java)
            else SmsManager.getDefault()
            // Longer than one SMS is lost unless it is split.
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(message), null, null)
        } else {
            context.startActivity(
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}"))
                    .putExtra("sms_body", message)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        onStepRecorded(
            MissionStepSummary(
                "send_sms",
                AppStrings.stepSummaryLabel("send_sms", name, prefs.uiLanguage),
                verified = direct
            )
        )
        if (!direct) unsentText = message // the report is not accepted while it still stands in the field
        val json = JSONObject().put("ok", true).put("verified", direct).put("sent_directly", direct).put("to", "$name ($number)")
        if (!direct) json.put("user_action_required", true).put("note", "The message is only written, not sent. Look at the screen and tap the SMS app's send button once.")
        return okOutcome(req, json)
    }

    private suspend fun handleSetSlider(req: ToolCallRequest): ToolCallOutcome {
        val a11y = SkyPilotAccessibilityService.instance ?: return errorOutcome(req, "Accessibility service is not enabled.")
        val percent = req.arguments.optInt("percent", -1).takeIf { it in 0..100 } ?: return errorOutcome(req, "percent has to be 0 to 100.")
        val label = req.arguments.optString("label").trim()
        val bounds = req.arguments.optInt("element_id", -1).takeIf { it > 0 }?.let { id -> lastDeliveredSnap?.elements?.firstOrNull { it.id == id }?.boundsPx }
        val now = a11y.setSlider(label, bounds, percent / 100f)?.let { (it * 100).roundToInt() }
            ?: return errorOutcome(req, "There is no slider ${if (label.isEmpty()) "with this id" else "called '$label'"} on the screen. Scroll to it first.")
        settleAndShoot(a11y)
        val after = a11y.extractSnapshot()
        val jpeg = capturePostActionFrame(after)
        val payload = screenPayload(after)
        lastDeliveredSnap = after
        val there = kotlin.math.abs(now - percent) <= 8
        onStepRecorded(MissionStepSummary("set_slider", AppStrings.stepSummaryLabel("set_slider", "${label.take(30)} $percent%".trim(), prefs.uiLanguage), argsJson = req.arguments.toString(), verified = there))
        return ToolCallOutcome(
            callId = req.callId, name = req.name, isError = false, inlineJpegBytes = jpeg,
            resultJson = JSONObject().put("ok", true).put("verified", there).put("slider_percent_now", now)
                .apply { if (!there) put("note", "It stands on the nearest step it has.") }
                .put("screenshot_attached", jpeg != null).put("screen_now", payload)
        )
    }

    /**
     * What this task has already done and must not do twice: a second look at a screen that shows no trace of it once made a model
     * send the same message again and set the same alarm five times. A new request of the owner starts afresh.
     */
    private val doneOnce = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun onceKey(req: ToolCallRequest): String? {
        val a = req.arguments
        return when (req.name) {
            "set_alarm" -> "alarm ${a.optInt("hour", 7)}:${a.optInt("minute", 0)}"
            "set_timer" -> "timer ${a.optInt("seconds", 60)}"
            "send_sms", "whatsapp_send", "reply_notification" ->
                "${req.name} ${a.optString(ARG_TO_NUMBER).ifEmpty { a.optString("recipient") + a.optString("notification_key") }} " +
                    a.optString("message").ifEmpty { a.optString("reply_text") }.trim().lowercase()
            "calendar_add" -> listOf("title", "start", "end", "start_epoch_ms", "duration_minutes").joinToString("|", "calendar_add ") { a.optString(it).trim().lowercase() }
            else -> null
        }
    }

    private fun alreadyDone(req: ToolCallRequest) = okOutcome(
        req, JSONObject().put("ok", true).put("verified", true).put("already_done", true)
            .put("note", "This was already done in this task, and it worked, although this screen does not show it. Do not do it again. If nothing else is missing, report the result.")
    )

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
        val a11y = SkyPilotAccessibilityService.instance
        val from = SystemClock.uptimeMillis()
        // Waiting for an empty page to fill ends when it has filled.
        if (a11y?.emptyForNow()?.loading == true) awaitContents(a11y, (sec * 1000).toLong()) else delay((sec * 1000).toLong())
        val waited = (SystemClock.uptimeMillis() - from) / 100 / 10.0
        val snap = a11y?.extractSnapshot()
        val postJpeg = capturePostActionFrame(snap)
        val payload = snap?.let { screenPayload(it) }
        if (snap != null) lastDeliveredSnap = snap
        return okVisualOutcome(
            req,
            JSONObject()
                .put("ok", true)
                .put("waited_seconds", waited)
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
        /**
         * Set only by the benchmark setup of debug builds, and only on an emulator: an empty phone with invented data where nobody can
         * press "yes". A release build never reads it, and what is blocked outright stays blocked.
         */
        @Volatile
        var nobodyToAsk = false

        private const val OWN_SCREEN_NOTE = "This is SkyPilot's own screen, not the app the user asked about, and its content stays hidden. Nothing is " +
            "blocked: open the app or page the task needs. If you were already there, you left it with one 'back' too many."
        private const val FILES_APP = "If the title is Recent, Images, Videos, Audio or Documents, this is only a filtered view, and a search in it misses files. The storage with all real folders " +
            "is in the menu at the top left, at the bottom under the phone's own name. To take several files, long-press the first and then tap the others. If the title stays at '1 selected', this picker takes one file at a time: " +
            "take one, then attach the next one separately."
        private const val WAY_BACK_MS = 2_500L
        private const val STORAGE_SEARCH_MS = 10_000L

        /** A button that is held down covers less than one 25th of the screen, a clock or a cursor less than one 90th. */
        private const val PRESSED_SHARE = 25
        private const val DRAWN_SHARE = 90

        private val APP_KINDS = mapOf(
            setOf("email", "e mail", "mail", "mail app", "email app", "بريد", "البريد", "ايميل", "الايميل", "courriel", "correo", "邮件", "邮箱") to Intent.CATEGORY_APP_EMAIL,
            setOf("browser", "internet", "web browser", "متصفح", "المتصفح", "navigateur", "navegador", "浏览器") to Intent.CATEGORY_APP_BROWSER,
            setOf("calendar", "التقويم", "تقويم", "calendrier", "calendario", "日历") to Intent.CATEGORY_APP_CALENDAR,
            setOf("contacts", "جهات الاتصال", "contactos", "联系人", "通讯录") to Intent.CATEGORY_APP_CONTACTS,
            setOf("gallery", "photos", "pictures", "المعرض", "الصور", "galerie", "galeria", "图库", "相册") to Intent.CATEGORY_APP_GALLERY,
            setOf("maps", "map", "الخرائط", "خرائط", "cartes", "mapas", "地图") to Intent.CATEGORY_APP_MAPS,
            setOf("messages", "sms", "text messages", "الرسائل", "رسائل", "mensajes", "短信", "信息") to Intent.CATEGORY_APP_MESSAGING,
            setOf("music", "الموسيقى", "موسيقى", "musique", "musica", "音乐") to Intent.CATEGORY_APP_MUSIC,
            setOf("calculator", "الحاسبة", "الة حاسبة", "calculatrice", "calculadora", "计算器") to Intent.CATEGORY_APP_CALCULATOR,
            setOf("app store", "play store", "store", "المتجر", "متجر التطبيقات", "应用商店") to Intent.CATEGORY_APP_MARKET
        ).mapKeys { (words, _) -> words.map { UiTreeExtractor.normalizeSearchText(it) }.toSet() }

        private val saveWords = setOf("save", "done", "enregistrer", "terminé", "termine", "guardar", "listo", "speichern", "fertig", "salvar", "salva", "حفظ", "تم", "保存", "完成")
            .map { UiTreeExtractor.normalizeSearchText(it) }.toSet()

        /** The one button that finishes a form, by its words or by the name the app gave it. */
        fun isSaveButton(text: String, desc: String, viewId: String): Boolean =
            listOf(text, desc).any { it.isNotBlank() && UiTreeExtractor.normalizeSearchText(it) in saveWords } ||
                viewId.substringAfterLast('/').lowercase().split('_').let { "save" in it || it == listOf("action", "done") }

        /** Whether [now] is [before] with the light turned down: nearly everything darker, and nothing bright put in front of it. */
        fun onlyDarker(before: IntArray, now: IntArray): Boolean {
            if (before.size != now.size) return false
            val bright = before.indices.filter { before[it] > 40 }
            return bright.size > before.size / 3 && bright.count { now[it] < before[it] * 0.8 } > bright.size * 0.88
        }

        /** "5." is a number and a full stop: whoever asked for a number gets the number. */
        fun bareNumber(result: String): String = if (Regex("[^\\p{L}]*\\d\\.").matches(result)) result.dropLast(1) else result

        /** A written date more than half a year ahead whose year the request does not name: a slip of the model. In December, January is near. */
        fun farDate(text: String, today: java.time.LocalDate, request: String): java.time.LocalDate? =
            Regex("\\b(20\\d\\d)[-/.](\\d{1,2})[-/.](\\d{1,2})\\b").findAll(text).firstNotNullOfOrNull { m ->
                val (y, mo, d) = m.destructured
                try { java.time.LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) } catch (_: java.time.DateTimeException) { null }
                    ?.takeIf { it > today.plusDays(200) && y !in request }
            }

        /** Screenfuls one call may scroll through, and the most text it brings back. */
        private const val MAX_PAGES = 25
        private const val MAX_PAGE_TEXT = 14_000
        private const val WHOLE_PAGE_MS = 28_000L
        private const val SEARCH_SCROLL_MS = 22_000L
        private val searchFieldRegex = Regex("search|url_bar|find|query|بحث|ابحث|recherch|rechercher|buscar|suche|搜索|查找", RegexOption.IGNORE_CASE)
        private const val NO_CONTACT_NOTE = "This searched only the names of contacts that have a phone number. Before you tell the user that the " +
            "contact does not exist, search in the Contacts app itself."
        private const val TAG = "PhoneToolExecutor"
        private const val MIN_SWIPE_DP = 24

        /** What [UiTreeExtractor.labelMatchScore] gives a whole word inside a longer label. */
        private const val WHOLE_WORD = 88
        private val READING_TOOLS = setOf("read_screen_text", "read_document", "read_file", "read_notifications")
        private val SENDING_TOOLS = setOf("send_sms", "whatsapp_send", "reply_notification")
        private val SHIZUKU_ONLY_TOOLS = setOf("run_shell", "force_stop_app")
        private const val ARG_TO_NAME = "_to_name"
        private const val ARG_TO_NUMBER = "_to_number"
        private const val ARG_TO_WHATSAPP = "_to_whatsapp"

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
                    toolName == "tap_sequence" -> "[${rawVal.count { it == '|' } + 1} steps]"
                    redact -> "[REDACTED]"
                    else -> rawVal.replace('\n', ' ').take(48)
                }
                parts.add("$k=$safeVal")
            }
            return parts.joinToString(", ")
        }
    }
}
