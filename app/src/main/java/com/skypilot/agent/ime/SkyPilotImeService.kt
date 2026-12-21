package com.skypilot.agent.ime

import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-lightweight Level-4 Unicode/Arabic/Darija/Emoji fallback keyboard.
 * Activated momentarily via Shizuku `ime set` ONLY when ACTION_SET_TEXT and ACTION_PASTE both fail
 * on difficult WebViews/Compose/games, then immediately restores the user's keyboard.
 *
 * Security: uses strictly in-process invocation (`commitTextInProcess`) with zero BroadcastReceiver
 * exposure so no external app can inject text through this IME.
 */
class SkyPilotImeService : InputMethodService() {

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        isActive = true
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        hasBoundInput = currentInputConnection != null
    }

    override fun onFinishInput() {
        hasBoundInput = false
        super.onFinishInput()
    }

    override fun onCreateInputView(): View {
        return FrameLayout(this).apply {
            minimumHeight = 1
        }
    }

    override fun onDestroy() {
        hasBoundInput = false
        isActive = false
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    private fun commitTextOnMainThread(text: String, submit: Boolean): Boolean {
        val ic = currentInputConnection ?: return false
        if (text.isEmpty()) return false
        val committed = ic.commitText(text, 1)
        if (submit) {
            val actionOk = ic.performEditorAction(EditorInfo.IME_ACTION_SEND)
            if (!actionOk) {
                val now = SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                ic.sendKeyEvent(KeyEvent(now, now + 15L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
            }
        }
        if (committed) {
            lastCommittedAtMs = System.currentTimeMillis()
            Log.i(TAG, "Committed ${text.length} chars in-process via SkyPilotImeService")
        }
        return committed
    }

    companion object {
        private const val TAG = "SkyPilotIme"
        const val COMPONENT_ID = "com.skypilot.agent/.ime.SkyPilotImeService"

        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        private var activeInstance: SkyPilotImeService? = null

        @Volatile
        private var hasBoundInput: Boolean = false

        @Volatile
        var isActive: Boolean = false
            private set

        @Volatile
        var lastCommittedAtMs: Long = 0L
            private set

        fun hasInputConnection(): Boolean {
            if (!isActive) return false
            if (hasBoundInput) return true
            return try {
                activeInstance?.currentInputConnection != null
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Direct in-process commit replacing the legacy BroadcastReceiver (eliminates IPC spoof surface).
         */
        fun commitTextInProcess(text: String, submit: Boolean): Boolean {
            val inst = activeInstance ?: return false
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return inst.commitTextOnMainThread(text, submit)
            }
            val result = AtomicBoolean(false)
            val latch = CountDownLatch(1)
            mainHandler.post {
                try {
                    result.set(inst.commitTextOnMainThread(text, submit))
                } finally {
                    latch.countDown()
                }
            }
            latch.await(700L, TimeUnit.MILLISECONDS)
            return result.get()
        }
    }
}
