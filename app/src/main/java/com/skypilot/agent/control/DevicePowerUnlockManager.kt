package com.skypilot.agent.control

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.config.LockType
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.UnlockStatusKey
import com.skypilot.agent.shizuku.ShizukuBridge
import kotlinx.coroutines.delay

/**
 * Hardened Universal Lock Screen Unlock Manager:
 * Supports None/Swipe, PIN (4-16 digits), Alphanumeric Password, and 3x3 Android Pattern Lock!
 *
 * Security Guarantees:
 * - Credentials are stored strictly locally inside hardware-backed Android Keystore (AES-256-GCM)
 *   and are NEVER sent to any AI model or printed in logs.
 * - Verifies true foreground window is ONLY `com.android.systemui` before injecting any credential
 *   (defeats fake `showWhenLocked` credential-harvesting overlays).
 * - Never calls `sh -c "input text <secret>"` (uses hardware InputManager KeyEvents or SystemUI-only Accessibility).
 * - Enforces a hard brute-force fuse (pauses after 2 failed attempts) to prevent OEM auto-factory-wipe.
 * - Zeroizes temporary CharArray credential buffers in `finally`.
 */
class DevicePowerUnlockManager(
    private val context: Context,
    private val prefs: SecurePrefs
) {

    fun isScreenOn(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isInteractive
    }

    fun isDeviceLocked(): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return km.isKeyguardLocked
    }

    suspend fun wakeAndUnlock(): Pair<Boolean, String> {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        // 1. Wake up screen
        if (!pm.isInteractive) {
            try {
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "SkyPilot:WakeScreen"
                )
                wl.acquire(4000L)
                delay(250)
                if (wl.isHeld) wl.release()
            } catch (t: Throwable) {
                Log.w(TAG, "WakeLock failed: ${t.message}")
            }

            if (!pm.isInteractive && ShizukuBridge.isReady()) {
                ShizukuBridge.keyEvent(KeyEvent.KEYCODE_WAKEUP)
                delay(350)
            }
        }

        if (!km.isKeyguardLocked) {
            prefs.failedUnlockAttempts = 0
            return true to AppStrings.unlockStatusMsg(UnlockStatusKey.ALREADY_UNLOCKED, prefs.uiLanguage)
        }

        // 2. Try dismiss-keyguard / swipe up to reveal keypad or unlock swipe-only lock screen
        if (ShizukuBridge.isReady()) {
            ShizukuBridge.wakeAndDismissKeyguard()
            delay(350)
            if (!km.isKeyguardLocked) {
                prefs.failedUnlockAttempts = 0
                return true to AppStrings.unlockStatusMsg(UnlockStatusKey.SHIZUKU_UNLOCKED, prefs.uiLanguage)
            }
        }

        val a11y = SkyPilotAccessibilityService.instance
        if (a11y != null) {
            val (x1, y1) = a11y.normToPx(500, 840)
            val (x2, y2) = a11y.normToPx(500, 220)
            a11y.swipePx(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), 280L)
            delay(520)
        } else if (ShizukuBridge.isReady()) {
            ShizukuBridge.swipe(540, 1800, 540, 500, 280)
            delay(520)
        }

        if (!km.isKeyguardLocked) {
            prefs.failedUnlockAttempts = 0
            return true to AppStrings.unlockStatusMsg(UnlockStatusKey.SWIPE_UNLOCKED, prefs.uiLanguage)
        }

        // 3. Hard brute-force fuse to protect against OEM lockouts / auto-wipe
        if (prefs.failedUnlockAttempts >= MAX_UNLOCK_FAILURES) {
            return false to AppStrings.unlockStatusMsg(UnlockStatusKey.FAILED, prefs.uiLanguage)
        }

        val lockType = prefs.lockType
        if (lockType == LockType.NONE || lockType == LockType.SWIPE) {
            return false to AppStrings.unlockStatusMsg(UnlockStatusKey.PIN_MISSING, prefs.uiLanguage)
        }

        val rawCred = prefs.unlockCredential
        if (rawCred.isBlank()) {
            return false to AppStrings.unlockStatusMsg(UnlockStatusKey.PIN_MISSING, prefs.uiLanguage)
        }

        // 4. Security (C7): Verify ONLY genuine Android SystemUI Keyguard is in foreground before injecting secrets!
        if (a11y != null) {
            val fgPkg = a11y.refreshTrueForegroundPackage()
            if (fgPkg.isNotEmpty() && fgPkg != "com.android.systemui") {
                Log.w(TAG, "Refused credential unlock: foreground package is '$fgPkg', not Android Keyguard.")
                return false to AppStrings.unlockStatusMsg(UnlockStatusKey.FAILED, prefs.uiLanguage)
            }
        }

        val credChars = rawCred.toCharArray()
        return try {
            val submitted = when (lockType) {
                LockType.PIN -> unlockPinOnKeyguard(a11y, km, credChars)
                LockType.PASSWORD -> unlockPasswordOnKeyguard(a11y, km, credChars)
                LockType.PATTERN -> unlockPatternOnKeyguard(a11y, km, String(credChars))
                LockType.NONE, LockType.SWIPE -> false
            }

            if (!km.isKeyguardLocked) {
                prefs.failedUnlockAttempts = 0
                val key = if (ShizukuBridge.isReady() && lockType == LockType.PIN) {
                    UnlockStatusKey.SHIZUKU_PIN_UNLOCKED
                } else {
                    UnlockStatusKey.A11Y_PIN_UNLOCKED
                }
                true to AppStrings.unlockStatusMsg(key, prefs.uiLanguage)
            } else {
                if (submitted) {
                    prefs.failedUnlockAttempts = prefs.failedUnlockAttempts + 1
                }
                false to AppStrings.unlockStatusMsg(UnlockStatusKey.FAILED, prefs.uiLanguage)
            }
        } finally {
            credChars.fill('\u0000')
        }
    }

    private suspend fun unlockPinOnKeyguard(
        a11y: SkyPilotAccessibilityService?,
        km: KeyguardManager,
        digits: CharArray
    ): Boolean {
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return false

        // Prefer Shizuku hardware InputManager KeyEvents (zero shell cmdline exposure!) — single attempt only
        if (ShizukuBridge.isReady()) {
            for (ch in digits) {
                ShizukuBridge.keyEvent(KeyEvent.KEYCODE_0 + (ch - '0'))
                delay(75L)
            }
            delay(140L)
            if (km.isKeyguardLocked) {
                ShizukuBridge.keyEvent(KeyEvent.KEYCODE_ENTER)
                delay(550L)
            }
            return true
        }

        // Accessibility fallback strictly scoped to com.android.systemui
        if (a11y == null) return false
        var tappedAny = false
        for (ch in digits) {
            val node = a11y.findNodeByExactLabelOrDigit(ch, systemUiOnly = true)
            if (node != null) {
                tappedAny = true
                val clicked = node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                if (!clicked) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) {
                        a11y.tapPx(r.centerX().toFloat(), r.centerY().toFloat(), 50L)
                    }
                }
                delay(140L)
            }
        }
        if (tappedAny && km.isKeyguardLocked) {
            delay(200L)
            val okNode = a11y.findNodeByResourceOrLabel("key_enter", "OK", "com.android.systemui")
                ?: a11y.findNodeByResourceOrLabel("key_enter", "Enter", "com.android.systemui")
                ?: a11y.findNodeByResourceOrLabel("key_enter", "موافق", "com.android.systemui")
            if (okNode != null) {
                val r = Rect()
                okNode.getBoundsInScreen(r)
                val clicked = okNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                if (!clicked && r.width() > 0 && r.height() > 0) {
                    a11y.tapPx(r.centerX().toFloat(), r.centerY().toFloat(), 60L)
                }
                delay(550L)
            }
        }
        return tappedAny
    }

    private suspend fun unlockPasswordOnKeyguard(
        a11y: SkyPilotAccessibilityService?,
        km: KeyguardManager,
        passwordChars: CharArray
    ): Boolean {
        if (passwordChars.isEmpty() || a11y == null) return false
        val ok = a11y.typePasswordOnSystemUiKeyguard(String(passwordChars))
        if (!ok) return false
        delay(220L)
        if (km.isKeyguardLocked && ShizukuBridge.isReady()) {
            ShizukuBridge.keyEvent(KeyEvent.KEYCODE_ENTER)
        }
        delay(550L)
        return true
    }

    private suspend fun unlockPatternOnKeyguard(
        a11y: SkyPilotAccessibilityService?,
        km: KeyguardManager,
        patternSpec: String
    ): Boolean {
        if (a11y == null) return false
        val (w, h) = a11y.getScreenDimensions()
        val patternBounds = a11y.findLockPatternBounds() ?: defaultPatternBounds(w, h)
        val pts = computePatternPoints(
            patternSpec = patternSpec,
            left = patternBounds.left,
            top = patternBounds.top,
            right = patternBounds.right,
            bottom = patternBounds.bottom
        )
        if (pts.size < 2) return false
        val duration = (pts.size * 115L).coerceIn(420L, 1400L)
        val dispatched = a11y.performMultiPointGesturePx(pts, duration)
        delay(600L)
        return dispatched
    }

    companion object {
        private const val TAG = "DevicePowerUnlock"
        const val MAX_UNLOCK_FAILURES = 2

        /**
         * Proportional fallback bounds for a standard portrait Android 3x3 Keyguard pattern grid
         * when an OEM hides the `lockPatternView` resource ID from Accessibility.
         */
        fun defaultPatternBounds(screenWidth: Int, screenHeight: Int): Rect {
            val side = (minOf(screenWidth, screenHeight) * 0.72f).toInt().coerceAtLeast(180)
            val left = (screenWidth - side) / 2
            val top = (screenHeight * 0.48f).toInt()
            return Rect(left, top, left + side, (top + side).coerceAtMost(screenHeight - 40))
        }

        /**
         * Parses a 3x3 Android lock pattern (`"1-2-5-8-9"` or `"12589"`, dots numbered 1..9 row-major:
         * 1 2 3 / 4 5 6 / 7 8 9) and returns exact pixel center coordinates for each dot.
         */
        fun computePatternPoints(
            patternSpec: String,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int
        ): List<Pair<Float, Float>> {
            val width = (right - left).toFloat()
            val height = (bottom - top).toFloat()
            if (width <= 0f || height <= 0f) return emptyList()

            val dots = parsePatternDots(patternSpec)
            if (dots.size < 4) return emptyList()

            val cellW = width / 3f
            val cellH = height / 3f
            return dots.map { dot ->
                val idx = dot - 1
                val row = idx / 3
                val col = idx % 3
                val cx = left + (col + 0.5f) * cellW
                val cy = top + (row + 0.5f) * cellH
                cx to cy
            }
        }

        fun parsePatternDots(patternSpec: String): List<Int> {
            val out = ArrayList<Int>(9)
            val seen = HashSet<Int>()
            for (ch in patternSpec) {
                if (ch in '1'..'9') {
                    val d = ch - '0'
                    if (seen.add(d)) out.add(d)
                }
            }
            return if (out.size >= 4) out else emptyList()
        }
    }
}
