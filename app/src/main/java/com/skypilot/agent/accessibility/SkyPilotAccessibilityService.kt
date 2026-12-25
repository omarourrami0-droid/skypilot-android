package com.skypilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.text.InputType
import android.view.accessibility.AccessibilityWindowInfo
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.service.SkyPilotForegroundService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

data class TypeFieldResult(
    val ok: Boolean,
    val fieldNow: String,
    val submittedViaIme: Boolean,
    val isPassword: Boolean = false,
    /** The field no longer holds what it held before, whether or not the text is what we asked for. */
    val fieldChanged: Boolean = ok,
    /** The text arrived but the field changed its form, e.g. "0612..." became "06 12 ...". */
    val reformatted: Boolean = false,
    /** Enter only added a line, so the text still has to be sent with the app's own button. */
    val enterAddsLine: Boolean = false
)

/**
 * Core Android Accessibility Service granting SkyPilot:
 * - Epoch-versioned UI snapshot cache (eliminates tap-vs-stream race conditions)
 * - Flicker-free composite window capture via API 34 takeScreenshotOfWindow (excluding our overlays)
 * - Choreographer 2-frame fallback capture for secure/system windows
 * - Precise gestures, sensitive-masked Clipboard+Paste text typing with read-back verification
 * - Hardware Volume-Up + Volume-Down combo trigger to launch/stop SkyPilot from anywhere
 */
class SkyPilotAccessibilityService : AccessibilityService() {

    private val epochCounter = AtomicLong(1L)
    private val snapshotCache: MutableMap<Long, ScreenSnapshot> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, ScreenSnapshot>(12, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ScreenSnapshot>?): Boolean = size > 10
        }
    )

    @Volatile
    private var volUpDownAtMs = 0L

    @Volatile
    private var volDownDownAtMs = 0L

    @Volatile
    private var lastComboTriggerAtMs = 0L

    @Volatile
    var lastScreenChangeAtMs: Long = 0L
        private set

    @Volatile
    var lastForegroundPackage: String = ""
        private set

    @Volatile
    var trueForegroundPackage: String = ""
        private set

    @Volatile
    var lastSnapshot: ScreenSnapshot? = null
        private set

    /** When [lastSnapshot] was begun, on the clock of [lastScreenChangeAtMs]. */
    @Volatile
    private var lastSnapshotAtMs = 0L

    /** When an app last said that one of its controls was pressed (uptime). Not every app says so. */
    @Volatile
    var lastClickSeenAt: Long = 0L
        private set

    /** When a window last came up (uptime). */
    @Volatile
    private var lastWindowOpenedAt: Long = 0L

    /**
     * A window that slides in reports its buttons where they will end up, so a touch during the slide lands beside them:
     * "C" of a calculator once hit the key next to it.
     */
    private suspend fun awaitWindowAtRest() = delay(lastWindowOpenedAt + WINDOW_SLIDE_MS - SystemClock.uptimeMillis())

    /** When anything on the screen last changed (uptime). */
    @Volatile
    var lastChangeSeenAt: Long = 0L
        private set

    /** The app windows on the screen now, to notice that a dialog came up. */
    fun appWindowIds(): Set<Int> =
        try { windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { it.id }.toSet() } catch (_: Throwable) { emptySet() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Lets the service type through the field's own input connection, without touching the clipboard.
            serviceInfo = serviceInfo?.apply { flags = flags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR }
        }
        refreshTrueForegroundPackage()
        Log.i(TAG, "SkyPilotAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && pkg != packageName) lastClickSeenAt = event.eventTime
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && pkg != packageName) lastChangeSeenAt = event.eventTime
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            trueForegroundPackage.isEmpty()
        ) {
            refreshTrueForegroundPackage()
        }
        if (pkg.isNotEmpty() && pkg != packageName) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                lastWindowOpenedAt = event.eventTime
                lastForegroundPackage = pkg
            }
            lastScreenChangeAtMs = System.currentTimeMillis()
        }
    }

    fun refreshTrueForegroundPackage(): String {
        val winList = try { windows } catch (_: Throwable) { null }
        val appPkg = winList
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            // A small video on top is not the app somebody works in; it only counts when there is nothing else.
            ?.sortedWith(compareBy<AccessibilityWindowInfo> { it.isInPictureInPictureMode }.thenByDescending { it.layer })
            ?.firstNotNullOfOrNull { win ->
                try {
                    win.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
                } catch (_: Throwable) {
                    null
                }
            }
        if (!appPkg.isNullOrBlank()) {
            trueForegroundPackage = appPkg
            return trueForegroundPackage
        }

        val activeRoot = try { rootInActiveWindow } catch (_: Throwable) { null }
        val activeWindowType = try { activeRoot?.window?.type } catch (_: Throwable) { null }
        if (activeWindowType != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
            val activePkg = activeRoot?.packageName?.toString().orEmpty()
            if (activePkg.isNotBlank()) {
                trueForegroundPackage = activePkg
                return trueForegroundPackage
            }
            if (winList != null && winList.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }) {
                trueForegroundPackage = ""
            }
        }
        return trueForegroundPackage
    }

    /**
     * Collects ALL visible application/system window packages across split-screen, PiP, and pop-up windows
     * so SafetyGuard and Privacy Shield cannot be spoofed by a benign floating window over a banking/2FA app.
     */
    fun getAllVisibleAppPackages(): Set<String> {
        val out = LinkedHashSet<String>()
        val winList = try { windows } catch (_: Throwable) { null }
        winList
            ?.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            ?.forEach { win ->
                val pkg = try { win.root?.packageName?.toString().orEmpty() } catch (_: Throwable) { "" }
                if (pkg.isNotBlank() && pkg != "com.android.systemui") {
                    out.add(pkg)
                }
            }
        if (out.isEmpty()) {
            val fg = refreshTrueForegroundPackage()
            if (fg.isNotBlank()) out.add(fg)
        }
        return out
    }

    fun isFocusedFieldPassword(): Boolean {
        val focused = findFocusedInputNode() ?: return false
        return UiTreeExtractor.isSensitiveNode(focused)
    }

    private fun findFocusedInputNode(): AccessibilityNodeInfo? {
        val activeFocused = try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Throwable) {
            null
        }
        if (activeFocused != null) return activeFocused

        val winList = try { windows } catch (_: Throwable) { null } ?: return null
        return winList
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { win ->
                try {
                    win.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                } catch (_: Throwable) {
                    null
                }
            }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val now = System.currentTimeMillis()
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    volUpDownAtMs = now
                    if (now - volDownDownAtMs in 0..420L) {
                        return handleVolumeComboTrigger(now)
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    volUpDownAtMs = 0L
                }
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    volDownDownAtMs = now
                    if (now - volUpDownAtMs in 0..420L) {
                        return handleVolumeComboTrigger(now)
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    volDownDownAtMs = 0L
                }
            }
        }
        return false
    }

    private fun handleVolumeComboTrigger(now: Long): Boolean {
        if (now - lastComboTriggerAtMs < 1500L) return true
        val prefs = try { SecurePrefs(this) } catch (_: Throwable) { return false }
        if (!prefs.volumeComboTriggerEnabled) return false
        lastComboTriggerAtMs = now
        val running = SkyPilotForegroundService.instance != null
        if (running) {
            vibrateConfirmTick()
            SkyPilotForegroundService.stop(this)
            Log.i(TAG, "Volume combo stopped SkyPilot")
            return true
        }
        // Security (M1): Do not start a live mic/control session from hardware keys while phone is locked!
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (km?.isKeyguardLocked == true) {
            Log.w(TAG, "Volume combo start ignored while device is locked")
            return false
        }
        vibrateConfirmTick()
        SkyPilotForegroundService.start(this)
        Log.i(TAG, "Volume combo started SkyPilot")
        return true
    }

    private fun vibrateConfirmTick() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Throwable) {}
    }

    override fun onInterrupt() {
        Log.w(TAG, "SkyPilotAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun getScreenDimensions(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    fun normToPx(normX: Int, normY: Int): Pair<Int, Int> {
        val (w, h) = getScreenDimensions()
        val x = ((normX.coerceIn(0, 1000) / 1000f) * w).toInt().coerceIn(1, w - 1)
        val y = ((normY.coerceIn(0, 1000) / 1000f) * h).toInt().coerceIn(1, h - 1)
        return x to y
    }

    fun extractSnapshot(includeOwnPackage: Boolean = false): ScreenSnapshot {
        val startedAt = System.currentTimeMillis()
        refreshTrueForegroundPackage()
        val (w, h) = getScreenDimensions()
        val keyboard = keyboardBounds()
        val extracted = UiTreeExtractor.extract(
            // Without the keyboard's own keys: tapping "C" must never hit the letter c. Text goes through type_text.
            windows = try { windows.filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD } } catch (_: Throwable) { null },
            activeRoot = try { rootInActiveWindow } catch (_: Throwable) { null },
            screenWidth = w,
            screenHeight = h,
            epoch = epochCounter.incrementAndGet(),
            includeOwnPackage = includeOwnPackage
        )
        val snap = if (keyboard == null) extracted else extracted.withoutCovered(keyboard)
        snapshotCache[snap.epoch] = snap
        lastSnapshot = snap
        lastSnapshotAtMs = startedAt
        return snap
    }

    /** The screen as it is now. The last snapshot only counts while it is a moment old: not every change is announced, a closed menu for one. */
    fun liveSnapshot(): ScreenSnapshot =
        lastSnapshot?.takeIf { lastScreenChangeAtMs < lastSnapshotAtMs && System.currentTimeMillis() - lastSnapshotAtMs < FRESH_MS } ?: extractSnapshot()

    /** [worthMs]: how long waiting may still help. [loading]: it is certain that something is to come. */
    class Empty(val worthMs: Long, val loading: Boolean)

    /** Apps that never name anything they draw, like games. Waiting for their words is a waste of time. */
    private val wordless = Collections.synchronizedSet(HashSet<String>())

    fun rememberWordless() {
        if (trueForegroundPackage.isNotEmpty()) wordless.add(trueForegroundPackage)
    }

    /**
     * How long it is worth waiting for the app in front to draw its contents, or null when they are there. A browser shows its own bar
     * at once and the page seconds later; a model that was handed the white page in between opened the address again and again.
     */
    fun emptyForNow(): Empty? {
        val root = try {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }.maxByOrNull { it.layer }?.root
        } catch (_: Throwable) {
            null
        } ?: return null
        if (root.packageName == packageName || root.packageName?.toString() in wordless) return null
        val height = getScreenDimensions().second
        val rect = Rect()
        var page = false
        var pageWords = 0
        var names = 0
        var spinner = false
        var looked = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int, inPage: Boolean) {
            if (depth > 36 || pageWords >= 2 || names >= 40 || looked++ > 700 || !node.isVisibleToUser || UiTreeExtractor.isCovered(node)) return
            node.getBoundsInScreen(rect)
            val middle = rect.centerY()
            val isPage = !inPage && node.className == "android.webkit.WebView" && rect.height() > height / 3
            if (isPage) page = true
            if (!isPage && (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())) {
                if (inPage) pageWords++ else if (middle in height * 9 / 100..height * 93 / 100) names++
            }
            if (!inPage && node.className == "android.widget.ProgressBar" && middle > height * 9 / 100) spinner = true
            for (i in 0 until node.childCount) (try { node.getChild(i) } catch (_: IllegalStateException) { null })?.let { walk(it, depth + 1, inPage || isPage) }
        }
        walk(root, 0, false)
        return when {
            page -> if (pageWords > 0) null else Empty(PAGE_WAIT_MS, loading = true)
            spinner && names <= 2 -> Empty(APP_WAIT_MS, loading = true)
            names == 0 -> Empty(BLANK_WAIT_MS, loading = false)
            else -> null
        }
    }

    /** Small video windows that lie on top of everything else, by window id. */
    fun floatingWindows(): Map<Int, Rect> = try {
        windows.filter { it.isInPictureInPictureMode }.associate { w -> w.id to Rect().also { w.getBoundsInScreen(it) } }
    } catch (_: IllegalStateException) {
        emptyMap()
    }

    /** A place on [el] that a touch really reaches, or null when a floating window hides it. */
    fun touchPoint(el: UiElement): Pair<Int, Int>? {
        val (w, h) = getScreenDimensions()
        val middle = el.safeTapPoint(w, h)
        val covers = floatingWindows().filterKeys { it != el.windowId }.values
        if (covers.none { it.contains(middle.first, middle.second) }) return middle
        val b = el.boundsPx
        return UiTreeExtractor.freePoint(
            intArrayOf(b.left.coerceAtLeast(0), b.top.coerceAtLeast(0), b.right.coerceAtMost(w), b.bottom.coerceAtMost(h)),
            covers.map { intArrayOf(it.left, it.top, it.right, it.bottom) },
            minStrip = (MIN_FREE_STRIP_DP * resources.displayMetrics.density).toInt()
        )
    }

    /** Where the on-screen keyboard is, or null while it is closed. */
    fun keyboardBounds(): Rect? = try {
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { w -> Rect().also { w.getBoundsInScreen(it) } }
            ?.takeIf { it.height() > 100 }
    } catch (_: Throwable) {
        null
    }

    fun getSnapshotByEpoch(epoch: Long?): ScreenSnapshot? {
        if (epoch != null && epoch > 0L) {
            snapshotCache[epoch]?.let { return it }
        }
        return lastSnapshot
    }

    fun readFullScreenText(): String {
        return UiTreeExtractor.extractFullScreenText(
            windows = try { windows } catch (_: Throwable) { null },
            activeRoot = try { rootInActiveWindow } catch (_: Throwable) { null }
        )
    }

    /**
     * Full-tree semantic search across ALL visible non-overlay windows (no 128-element cap).
     * Eliminates element-ID drift for labeled buttons, tabs, contacts, and board squares.
     */
    fun findElementsByText(
        query: String,
        exact: Boolean = false,
        includeOwnPackage: Boolean = false
    ): List<UiElement> {
        val (w, h) = getScreenDimensions()
        return UiTreeExtractor.findMatchingElements(
            windows = try { windows } catch (_: Throwable) { null },
            activeRoot = try { rootInActiveWindow } catch (_: Throwable) { null },
            screenWidth = w,
            screenHeight = h,
            query = query,
            exact = exact,
            includeOwnPackage = includeOwnPackage
        )
    }

    /**
     * Polls the real Z-ordered foreground window until [targetPkg] becomes active (or [maxWaitMs] expires).
     * Prevents cold-launch races where open_app returned the previous Launcher screen after a blind 700ms sleep.
     */
    suspend fun waitForForegroundPackage(targetPkg: String, maxWaitMs: Long = 3_500L): Boolean {
        if (targetPkg.isBlank()) return false
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            val current = refreshTrueForegroundPackage()
            if (current.equals(targetPkg, ignoreCase = true)) return true
            kotlinx.coroutines.delay(120L)
        }
        return refreshTrueForegroundPackage().equals(targetPkg, ignoreCase = true)
    }

    /**
     * Self-healing accessibility click fallback: locates the live visible node matching [targetBounds]
     * and invokes ACTION_CLICK / ACTION_LONG_CLICK on it (or its nearest clickable ancestor).
     */
    fun performClickOnBounds(targetBounds: Rect, longPress: Boolean = false): Boolean {
        val roots = collectNonOverlayRoots()
        if (roots.isEmpty()) return false
        val action = if (longPress) {
            AccessibilityNodeInfo.ACTION_LONG_CLICK
        } else {
            AccessibilityNodeInfo.ACTION_CLICK
        }
        val cx = targetBounds.centerX()
        val cy = targetBounds.centerY()
        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val tmpRect = Rect()

        for (root in roots) {
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                if (!n.isVisibleToUser || UiTreeExtractor.isCovered(n)) continue
                n.getBoundsInScreen(tmpRect)
                if (tmpRect.contains(cx, cy)) {
                    val area = tmpRect.width().toLong() * tmpRect.height().toLong()
                    if (area in 1 until bestArea && (n.isClickable || n.isLongClickable || n.isCheckable || n.isEditable)) {
                        bestArea = area
                        bestNode = n
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { q.addLast(it) }
                }
            }
        }

        var cursor = bestNode
        var hops = 0
        while (cursor != null && hops < 5) {
            if (cursor.performAction(action)) return true
            cursor = cursor.parent
            hops++
        }
        return false
    }

    /**
     * The system's Files app ignores the touches of an accessibility service on its list: Android marks them as made by an unknown
     * tool, and the list answers only to a finger or a mouse. It does answer to the click action, so there that is used instead.
     */
    private fun pressInFilesApp(x: Int, y: Int, longPress: Boolean): Boolean {
        val root = try { rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        if (root.packageName?.endsWith(".documentsui") != true) return false
        // Rows that have been scrolled away under the title bar are still reported there: the menu button once chose the file behind it.
        // So only what can be seen of a row counts, and of several things at one place the smallest is the one on top.
        val (w, h) = getScreenDimensions()
        var target: AccessibilityNodeInfo? = null
        var smallest = Long.MAX_VALUE
        fun look(node: AccessibilityNodeInfo, frame: Rect, depth: Int) {
            if (depth > 34 || !node.isVisibleToUser) return
            val whole = Rect().also { node.getBoundsInScreen(it) }
            val seen = UiTreeExtractor.visiblePart(whole, frame)
            if (node.isClickable && seen.contains(x, y)) {
                val area = seen.width().toLong() * seen.height()
                if (area <= smallest) { smallest = area; target = node }
            }
            val inner = UiTreeExtractor.frameInside(node, whole, frame)
            for (i in 0 until node.childCount) node.getChild(i)?.let { look(it, inner, depth + 1) }
        }
        look(root, Rect(0, 0, w, h), 0)
        val done = target?.performAction(if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK) == true
        Log.i("PhoneToolExecutor", "Files app: ${target?.className} at $x,$y pressed by action: $done")
        return done
    }

    private fun collectNonOverlayRoots(packageFilter: String? = null): List<AccessibilityNodeInfo> {
        val roots = try {
            windows.filter {
                it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
                .sortedByDescending { it.layer }
                .mapNotNull { it.root }
                .filter { r ->
                    val pkg = r.packageName?.toString().orEmpty()
                    pkg != packageName && (packageFilter.isNullOrBlank() || pkg.equals(packageFilter, ignoreCase = true))
                }
        } catch (_: Throwable) {
            emptyList()
        }
        if (roots.isNotEmpty()) return roots
        val active = try { rootInActiveWindow } catch (_: Throwable) { null } ?: return emptyList()
        val pkg = active.packageName?.toString().orEmpty()
        return if (pkg != packageName && (packageFilter.isNullOrBlank() || pkg.equals(packageFilter, ignoreCase = true))) {
            listOf(active)
        } else {
            emptyList()
        }
    }

    fun findVisibleTextContaining(needles: List<String>, packageFilter: String? = null): String? {
        if (needles.isEmpty()) return null
        val normNeedles = needles.map { UiTreeExtractor.normalizeSearchText(it) }.filter { it.isNotEmpty() }
        if (normNeedles.isEmpty()) return null
        for (root in collectNonOverlayRoots(packageFilter)) {
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                if (!n.isVisibleToUser) continue
                val t = n.text?.toString()?.trim().orEmpty()
                val d = n.contentDescription?.toString()?.trim().orEmpty()
                val combined = UiTreeExtractor.normalizeSearchText("$t $d")
                if (combined.isNotEmpty() && normNeedles.any { combined.contains(it) }) {
                    return t.ifBlank { d }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { q.addLast(it) }
                }
            }
        }
        return null
    }

    /**
     * Flicker-free composite screenshot on Android 14+ (API 34):
     * Captures every visible non-overlay window via takeScreenshotOfWindow and composites them
     * in true Z-order so SkyPilot's Edge Glow, Dynamic Pill, and Confirmation Card NEVER flicker
     * and NEVER contaminate the image sent to Gemini.
     * Falls back cleanly to full-display takeScreenshot + 2 Choreographer frames when needed.
     */
    suspend fun captureScreenSmart(onNeedTemporaryHide: suspend (Boolean) -> Unit): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val composite = captureCompositeWindowsApi34()
            if (composite != null) return composite
        }
        // Fallback: hide overlays for 2 synced vsync frames instead of blind sleep
        onNeedTemporaryHide(true)
        awaitFrames(2)
        return try {
            captureScreenshotBitmap()
        } finally {
            onNeedTemporaryHide(false)
        }
    }

    private suspend fun captureCompositeWindowsApi34(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val winList = try { windows } catch (_: Throwable) { null } ?: return null
        if (winList.isEmpty()) return null

        // If notification shade or system overlay is expanded, fall back to full display capture
        val hasExpandedShade = winList.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                (w.root?.packageName?.toString() == "com.android.systemui") &&
                run {
                    val r = Rect(); w.getBoundsInScreen(r)
                    r.height() > getScreenDimensions().second * 0.35f
                }
        }
        if (hasExpandedShade) return null

        val visibleWindows = winList
            .filter { w ->
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    w.id >= 0
            }
            .sortedBy { it.layer } // bottom-to-top compositing order

        if (visibleWindows.isEmpty()) return null

        val (screenW, screenH) = getScreenDimensions()
        val capturedLayers = ArrayList<Pair<Rect, Bitmap>>(visibleWindows.size)

        val startedAt = System.currentTimeMillis()
        val targets = visibleWindows.mapNotNull { win ->
            val bounds = Rect()
            try { win.getBoundsInScreen(bounds) } catch (_: Throwable) { return@mapNotNull null }
            if (bounds.width() <= 4 || bounds.height() <= 4) null else win to bounds
        }
        // All windows at once: one after the other, the picture was already old when the last one was taken.
        val pictures = coroutineScope {
            targets.map { (win, _) -> async { captureSingleWindowApi34(win.id) } }.awaitAll()
        }
        Log.i("PhoneToolExecutor", "Tool picture: ${targets.size} windows in ${System.currentTimeMillis() - startedAt}ms")
        // Any secure/failed application window triggers clean fallback to full-display capture
        if (targets.indices.any { pictures[it] == null && targets[it].first.type == AccessibilityWindowInfo.TYPE_APPLICATION }) {
            pictures.forEach { it?.recycle() }
            return null
        }
        targets.forEachIndexed { i, (win, bounds) ->
            val bmp = pictures[i] ?: return@forEachIndexed
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && bmp.height > bounds.height()) {
                // The keyboard's picture covers its whole window, but its bounds only the visible keys. Scaling one into
                // the other showed the model a squashed keyboard with the app behind it.
                bounds.top = bounds.bottom - bmp.height
                bounds.right = bounds.left + bmp.width
            }
            capturedLayers.add(bounds to bmp)
        }

        if (capturedLayers.isEmpty()) return null

        // Single full-screen layer fast-path (avoids extra copy)
        if (capturedLayers.size == 1) {
            val (rect, bmp) = capturedLayers[0]
            if (rect.left == 0 && rect.top == 0 && rect.width() == screenW && rect.height() == screenH) {
                return bmp
            }
        }

        val composite = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composite)
        canvas.drawColor(Color.BLACK)
        for ((rect, bmp) in capturedLayers) {
            canvas.drawBitmap(bmp, null, rect, null)
            bmp.recycle()
        }
        return composite
    }

    private suspend fun captureSingleWindowApi34(windowId: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshotOfWindow(
                        windowId,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hw = try {
                                    Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                } finally {
                                    screenshot.hardwareBuffer.close()
                                }
                                val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                hw?.recycle()
                                if (cont.isActive) cont.resume(sw)
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private suspend fun awaitFrames(count: Int) {
        withContext(Dispatchers.Main) {
            repeat(count.coerceAtLeast(1)) {
                withTimeoutOrNull(120L) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        Choreographer.getInstance().postFrameCallback {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }
        }
    }

    /** The whole display, pointer included, straight from the graphics memory. Null when Android wants a pause between shots. */
    suspend fun captureForFilm(): Bitmap? = withTimeoutOrNull(1_200L) {
        suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bitmap = screenshot.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, screenshot.colorSpace) }
                        if (cont.isActive) cont.resume(bitmap) else bitmap?.recycle()
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                })
            } catch (e: IllegalStateException) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    suspend fun captureScreenshotBitmap(): Bitmap? {
        // The film may have used Android's allowance of about three display shots a second; wait for the next one.
        repeat(3) {
            takeDisplayShot()?.let { return it }
            delay(340)
        }
        return null
    }

    private suspend fun takeDisplayShot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(3_500L) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hwBitmap = try {
                                    Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                } finally {
                                    screenshot.hardwareBuffer.close()
                                }
                                val swBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                if (cont.isActive) cont.resume(swBitmap)
                            }

                            override fun onFailure(errorCode: Int) {
                                Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode")
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "takeScreenshot exception: ${t.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    suspend fun tapPx(x: Float, y: Float, durationMs: Long = 60L): Boolean {
        awaitWindowAtRest()
        if (pressInFilesApp(x.toInt(), y.toInt(), longPress = durationMs >= 500L)) return true
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(30L, 4000L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build(), x, y)
    }

    /**
     * A short touch at the uptime [at], or now if that has passed. Everything slow is done beforehand, so that only the touch
     * itself is left when the moment comes. Returns when it was handed to Android, or null if Android refused it.
     */
    suspend fun tapAt(x: Float, y: Float, at: Long): Long? {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, 45L)).build()
        if (at == 0L) awaitWindowAtRest() else delay(at - SystemClock.uptimeMillis() - 120L)
        return pastOwnWindows(x, y) {
            delay(at - SystemClock.uptimeMillis() - 5L)
            @Suppress("ControlFlowWithEmptyBody")
            while (SystemClock.uptimeMillis() < at) { /* the last few milliseconds: a delay may come back late */ }
            val sent = SystemClock.uptimeMillis()
            if (dispatch(gesture)) sent else null
        }
    }

    suspend fun doubleTapPx(x: Float, y: Float): Boolean {
        val ok1 = tapPx(x, y, 50L)
        kotlinx.coroutines.delay(90L)
        val ok2 = tapPx(x, y, 50L)
        return ok1 && ok2
    }

    suspend fun swipePx(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 2500L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build(), x1, y1)
    }

    /**
     * Dispatches a single continuous multi-segment touch gesture (used for 3x3 Android Pattern Lock unlock).
     */
    suspend fun performMultiPointGesturePx(points: List<Pair<Float, Float>>, durationMs: Long = 680L): Boolean {
        if (points.size < 2) return false
        val path = Path().apply {
            moveTo(points[0].first, points[0].second)
            for (i in 1 until points.size) {
                lineTo(points[i].first, points[i].second)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(250L, 3000L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build(), points.first().first, points.first().second)
    }

    /**
     * Locates the Android Keyguard 3x3 LockPatternView strictly inside `com.android.systemui`.
     */
    fun findLockPatternBounds(): Rect? {
        val roots = collectNonOverlayRoots(packageFilter = "com.android.systemui")
        val rect = Rect()
        for (root in roots) {
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                if (!n.isVisibleToUser) continue
                val vid = n.viewIdResourceName.orEmpty().lowercase()
                val cls = n.className?.toString().orEmpty().lowercase()
                if (vid.contains("lockpattern") || cls.contains("lockpatternview") || vid.contains("pattern_view")) {
                    n.getBoundsInScreen(rect)
                    if (rect.width() >= 180 && rect.height() >= 180) {
                        return Rect(rect)
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { q.addLast(it) }
                }
            }
        }
        return null
    }

    /**
     * Enters an alphanumeric password strictly into the real `com.android.systemui` Keyguard password field
     * using Accessibility ACTION_SET_TEXT (never clipboard, never shell cmdline, never third-party windows).
     */
    fun typePasswordOnSystemUiKeyguard(password: String): Boolean {
        val roots = collectNonOverlayRoots(packageFilter = "com.android.systemui")
        for (root in roots) {
            val target = findEditableTarget(root) ?: continue
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, password)
            }
            val setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (setOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                return true
            }
        }
        return false
    }

    /**
     * Runs a touch while SkyPilot's own bar lets touches through. Otherwise a tap meant for the app below landed on the bar and
     * could even press its stop button. Where a touch goes is decided where it begins, so only that point ([x], [y]) matters: a touch
     * beside the bar needs no waiting.
     */
    suspend fun <T> pastOwnWindows(x: Float, y: Float, touch: suspend () -> T): T {
        val bar = overlayYield ?: return touch()
        val place = overlayBounds?.let { it() ?: return touch() }
        if (place?.contains(x.toInt(), y.toInt()) == false) return touch()
        bar.invoke(true)
        // The bar steps aside on the main thread. On a busy phone that took longer than the two frames once allowed for it, and SkyPilot
        // opened its own menu again and again instead of the picture below.
        withTimeoutOrNull(900L) { while (overlayStoodAside?.invoke() != true) delay(8) }
        delay(24)
        return try {
            touch()
        } finally {
            overlayYield?.invoke(false)
        }
    }

    /**
     * Waits until the screen has answered a touch and come to rest: up to [firstMs] for the first change, then until nothing
     * changed for [quietMs], and never longer than [capMs], because some screens are always moving.
     */
    suspend fun settle(firstMs: Long = 420L, quietMs: Long = 130L, capMs: Long = 850L) {
        val from = System.currentTimeMillis()
        while (true) {
            delay(40)
            val now = System.currentTimeMillis()
            val last = lastScreenChangeAtMs
            val end = when {
                now - from >= capMs -> "still moving"
                last < from -> if (now - from >= firstMs) "nothing changed" else null
                else -> if (now - last >= quietMs) "quiet" else null
            } ?: continue
            Log.i("PhoneToolExecutor", "Settled after ${now - from}ms: $end")
            return
        }
    }

    /**
     * A button took the click but the screen is still the same: the window it opens may need another second, as the share sheet does.
     * A model that is told "nothing changed" at that moment presses again or gives up. True when something has moved by [maxMs].
     */
    suspend fun awaitLateAnswer(touchedAt: Long, maxMs: Long = 1_300L): Boolean {
        if (lastClickSeenAt < touchedAt) return false
        val seen = lastScreenChangeAtMs
        return withTimeoutOrNull(maxMs) {
            while (lastScreenChangeAtMs == seen) delay(40)
            true
        } ?: false
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription, x: Float, y: Float): Boolean = pastOwnWindows(x, y) { dispatch(gesture) }

    private suspend fun dispatch(gesture: GestureDescription): Boolean =
        withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    val accepted = dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null
                    )
                    if (!accepted && cont.isActive) cont.resume(false)
                } catch (t: Throwable) {
                    Log.w(TAG, "dispatchGesture exception: ${t.message}")
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false

    /** What the keyboard's bottom-right key would do in the focused field. */
    private sealed interface KeyboardAction {
        data class Submit(val action: Int) : KeyboardAction
        data object NewLine : KeyboardAction
        data object Unknown : KeyboardAction
    }

    /** The field itself says whether that key means Search, Send, Go... or just a new line, so nothing has to be guessed. */
    private fun keyboardAction(): KeyboardAction {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return KeyboardAction.Unknown
        val info = try { inputMethod?.currentInputEditorInfo } catch (_: IllegalStateException) { null } ?: return KeyboardAction.Unknown
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val multiLine = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        return when {
            info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 -> KeyboardAction.NewLine
            action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEND ||
                action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_NEXT -> KeyboardAction.Submit(action)
            multiLine -> KeyboardAction.NewLine
            else -> KeyboardAction.Unknown
        }
    }

    private fun pressKeyboardAction(action: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val connection = inputMethod?.currentInputConnection ?: return false
            connection.performEditorAction(action)
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Keyboard action failed: ${e.message}")
            false
        }
    }

    /**
     * What a field really contains. Some apps (WhatsApp among them) return the grey placeholder as if it were text, and
     * appending to it once sent "Message" in front of the user's words. A cursor can only be placed after text that exists,
     * so asking for that position tells the two apart without changing anything.
     */
    private fun realText(field: AccessibilityNodeInfo): String {
        val shown = field.text?.toString().orEmpty()
        if (shown.isEmpty() || field.isShowingHintText || shown == field.hintText?.toString()) return ""
        // Already there: Android answers "no" to moving a cursor where it stands, and the second part of a mail once replaced the first.
        if (TypedText.cursorProvesText(field.textSelectionStart, field.textSelectionEnd, shown.length)) return shown
        fun cursorAt(position: Int) = field.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position)
            }
        )
        if (cursorAt(shown.length)) return shown
        val fieldAnswers = cursorAt(0)
        return if (fieldAnswers || TypedText.looksLikePlaceholder(shown)) "" else shown
    }

    private fun commitThroughInputConnection(text: String, clearFirst: Boolean, oldLength: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val connection = inputMethod?.currentInputConnection ?: return false
            if (clearFirst && oldLength > 0) connection.setSelection(0, oldLength)
            connection.commitText(text, 1, null)
            Thread.sleep(150L) // the edit is applied by the other app
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Input connection typing failed: ${t.message}")
            false
        }
    }

    /**
     * Multi-step text input ladder (Levels 1 & 2):
     * 1. ACTION_SET_TEXT with read-back verification
     * 2. Sensitive-masked Clipboard (EXTRA_IS_SENSITIVE) + ACTION_PASTE, restoring or clearing clipboard after verify
     * Returns submittedViaIme so PhoneToolExecutor NEVER sends a duplicate Shizuku Enter!
     */
    fun typeIntoFocusedField(text: String, clearFirst: Boolean, submit: Boolean, wanted: AccessibilityNodeInfo? = null): TypeFieldResult {
        // Some apps keep the focus on their first field whatever is touched. The field that was asked for wins over the focused one.
        // It is remembered as a field, not as a place: when the keyboard opens, another field may move there.
        val target = wanted?.takeIf { it.refresh() && it.isEditable && it.isVisibleToUser } ?: findEditableTargetAcrossWindows()
            ?: return TypeFieldResult(false, "No editable text field focused or visible", false)

        val targetIsPassword = UiTreeExtractor.isSensitiveNode(target)

        if (!target.isFocused) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            try { Thread.sleep(60L) } catch (_: Throwable) {}
            target.refresh()
        }

        val currentText = realText(target)
        val prevLen = currentText.length
        val finalText = if (clearFirst || currentText.isBlank()) text else currentText + text

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        var ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var fieldChanged = false
        var reformatted = false

        if (ok && text.isNotEmpty()) {
            target.refresh()
            val rb = target.text?.toString().orEmpty()
            // Verify SET_TEXT actually took effect (some WebViews/Compose return true silently)
            if (targetIsPassword) {
                ok = rb.length >= text.length || rb.length > prevLen
            } else {
                fieldChanged = realText(target) != currentText
                when (TypedText.compare(rb, finalText)) {
                    TypedText.Match.EXACT -> Unit
                    TypedText.Match.REFORMATTED -> reformatted = true
                    // The field holds something nobody asked for, such as its own placeholder: set exactly the wanted text.
                    TypedText.Match.EXTRA, TypedText.Match.DIFFERENT -> {
                        val again = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText) }
                        if (fieldChanged) target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, again)
                        target.refresh()
                        ok = TypedText.compare(target.text?.toString().orEmpty(), finalText) == TypedText.Match.EXACT
                    }
                }
            }
        }

        // The keyboard's connection writes into the focused field, which must be this one.
        val connected = findFocusedInputNode()?.let { it == target } ?: target.isFocused
        if (!ok && !targetIsPassword && !fieldChanged && connected && commitThroughInputConnection(text, clearFirst, currentText.length)) {
            target.refresh()
            fieldChanged = realText(target) != currentText
            val match = TypedText.compare(target.text?.toString().orEmpty(), finalText)
            reformatted = match == TypedText.Match.REFORMATTED
            ok = text.isEmpty() || match == TypedText.Match.EXACT || reformatted
        }

        // Android hides the clipboard from background apps. When it cannot be read it cannot be put back either, so
        // leave the owner's copied text alone wherever the input connection above exists.
        val clipboardIsSafe = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip != null
        } catch (_: Throwable) {
            false
        }
        if (!ok && !targetIsPassword && !fieldChanged && clipboardIsSafe) {
            // Level 2: Sensitive-masked Clipboard + ACTION_PASTE (NEVER used for password fields — H6)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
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
                if (clearFirst && currentText.isNotEmpty()) {
                    val sel = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentText.length)
                    }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
                }
                ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (ok) {
                    target.refresh()
                    val pastedCheck = target.text?.toString().orEmpty()
                    if (pastedCheck != currentText) fieldChanged = true
                    val pastedIsHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText
                    if (text.isNotEmpty()) {
                        ok = !pastedIsHint && if (targetIsPassword) {
                            pastedCheck.length >= text.length || pastedCheck.length > prevLen
                        } else {
                            TypedText.compare(pastedCheck, finalText).let { it == TypedText.Match.EXACT || it == TypedText.Match.REFORMATTED }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Clipboard paste fallback failed: ${t.message}")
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

        var submittedViaIme = false
        var enterAddsLine = false
        if (ok && submit) {
            val key = if (connected) keyboardAction() else null
            if (key == KeyboardAction.NewLine) {
                enterAddsLine = true
            } else if (key is KeyboardAction.Submit && pressKeyboardAction(key.action)) {
                submittedViaIme = true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                submittedViaIme = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                try { Thread.sleep(120L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                target.refresh()
                // In chats Enter often adds a line instead of sending. Take the line back and say that nothing was sent.
                if (!targetIsPassword && target.text?.toString().orEmpty().trimEnd(' ') == finalText + "\n") {
                    val undo = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText) }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, undo)
                    submittedViaIme = false
                    enterAddsLine = true
                }
            }
        }

        target.refresh()
        return TypeFieldResult(ok, realText(target), submittedViaIme, targetIsPassword, fieldChanged || ok, reformatted, enterAddsLine)
    }

    /**
     * Semantic node locator for resilient Routines and WhatsApp Send button clicking.
     */
    fun findNodeByResourceOrLabel(
        resourceSuffix: String?,
        labelContains: String?,
        packageFilter: String? = null
    ): AccessibilityNodeInfo? {
        val allRoots = collectNonOverlayRoots(packageFilter)
        for (root in allRoots) {
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                if (n.isVisibleToUser) {
                    val rid = n.viewIdResourceName.orEmpty()
                    val t = n.text?.toString().orEmpty()
                    val d = n.contentDescription?.toString().orEmpty()
                    val matchRes = !resourceSuffix.isNullOrBlank() &&
                        (rid.endsWith("/$resourceSuffix", ignoreCase = true) || rid.equals(resourceSuffix, ignoreCase = true))
                    val matchLbl = !labelContains.isNullOrBlank() &&
                        (t.contains(labelContains, ignoreCase = true) || d.contains(labelContains, ignoreCase = true))
                    if (matchRes || matchLbl) return n
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { q.addLast(it) }
                }
            }
        }
        return null
    }

    /** The text field that lies at this point of the screen, the innermost one if several do. */
    fun editableAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val rect = Rect()
        fun hit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!node.isVisibleToUser || UiTreeExtractor.isCovered(node) || !rect.also { node.getBoundsInScreen(it) }.contains(x, y)) return null
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let(::hit)?.let { return it }
            return node.takeIf { it.isEditable }
        }
        return collectNonOverlayRoots().firstNotNullOfOrNull(::hit)
    }

    private fun canGo(node: AccessibilityNodeInfo, vararg actions: AccessibilityNodeInfo.AccessibilityAction): AccessibilityNodeInfo.AccessibilityAction? {
        val offered = node.actionList.map { it.id }
        return actions.firstOrNull { it.id in offered }
    }

    private fun scrollsVertically(node: AccessibilityNodeInfo): Boolean {
        if (canGo(node, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN) != null) return true
        if (canGo(node, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT) != null) return false
        val name = node.className?.toString().orEmpty()
        if ("Pager" in name || "Horizontal" in name) return false
        return node.collectionInfo?.let { it.rowCount > 1 || it.columnCount <= 1 } ?: true
    }

    /** The list or page that takes up most of the screen of the app in front. */
    private fun mainScrollable(vertical: Boolean, at: Pair<Int, Int>? = null): AccessibilityNodeInfo? {
        val root = try { rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        if (root.packageName?.toString() == packageName) return null
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (!n.isVisibleToUser || UiTreeExtractor.isCovered(n)) continue
            if (n.isScrollable && scrollsVertically(n) == vertical) {
                n.getBoundsInScreen(rect)
                val area = rect.width().toLong() * rect.height()
                if (at != null) {
                    if (rect.contains(at.first, at.second)) best = n // deeper ones come later: the innermost list at this place
                } else if (area >= bestArea) { best = n; bestArea = area } // of two of the same size the inner one really scrolls
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
        }
        return best
    }

    /** Whether the main list goes on above and below what is visible; null when no list says so. */
    fun moreAboveAndBelow(): Pair<Boolean, Boolean>? = try {
        mainScrollable(vertical = true)?.let { n ->
            val up = canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            val down = canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            (up != null) to (down != null)
        }
    } catch (_: Throwable) {
        null
    }

    /** Moves the main list on by one page, without the momentum of a swipe that flies past entries. False when it cannot. */
    fun scrollPage(direction: String, at: Pair<Int, Int>? = null): Boolean = try {
        val vertical = direction == "up" || direction == "down"
        val action = mainScrollable(vertical, at)?.let { n ->
            when (direction) {
                "down" -> canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                "up" -> canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                "right" -> canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                else -> canGo(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }?.let { n to it }
        }
        action != null && action.first.performAction(action.second.id)
    } catch (_: Throwable) {
        false
    }

    /** How far Android's back gesture reaches in from the left and right edge; 0 on phones with navigation buttons. */
    fun backGestureWidth(): Int = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) 0 else try {
        getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemGestures()).let { maxOf(it.left, it.right) }
    } catch (_: Throwable) {
        0
    }

    /** Pulls the screen like a finger that stops before it lets go, so that nothing flies on afterwards. */
    suspend fun dragPx(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val pull = GestureDescription.StrokeDescription(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0L, 300L, true)
        if (!dispatchGestureSuspend(GestureDescription.Builder().addStroke(pull).build(), x1, y1)) return false
        val rest = pull.continueStroke(Path().apply { moveTo(x2, y2) }, 0L, 90L, false)
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(rest).build(), x1, y1)
    }

    private fun findEditableTargetAcrossWindows(): AccessibilityNodeInfo? {
        // 1. Prefer an actually focused editable field across ALL non-overlay windows (handles Samsung OneUI multi-window & IME)
        findFocusedInputNode()?.let { focused ->
            if (focused.isEditable && focused.packageName?.toString() != packageName) return focused
        }
        val allRoots = collectNonOverlayRoots()
        for (root in allRoots) {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
                if (focused.isEditable) return focused
            }
        }
        // 2. Fall back to the first visible editable node in the top-most application window
        for (root in allRoots) {
            findEditableTarget(root)?.let { return it }
        }
        return null
    }

    private fun findEditableTarget(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
            if (focused.isEditable) return focused
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isEditable && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return null
    }

    fun findNodeByExactLabelOrDigit(digit: Char, systemUiOnly: Boolean = true): AccessibilityNodeInfo? {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        val allRoots = if (systemUiOnly) {
            collectNonOverlayRoots(packageFilter = "com.android.systemui")
        } else {
            collectNonOverlayRoots()
        }
        for (root in allRoots) {
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                val t = n.text?.toString()?.trim().orEmpty()
                val d = n.contentDescription?.toString()?.trim().orEmpty()
                if (n.isVisibleToUser && (t == digit.toString() || d == digit.toString() || d.startsWith("$digit,") || d.startsWith("$digit "))) {
                    candidates.add(n)
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { q.addLast(it) }
                }
            }
        }
        return candidates.firstOrNull { it.isClickable } ?: candidates.firstOrNull()
    }

    /** Sets a slider whose name or id contains one of [names] to [fraction] of its range. */
    fun moveSlider(names: List<String>, fraction: Float): Boolean {
        val slider = findSlider(names) ?: return false
        val range = slider.rangeInfo ?: return false
        val value = range.min + (range.max - range.min) * fraction.coerceIn(0f, 1f)
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
        return slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args)
    }

    /** Where the slider stands, from 0 to 1. */
    fun sliderPosition(names: List<String>): Float? {
        val range = findSlider(names)?.rangeInfo ?: return null
        return if (range.max > range.min) (range.current - range.min) / (range.max - range.min) else null
    }

    /** The same with a finger: from where the slider stands now to [fraction]. */
    suspend fun dragSlider(names: List<String>, fraction: Float): Boolean {
        val slider = findSlider(names) ?: return false
        val box = Rect().also { slider.getBoundsInScreen(it) }
        if (box.width() < 50) return false
        val now = sliderPosition(names) ?: 0.5f
        fun x(part: Float) = (box.left + box.width() * part).coerceIn(box.left + 4f, box.right - 4f)
        // An end is reached safely only by going past it.
        val end = when { fraction >= 0.98f -> getScreenDimensions().first - 3f; fraction <= 0.02f -> 3f; else -> x(fraction) }
        return swipePx(x(now.coerceIn(0f, 1f)), box.exactCenterY(), end, box.exactCenterY(), 450L)
    }

    /**
     * Moves the slider that is called [label], stands right below that writing, or fills [bounds]. Returns where it stands
     * afterwards, from 0 to 1, or null if there is no such slider.
     */
    suspend fun setSlider(label: String, bounds: Rect?, fraction: Float): Float? {
        val sliders = ArrayList<AccessibilityNodeInfo>()
        val writings = ArrayList<Rect>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || !node.isVisibleToUser) return
            if (node.rangeInfo != null) sliders.add(node)
            else if (label.isNotBlank() && node.text?.contains(label, ignoreCase = true) == true) writings.add(Rect().also { node.getBoundsInScreen(it) })
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.forEach { w -> w.root?.let { walk(it, 0) } }
        fun box(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }
        val slider = sliders.firstOrNull { bounds != null && box(it) == bounds }
            ?: sliders.firstOrNull { label.isNotBlank() && "${it.contentDescription} ${it.text}".contains(label, ignoreCase = true) }
            ?: writings.firstNotNullOfOrNull { w -> sliders.filter { box(it).centerY() >= w.top }.minByOrNull { box(it).centerY() - w.top } }
            ?: sliders.singleOrNull()
            ?: return null
        fun stands(): Float {
            slider.refresh()
            val r = slider.rangeInfo ?: return 0f
            return if (r.max > r.min) (r.current - r.min) / (r.max - r.min) else 0f
        }
        val goal = fraction.coerceIn(0f, 1f)
        val range = slider.rangeInfo ?: return null
        slider.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, range.min + (range.max - range.min) * goal) }
        )
        for (i in 0 until 6) { delay(100); if (kotlin.math.abs(stands() - goal) < 0.08f) return stands() }
        // Some sliders only believe a finger.
        val b = box(slider)
        fun x(part: Float) = (b.left + b.width() * part).coerceIn(b.left + 4f, b.right - 4f)
        swipePx(x(stands()), b.exactCenterY(), x(goal), b.exactCenterY(), 450L)
        delay(500)
        return stands()
    }

    private fun findSlider(names: List<String>): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 40 || !node.isVisibleToUser) return null
            val called = "${node.contentDescription} ${node.text} ${node.viewIdResourceName}"
            if (node.rangeInfo != null && names.any { called.contains(it, ignoreCase = true) }) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, depth + 1) }?.let { return it }
            return null
        }
        return windows.firstNotNullOfOrNull { w -> w.root?.let { find(it, 0) } }
    }

    fun performSystemKey(key: String): Boolean = when (key.lowercase()) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "power_dialog" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        "lock_screen" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        else -> false
    }

    companion object {
        /** Set by the floating bar: true while a touch must pass through it. */
        @Volatile
        var overlayYield: ((Boolean) -> Unit)? = null

        /** Where SkyPilot's own bar is on the screen; null when it is not there. */
        @Volatile
        var overlayBounds: (() -> Rect?)? = null

        /** Whether the bar really lets touches through by now. */
        @Volatile
        var overlayStoodAside: (() -> Boolean)? = null

        private const val TAG = "SkyPilotA11y"

        /** The narrowest uncovered part of a button that is still worth touching. */
        private const val WINDOW_SLIDE_MS = 450L
        private const val PAGE_WAIT_MS = 6_000L
        private const val APP_WAIT_MS = 2_000L
        private const val BLANK_WAIT_MS = 2_000L
        private const val FRESH_MS = 400L
        private const val MIN_FREE_STRIP_DP = 20f

        @Volatile
        var instance: SkyPilotAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
