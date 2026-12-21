package com.skypilot.agent.shizuku

import android.content.Context
import android.os.Binder
import android.os.Parcel
import android.os.Process as AndroidProcess
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.skypilot.agent.BuildConfig
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Method
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * Persistent Shizuku UserService running inside uid=2000(shell) process.
 * Avoids spawning a fresh `sh` process on every tap/command:
 * - Injects touch/swipe/key events directly via InputManagerGlobal (API 34+) / InputManager reflection (sub-20ms)
 *   with persistent shell fallback
 * - Keeps a single live `sh` session for rapid shell commands
 * - Uses raw Binder.onTransact so zero AIDL build complexity is needed across AGP versions
 */
class ShizukuUserService : Binder {

    private var persistentProc: Process? = null
    private var procIn: BufferedWriter? = null
    private var procOut: BufferedReader? = null
    private val shellLock = Any()

    @Volatile
    private var allowedCallerUid: Int = -1

    @Volatile
    private var cachedInjector: Pair<Any, Method>? = null
    @Volatile
    private var injectorResolved = false

    constructor() : super() {
        allowedCallerUid = resolveOwnPackageUidFromSystem()
        warmUp()
    }

    /** Shizuku v13+ prefers passing a Context constructor so we can verify caller UID cleanly. */
    constructor(context: Context) : super() {
        allowedCallerUid = try {
            context.packageManager.getPackageUid(BuildConfig.APPLICATION_ID, 0)
        } catch (_: Throwable) {
            resolveOwnPackageUidFromSystem()
        }
        warmUp()
    }

    private fun warmUp() {
        try {
            resolveInputInjector()
        } catch (_: Throwable) {}
    }

    private fun resolveOwnPackageUidFromSystem(): Int {
        return try {
            val res = runPersistentShell("dumpsys package ${BuildConfig.APPLICATION_ID} | grep -m 1 userId=")
            val match = Regex("""userId=(\d+)""").find(res.second)
            match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    private fun enforceAuthorizedCaller() {
        val callingUid = Binder.getCallingUid()
        val myUid = AndroidProcess.myUid()
        if (callingUid == myUid || callingUid == 0) return
        val expected = allowedCallerUid
        if (expected > 0 && callingUid != expected) {
            Log.e(TAG, "Rejected unauthorized ShizukuUserService binder call from uid=$callingUid (expected=$expected)")
            throw SecurityException("Unauthorized ShizukuUserService caller")
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code in TX_PING..TX_DESTROY) {
            enforceAuthorizedCaller()
        }
        return when (code) {
            TX_PING -> {
                reply?.writeNoException()
                reply?.writeInt(1)
                true
            }
            TX_TAP -> {
                data.enforceInterface(DESCRIPTOR)
                val x = data.readFloat()
                val y = data.readFloat()
                val ok = injectTapFast(x, y) || runPersistentShell("input tap ${x.toInt()} ${y.toInt()}").first == 0
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                true
            }
            TX_SWIPE -> {
                data.enforceInterface(DESCRIPTOR)
                val x1 = data.readFloat()
                val y1 = data.readFloat()
                val x2 = data.readFloat()
                val y2 = data.readFloat()
                val dur = data.readInt()
                val ok = injectSwipeFast(x1, y1, x2, y2, dur) ||
                    runPersistentShell("input swipe ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()} $dur").first == 0
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                true
            }
            TX_KEY -> {
                data.enforceInterface(DESCRIPTOR)
                val keyCode = data.readInt()
                val ok = injectKeyFast(keyCode) || runPersistentShell("input keyevent $keyCode").first == 0
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                true
            }
            TX_SHELL -> {
                data.enforceInterface(DESCRIPTOR)
                val cmd = data.readString().orEmpty()
                val (exitCode, out) = runPersistentShell(cmd)
                reply?.writeNoException()
                reply?.writeInt(exitCode)
                reply?.writeString(out)
                true
            }
            TX_DESTROY -> {
                closeShell()
                reply?.writeNoException()
                Thread({
                    try { Thread.sleep(60L) } catch (_: Throwable) {}
                    exitProcess(0)
                }, "ShizukuSvc-Exit").apply { isDaemon = true }.start()
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    private fun ensureShellLocked() {
        val p = persistentProc
        if (p != null && p.isAlive) return
        closeShell()
        val proc = ProcessBuilder("/system/bin/sh").redirectErrorStream(true).start()
        persistentProc = proc
        procIn = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        procOut = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
    }

    private fun runPersistentShell(cmd: String): Pair<Int, String> = synchronized(shellLock) {
        if (cmd.isBlank()) return -1 to ""
        return try {
            ensureShellLocked()
            val marker = "__SP_END_${UUID.randomUUID().toString().take(8)}__"
            val writer = procIn ?: return -1 to "Shell writer unavailable"
            val reader = procOut ?: return -1 to "Shell reader unavailable"

            writer.write(cmd)
            writer.write("\nprintf '\\n${marker}:%d\\n' \$?\n")
            writer.flush()

            val sb = StringBuilder()
            val resultRef = AtomicReference<Pair<Int, String>?>(null)
            val errRef = AtomicReference<Throwable?>(null)
            val readerThread = Thread({
                try {
                    var exitCode = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        val idx = line.indexOf("$marker:")
                        if (idx >= 0) {
                            if (idx > 0) sb.append(line.substring(0, idx))
                            exitCode = line.substring(idx + marker.length + 1).trim().toIntOrNull() ?: 0
                            break
                        }
                        if (sb.length < 24_000) {
                            sb.append(line).append('\n')
                        }
                    }
                    resultRef.set(exitCode to sb.toString().trim())
                } catch (t: Throwable) {
                    errRef.set(t)
                }
            }, "ShizukuSvc-ShellRead").apply { isDaemon = true }

            readerThread.start()
            readerThread.join(SHELL_TIMEOUT_MS)
            if (readerThread.isAlive) {
                Log.w(TAG, "Persistent shell timed out after ${SHELL_TIMEOUT_MS}ms; resetting shell")
                closeShell()
                readerThread.interrupt()
                return -4 to "Persistent shell timed out after ${SHELL_TIMEOUT_MS}ms"
            }

            errRef.get()?.let { t ->
                Log.w(TAG, "Persistent shell reader failed: ${t.message}")
                closeShell()
                return -3 to (t.message ?: "shell error")
            }

            resultRef.get() ?: (-3 to "Shell stream closed unexpectedly")
        } catch (t: Throwable) {
            Log.w(TAG, "Persistent shell error: ${t.message}")
            closeShell()
            -3 to (t.message ?: "shell error")
        }
    }

    private fun resolveInputInjector(): Pair<Any, Method>? {
        if (injectorResolved) return cachedInjector
        synchronized(this) {
            if (injectorResolved) return cachedInjector
            val classNames = listOf(
                "android.hardware.input.InputManagerGlobal", // Android 14+ (API 34+)
                "android.hardware.input.InputManager"        // Android 11-13
            )
            for (name in classNames) {
                try {
                    val cls = Class.forName(name)
                    val instance = cls.getMethod("getInstance").invoke(null) ?: continue
                    val inject = cls.getMethod(
                        "injectInputEvent",
                        android.view.InputEvent::class.java,
                        Int::class.javaPrimitiveType
                    )
                    cachedInjector = instance to inject
                    injectorResolved = true
                    Log.i(TAG, "Fast input injection bound to $name")
                    return cachedInjector
                } catch (_: Throwable) {
                    // try next candidate
                }
            }
            injectorResolved = true
            Log.w(TAG, "Direct InputManager reflection unavailable; using persistent shell fallback")
            return null
        }
    }

    private fun obtainTouchEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float): MotionEvent {
        val pressure = if (action == MotionEvent.ACTION_UP) 0.0f else 1.0f
        return MotionEvent.obtain(downTime, eventTime, action, x, y, pressure, 1.0f, 0, 1.0f, 1.0f, 0, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
    }

    private fun injectTapFast(x: Float, y: Float): Boolean = try {
        val (im, inject) = resolveInputInjector() ?: return false
        val downTime = SystemClock.uptimeMillis()
        val down = obtainTouchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
        val ok1 = inject.invoke(im, down, 2) as? Boolean ?: false
        down.recycle()
        Thread.sleep(32L)
        val up = obtainTouchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
        val ok2 = inject.invoke(im, up, 2) as? Boolean ?: false
        up.recycle()
        ok1 && ok2
    } catch (t: Throwable) {
        Log.w(TAG, "injectTapFast fallback: ${t.message}")
        false
    }

    private fun injectSwipeFast(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int): Boolean = try {
        val (im, inject) = resolveInputInjector() ?: return false
        val dur = durationMs.coerceIn(80, 2500).toLong()
        val steps = (dur / 16L).toInt().coerceIn(6, 40)
        val stepDelay = (dur / steps).coerceAtLeast(8L)
        val downTime = SystemClock.uptimeMillis()

        val down = obtainTouchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1)
        val okDown = inject.invoke(im, down, 2) as? Boolean ?: false
        down.recycle()
        if (!okDown) return false

        for (i in 1 until steps) {
            Thread.sleep(stepDelay)
            val t = i.toFloat() / steps.toFloat()
            val mx = x1 + (x2 - x1) * t
            val my = y1 + (y2 - y1) * t
            val move = obtainTouchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, mx, my)
            inject.invoke(im, move, 2)
            move.recycle()
        }
        Thread.sleep(stepDelay)
        val up = obtainTouchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2)
        val okUp = inject.invoke(im, up, 2) as? Boolean ?: false
        up.recycle()
        okUp
    } catch (t: Throwable) {
        Log.w(TAG, "injectSwipeFast fallback: ${t.message}")
        false
    }

    private fun injectKeyFast(keyCode: Int): Boolean = try {
        val (im, inject) = resolveInputInjector() ?: return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val ok1 = inject.invoke(im, down, 2) as? Boolean ?: false
        val ok2 = inject.invoke(im, up, 2) as? Boolean ?: false
        ok1 && ok2
    } catch (t: Throwable) {
        Log.w(TAG, "injectKeyFast fallback: ${t.message}")
        false
    }

    private fun closeShell() {
        try { procIn?.close() } catch (_: Throwable) {}
        try { procOut?.close() } catch (_: Throwable) {}
        try { persistentProc?.destroyForcibly() } catch (_: Throwable) {
            try { persistentProc?.destroy() } catch (_: Throwable) {}
        }
        procIn = null
        procOut = null
        persistentProc = null
    }

    companion object {
        private const val TAG = "ShizukuUserSvc"
        private const val SHELL_TIMEOUT_MS = 10_000L
        const val DESCRIPTOR = "com.skypilot.agent.IShizukuUserService"
        const val TX_PING = FIRST_CALL_TRANSACTION + 1
        const val TX_TAP = FIRST_CALL_TRANSACTION + 2
        const val TX_SWIPE = FIRST_CALL_TRANSACTION + 3
        const val TX_KEY = FIRST_CALL_TRANSACTION + 4
        const val TX_SHELL = FIRST_CALL_TRANSACTION + 5
        const val TX_DESTROY = FIRST_CALL_TRANSACTION + 6
    }
}
