package com.skypilot.agent.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.skypilot.agent.BuildConfig
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

/**
 * High-speed Shizuku Bridge with:
 * - Persistent ShizukuUserService (direct InputManager injection + live `sh` session for sub-25ms actions)
 * - Automatic Shizuku Health Guard (detects binder death, unbinds cleanly, falls back smoothly)
 * - Safe waiter-thread fallback for standalone `execShell` & `screencap`
 */
object ShizukuBridge {

    private const val TAG = "ShizukuBridge"
    const val REQUEST_CODE_SHIZUKU = 7420

    @Volatile
    private var userServiceBinder: IBinder? = null

    @Volatile
    private var stateListener: (() -> Unit)? = null

    private val bindingInProgress = AtomicBoolean(false)
    @Volatile
    private var bindAttemptedAtMs: Long = 0L
    private val listenersRegistered = AtomicBoolean(false)

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShizukuUserService::class.java.name))
            .tag("skypilot_svc")
            .daemon(false)
            .processNameSuffix("shizuku_svc")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            userServiceBinder = service
            bindingInProgress.set(false)
            Log.i(TAG, "ShizukuUserService bound (fast injection ready)")
            notifyStateListener()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userServiceBinder = null
            bindingInProgress.set(false)
            Log.w(TAG, "ShizukuUserService disconnected")
            notifyStateListener()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (isPermissionGranted()) {
            ensureUserServiceBound()
        }
        notifyStateListener()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        userServiceBinder = null
        bindingInProgress.set(false)
        notifyStateListener()
    }

    init {
        ensureListenersRegistered()
    }

    fun setStateListener(listener: (() -> Unit)?) {
        stateListener = listener
        if (listener != null) {
            ensureListenersRegistered()
        }
    }

    private fun ensureListenersRegistered() {
        if (!listenersRegistered.compareAndSet(false, true)) return
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (t: Throwable) {
            listenersRegistered.set(false)
            Log.w(TAG, "Failed to register Shizuku binder listeners: ${t.message}")
        }
    }

    private fun notifyStateListener() {
        try {
            stateListener?.invoke()
        } catch (_: Throwable) {}
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isPermissionGranted(): Boolean = try {
        if (!isBinderAlive()) false
        else if (Shizuku.isPreV11()) false
        else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isReady(): Boolean = isBinderAlive() && isPermissionGranted()

    fun isUserServiceBound(): Boolean = userServiceBinder?.isBinderAlive == true

    /**
     * Health Guard: binds persistent UserService when Shizuku is alive, or clears stale reference on death.
     */
    fun ensureUserServiceBound() {
        ensureListenersRegistered()
        if (!isReady()) {
            userServiceBinder = null
            bindingInProgress.set(false)
            return
        }
        if (isUserServiceBound()) return
        val now = System.currentTimeMillis()
        if (bindingInProgress.get() && (now - bindAttemptedAtMs) < 5_000L) return
        bindingInProgress.set(true)
        bindAttemptedAtMs = now
        try {
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
        } catch (t: Throwable) {
            bindingInProgress.set(false)
            Log.w(TAG, "bindUserService failed (fallback execShell stays active): ${t.message}")
        }
    }

    fun unbindUserService() {
        try {
            userServiceBinder?.let { b ->
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    b.transact(ShizukuUserService.TX_DESTROY, data, reply, 0)
                } finally {
                    data.recycle(); reply.recycle()
                }
            }
            if (isBinderAlive()) {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            }
        } catch (_: Throwable) {}
        userServiceBinder = null
        bindingInProgress.set(false)
    }

    fun requestPermission(): Boolean {
        ensureListenersRegistered()
        return try {
            if (!isBinderAlive() || Shizuku.isPreV11()) return false
            if (isPermissionGranted()) {
                ensureUserServiceBound()
                return true
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) return false
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "requestPermission failed: ${t.message}")
            false
        }
    }

    private fun transactTap(xPx: Int, yPx: Int): Boolean? {
        val binder = userServiceBinder?.takeIf { it.isBinderAlive } ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShizukuUserService.DESCRIPTOR)
            data.writeFloat(xPx.toFloat())
            data.writeFloat(yPx.toFloat())
            binder.transact(ShizukuUserService.TX_TAP, data, reply, 0)
            reply.readException()
            reply.readInt() == 1
        } catch (_: Throwable) {
            userServiceBinder = null
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun transactSwipe(x1: Int, y1: Int, x2: Int, y2: Int, dur: Int): Boolean? {
        val binder = userServiceBinder?.takeIf { it.isBinderAlive } ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShizukuUserService.DESCRIPTOR)
            data.writeFloat(x1.toFloat())
            data.writeFloat(y1.toFloat())
            data.writeFloat(x2.toFloat())
            data.writeFloat(y2.toFloat())
            data.writeInt(dur)
            binder.transact(ShizukuUserService.TX_SWIPE, data, reply, 0)
            reply.readException()
            reply.readInt() == 1
        } catch (_: Throwable) {
            userServiceBinder = null
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun transactKey(keyCode: Int): Boolean? {
        val binder = userServiceBinder?.takeIf { it.isBinderAlive } ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShizukuUserService.DESCRIPTOR)
            data.writeInt(keyCode)
            binder.transact(ShizukuUserService.TX_KEY, data, reply, 0)
            reply.readException()
            reply.readInt() == 1
        } catch (_: Throwable) {
            userServiceBinder = null
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun transactShell(command: String): ShellResult? {
        val binder = userServiceBinder?.takeIf { it.isBinderAlive } ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShizukuUserService.DESCRIPTOR)
            data.writeString(command)
            binder.transact(ShizukuUserService.TX_SHELL, data, reply, 0)
            reply.readException()
            val exitCode = reply.readInt()
            val stdout = reply.readString().orEmpty()
            if (exitCode == -3 || exitCode == -4) {
                null
            } else {
                ShellResult(exitCode, stdout, if (exitCode == 0) "" else stdout)
            }
        } catch (_: Throwable) {
            userServiceBinder = null
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun startRemoteProcess(cmd: Array<String>): Process {
        val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
        return newProcessMethod.invoke(null, cmd, null, null) as Process
    }

    private fun waitForProcessSafely(process: Process, timeoutMs: Long): Int? {
        val codeHolder = AtomicInteger(Int.MIN_VALUE)
        val waiter = Thread({
            try {
                codeHolder.set(process.waitFor())
            } catch (_: InterruptedException) {
                // timed out
            } catch (t: Throwable) {
                Log.w(TAG, "waitFor error: ${t.message}")
            }
        }, "Shizuku-Waiter")
        waiter.start()
        waiter.join(timeoutMs)
        if (waiter.isAlive) {
            try { process.destroy() } catch (_: Throwable) {}
            waiter.interrupt()
            return null
        }
        val code = codeHolder.get()
        return if (code == Int.MIN_VALUE) null else code
    }

    fun execShell(command: String, timeoutMs: Long = 10_000L): ShellResult {
        if (!isReady()) {
            userServiceBinder = null
            return ShellResult(-1, "", "Shizuku is not active or not granted permission.")
        }
        if (isUserServiceBound() && timeoutMs <= 10_000L) {
            transactShell(command)?.let { return it }
        }
        return try {
            val process = startRemoteProcess(arrayOf("sh", "-c", command))
            try { process.outputStream.close() } catch (_: Throwable) {}

            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val outThread = Thread({
                try {
                    process.inputStream.bufferedReader().use { reader ->
                        val chars = CharArray(4096)
                        var n: Int
                        while (reader.read(chars).also { n = it } != -1 && outBuf.length < 32_000) {
                            outBuf.append(chars, 0, n)
                        }
                    }
                } catch (_: Throwable) {}
            }, "Shizuku-Out")

            val errThread = Thread({
                try {
                    process.errorStream.bufferedReader().use { reader ->
                        val chars = CharArray(2048)
                        var n: Int
                        while (reader.read(chars).also { n = it } != -1 && errBuf.length < 8_000) {
                            errBuf.append(chars, 0, n)
                        }
                    }
                } catch (_: Throwable) {}
            }, "Shizuku-Err")

            outThread.start()
            errThread.start()

            val exitCode = waitForProcessSafely(process, timeoutMs)
            outThread.join(1200)
            errThread.join(1200)

            if (exitCode == null) {
                ShellResult(-2, outBuf.toString().trim(), "Command timed out after ${timeoutMs}ms")
            } else {
                ShellResult(exitCode, outBuf.toString().trim(), errBuf.toString().trim())
            }
        } catch (t: Throwable) {
            Log.e(TAG, "execShell failed: ${t.message}")
            ShellResult(-3, "", "Shizuku exec error: ${t.message}")
        }
    }

    fun captureScreenBitmap(timeoutMs: Long = 6_000L): Bitmap? {
        if (!isReady()) return null
        return try {
            val process = startRemoteProcess(arrayOf("screencap", "-p"))
            try { process.outputStream.close() } catch (_: Throwable) {}

            val baos = ByteArrayOutputStream(256 * 1024)
            val reader = Thread({
                try {
                    process.inputStream.copyTo(baos)
                } catch (_: Throwable) {}
            }, "Shizuku-Cap")
            reader.start()

            val exit = waitForProcessSafely(process, timeoutMs)
            reader.join(1500)
            if (exit == null || exit != 0) return null
            val bytes = baos.toByteArray()
            if (bytes.isEmpty()) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku screencap failed: ${t.message}")
            null
        }
    }

    fun selfTest(): ShellResult {
        ensureUserServiceBound()
        val r = execShell("id && getprop ro.product.model", 4000)
        val fastTag = if (isUserServiceBound()) " [UserService: ON]" else ""
        return r.copy(stdout = (r.stdout + fastTag).trim())
    }

    fun tap(xPx: Int, yPx: Int): Boolean {
        ensureUserServiceBound()
        return transactTap(xPx, yPx) ?: execShell("input tap $xPx $yPx", 4000).isSuccess
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): Boolean {
        ensureUserServiceBound()
        return transactSwipe(x1, y1, x2, y2, durationMs)
            ?: execShell("input swipe $x1 $y1 $x2 $y2 $durationMs", 5000).isSuccess
    }

    fun keyEvent(keyCode: Int): Boolean {
        ensureUserServiceBound()
        return transactKey(keyCode) ?: execShell("input keyevent $keyCode", 4000).isSuccess
    }

    fun inputAsciiText(text: String): Boolean {
        val escaped = text.replace("'", "'\"'\"'").replace(" ", "%s")
        return execShell("input text '$escaped'", 4000).isSuccess
    }

    fun getCurrentIme(): String = execShell("settings --user 0 get secure default_input_method", 3000).stdout.trim()

    fun setIme(imeComponent: String): Boolean {
        val safe = imeComponent.replace(Regex("[^a-zA-Z0-9._/$]"), "")
        execShell("ime enable --user 0 $safe", 3000)
        return execShell("ime set --user 0 $safe", 3000).isSuccess
    }

    fun forceStop(packageName: String): ShellResult {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        return execShell("am force-stop $safePkg", 5000)
    }

    fun wakeAndDismissKeyguard(): Boolean {
        val r1 = execShell("input keyevent 224", 3000)
        execShell("wm dismiss-keyguard", 3000)
        return r1.isSuccess
    }
}
