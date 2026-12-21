package com.skypilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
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
import android.view.accessibility.AccessibilityWindowInfo
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.service.SkyPilotForegroundService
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
    val isPassword: Boolean = false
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        refreshTrueForegroundPackage()
        Log.i(TAG, "SkyPilotAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            trueForegroundPackage.isEmpty()
        ) {
            refreshTrueForegroundPackage()
        }
        if (pkg.isNotEmpty() && pkg != packageName) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                lastForegroundPackage = pkg
            }
            lastScreenChangeAtMs = System.currentTimeMillis()
        }
    }

    fun refreshTrueForegroundPackage(): String {
        val winList = try { windows } catch (_: Throwable) { null }
        val appPkg = winList
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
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
        refreshTrueForegroundPackage()
        val (w, h) = getScreenDimensions()
        val snap = UiTreeExtractor.extract(
            windows = try { windows } catch (_: Throwable) { null },
            activeRoot = try { rootInActiveWindow } catch (_: Throwable) { null },
            screenWidth = w,
            screenHeight = h,
            epoch = epochCounter.incrementAndGet(),
            includeOwnPackage = includeOwnPackage
        )
        snapshotCache[snap.epoch] = snap
        lastSnapshot = snap
        return snap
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
                if (!n.isVisibleToUser) continue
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

    private fun collectNonOverlayRoots(packageFilter: String? = null): List<AccessibilityNodeInfo> {
        val roots = try {
            windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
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

        for (win in visibleWindows) {
            val bounds = Rect()
            try { win.getBoundsInScreen(bounds) } catch (_: Throwable) { continue }
            if (bounds.width() <= 4 || bounds.height() <= 4) continue
            val bmp = captureSingleWindowApi34(win.id)
            if (bmp == null) {
                // Any secure/failed application window triggers clean fallback to full-display capture
                if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    capturedLayers.forEach { it.second.recycle() }
                    return null
                }
                continue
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

    suspend fun captureScreenshotBitmap(): Bitmap? {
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
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(30L, 4000L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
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
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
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
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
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

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean =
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

    /**
     * Multi-step text input ladder (Levels 1 & 2):
     * 1. ACTION_SET_TEXT with read-back verification
     * 2. Sensitive-masked Clipboard (EXTRA_IS_SENSITIVE) + ACTION_PASTE, restoring or clearing clipboard after verify
     * Returns submittedViaIme so PhoneToolExecutor NEVER sends a duplicate Shizuku Enter!
     */
    fun typeIntoFocusedField(text: String, clearFirst: Boolean, submit: Boolean): TypeFieldResult {
        val target = findEditableTargetAcrossWindows()
            ?: return TypeFieldResult(false, "No editable text field focused or visible", false)

        val targetIsPassword = UiTreeExtractor.isSensitiveNode(target)

        if (!target.isFocused) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            try { Thread.sleep(60L) } catch (_: Throwable) {}
            target.refresh()
        }

        val rawText = target.text?.toString().orEmpty()
        val hintText = target.hintText?.toString().orEmpty()
        val showingHint = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText) ||
            (rawText.isNotEmpty() && hintText.isNotEmpty() && rawText == hintText)
        val currentText = if (showingHint) "" else rawText
        val prevLen = currentText.length
        val finalText = if (clearFirst || currentText.isBlank()) text else currentText + text

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        var ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (ok) {
            target.refresh()
            val rb = target.text?.toString().orEmpty()
            val rbIsHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText
            // Verify SET_TEXT actually took effect (some WebViews/Compose return true silently)
            if (text.isNotEmpty()) {
                ok = !rbIsHint && if (targetIsPassword) {
                    rb.length >= text.length || rb.length > prevLen
                } else {
                    rb.contains(text.take(6))
                }
            }
        }

        if (!ok && !targetIsPassword) {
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
                    val pastedIsHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText
                    if (text.isNotEmpty()) {
                        ok = !pastedIsHint && if (targetIsPassword) {
                            pastedCheck.length >= text.length || pastedCheck.length > prevLen
                        } else {
                            pastedCheck.contains(text.take(6))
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
        if (ok && submit) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                submittedViaIme = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }

        target.refresh()
        val readBack = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText) {
            ""
        } else {
            target.text?.toString().orEmpty()
        }
        return TypeFieldResult(ok, readBack, submittedViaIme, targetIsPassword)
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
        private const val TAG = "SkyPilotA11y"

        @Volatile
        var instance: SkyPilotAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
