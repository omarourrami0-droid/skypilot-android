package com.skypilot.agent.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Studio-grade bidirectional PCM audio engine:
 * - Capture: 16 kHz, 16-bit LE, mono PCM (100 ms / 3200-byte frames) with hardware AEC/NS/AGC
 * - Playback: 24 kHz, 16-bit LE, mono PCM with smart idle pause/resume to eliminate Samsung AudioTrack underruns
 * - Transient ducking AudioFocus with call-interruption pause/resume and BT/headset/speaker routing
 */
class LiveAudioEngine(
    private val context: Context,
    private val turnTakingMode: Boolean,
    private val sendZeroWhenGated: Boolean,
    private val onAudioCaptured: (ByteArray) -> Unit,
    private val onLevelsUpdated: (inputLevel: Float, outputLevel: Float) -> Unit,
    private val onCallInterruptionChanged: (paused: Boolean) -> Unit = {},
    private val onPlaybackIdle: () -> Unit = {}
) {

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val callPausedState = AtomicBoolean(false)
    private val lastOutputPlayedAt = AtomicLong(0L)
    private val trackPlaying = AtomicBoolean(false)

    @Volatile
    private var focusPaused = false

    @Volatile
    private var headsetConnected = false

    @Volatile
    private var latestInputLevel = 0f

    @Volatile
    private var latestOutputLevel = 0f

    private val playQueue = LinkedBlockingQueue<ByteArray>(64)

    private var recordThread: Thread? = null
    private var playThread: Thread? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var modeChangedListener: Any? = null

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private val callPauseLock = Any()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            // Permanent loss means media started playing, often because the user asked us to. It is never followed by a
            // GAIN, so pausing here would leave the microphone deaf. Phone calls are detected through the audio mode.
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusPaused = false
                evaluateCallPause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusPaused = true
                evaluateCallPause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Explicitly ignore transient ducking (e.g., navigation voice prompts)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusPaused = false
                evaluateCallPause()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.getAndSet(true)) return true

        focusPaused = false
        callPausedState.set(false)
        latestInputLevel = 0f
        latestOutputLevel = 0f

        val recMinBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 2)

        val source = if (turnTakingMode) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        } else {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        }

        val rec = try {
            AudioRecord(
                source,
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recMinBuf
            )
        } catch (t: Throwable) {
            Log.e(TAG, "AudioRecord init failed: ${t.message}")
            running.set(false)
            return false
        }

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized")
            rec.release()
            running.set(false)
            return false
        }

        val sessionId = rec.audioSessionId
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AudioFx attach warning: ${t.message}")
        }

        val playMinBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        // Larger buffer on turn-based models prevents underrun glitches; leaner on Duplex for fast barge-in
        val desiredPlayBuf = if (sendZeroWhenGated) 14_400 else 24_000
        val targetPlayBuf = maxOf(playMinBuf * 2, desiredPlayBuf)

        val usage = if (turnTakingMode) {
            AudioAttributes.USAGE_ASSISTANT
        } else {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(targetPlayBuf)
                .build()
        } catch (t: Throwable) {
            Log.e(TAG, "AudioTrack init failed: ${t.message}")
            releaseAudioEffects()
            try { rec.release() } catch (_: Throwable) {}
            running.set(false)
            return false
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            Log.e(TAG, "AudioTrack not initialized")
            try { track.release() } catch (_: Throwable) {}
            releaseAudioEffects()
            try { rec.release() } catch (_: Throwable) {}
            running.set(false)
            return false
        }

        // Request transient ducking focus + register device/call listeners
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener, Handler(Looper.getMainLooper()))
                .build()
            am.requestAudioFocus(req)
            audioManager = am
            focusRequest = req

            val devCb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    updateAudioRouting(am)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    updateAudioRouting(am)
                }
            }
            am.registerAudioDeviceCallback(devCb, Handler(Looper.getMainLooper()))
            deviceCallback = devCb
            updateAudioRouting(am)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val modeCb = AudioManager.OnModeChangedListener { _ ->
                    evaluateCallPause()
                }
                am.addOnModeChangedListener(context.mainExecutor, modeCb)
                modeChangedListener = modeCb
            }

            evaluateCallPause()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioManager setup skipped: ${t.message}")
        }

        audioRecord = rec
        audioTrack = track
        trackPlaying.set(false)

        rec.startRecording()

        recordThread = Thread(::captureLoop, "SkyPilot-AudioIn").apply { start() }
        playThread = Thread(::playbackLoop, "SkyPilot-AudioOut").apply { start() }
        return true
    }

    private fun evaluateCallPause() {
        val am = audioManager
        // Explicitly ignore MODE_IN_COMMUNICATION which our own USAGE_VOICE_COMMUNICATION may trigger
        val inCellularCall = am?.mode == AudioManager.MODE_IN_CALL
        val shouldPause = focusPaused || inCellularCall
        val changed = synchronized(callPauseLock) {
            val prev = callPausedState.get()
            if (prev != shouldPause) {
                callPausedState.set(shouldPause)
                true
            } else {
                false
            }
        }
        if (changed) {
            if (shouldPause) {
                flushPlayback()
                latestInputLevel = 0f
                latestOutputLevel = 0f
                onLevelsUpdated(0f, 0f)
            }
            try {
                onCallInterruptionChanged(shouldPause)
            } catch (t: Throwable) {
                Log.w(TAG, "onCallInterruptionChanged error: ${t.message}")
            }
        }
    }

    private fun isHeadsetOutputDevice(device: AudioDeviceInfo): Boolean {
        val t = device.type
        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            t == AudioDeviceInfo.TYPE_USB_HEADSET
        ) {
            return true
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET
    }

    @Suppress("DEPRECATION")
    private fun updateAudioRouting(am: AudioManager) {
        try {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val hasHeadset = outputs.any(::isHeadsetOutputDevice)
            headsetConnected = hasHeadset

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDevices = am.availableCommunicationDevices
                val preferredHeadset = if (hasHeadset) {
                    val priorityTypes = listOf(
                        AudioDeviceInfo.TYPE_BLE_HEADSET,
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                        AudioDeviceInfo.TYPE_USB_HEADSET,
                        AudioDeviceInfo.TYPE_WIRED_HEADSET,
                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    )
                    priorityTypes.firstNotNullOfOrNull { type ->
                        commDevices.firstOrNull { it.type == type }
                    }
                } else null

                when {
                    preferredHeadset != null -> {
                        am.setCommunicationDevice(preferredHeadset)
                    }
                    !turnTakingMode -> {
                        // Ensure USAGE_VOICE_COMMUNICATION never defaults silently to the earpiece
                        val speaker = commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        if (speaker != null) {
                            am.setCommunicationDevice(speaker)
                        }
                    }
                    else -> {
                        am.clearCommunicationDevice()
                    }
                }
            } else {
                am.isSpeakerphoneOn = !hasHeadset && !turnTakingMode
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Audio routing update warning: ${t.message}")
        }
    }

    private fun captureLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val buf = ByteArray(CAPTURE_CHUNK_BYTES)
        val silence = ByteArray(CAPTURE_CHUNK_BYTES)
        var deadObjectErrors = 0
        var modePollTick = 0

        while (running.get()) {
            val rec = audioRecord ?: break

            if (++modePollTick >= 3) {
                modePollTick = 0
                evaluateCallPause()
            }

            var offset = 0
            var readFailed = false
            while (offset < buf.size && running.get()) {
                val n = rec.read(buf, offset, buf.size - offset)
                if (n <= 0) {
                    if (n == AudioRecord.ERROR_DEAD_OBJECT) {
                        deadObjectErrors++
                        Log.w(TAG, "AudioRecord ERROR_DEAD_OBJECT ($deadObjectErrors)")
                    } else {
                        Log.w(TAG, "AudioRecord read returned $n")
                    }
                    readFailed = true
                    break
                }
                deadObjectErrors = 0
                offset += n
            }

            if (readFailed) {
                if (deadObjectErrors >= 5) {
                    Log.e(TAG, "Too many AudioRecord ERROR_DEAD_OBJECT failures; stopping captureLoop")
                    break
                }
                try {
                    Thread.sleep(40L)
                } catch (_: InterruptedException) {
                    break
                }
                if (offset <= 0 || !running.get()) continue
            }

            if (offset <= 0 || !running.get()) continue

            val paused = callPausedState.get()
            if (paused) {
                latestInputLevel = 0f
                onLevelsUpdated(0f, latestOutputLevel)
                continue
            }

            val modelSpeakingRecently = (System.currentTimeMillis() - lastOutputPlayedAt.get()) < ECHO_GATE_TAIL_MS
            // Bypass speakerphone echo-gating when a Bluetooth or wired headset is active
            val echoGated = turnTakingMode && !headsetConnected && modelSpeakingRecently
            val gated = muted.get() || echoGated

            if (gated) {
                latestInputLevel = 0f
                onLevelsUpdated(0f, latestOutputLevel)
                if (sendZeroWhenGated) {
                    onAudioCaptured(silence)
                }
            } else {
                val chunk = if (offset == buf.size) buf.copyOf() else buf.copyOf(offset)
                val rms = computeRmsNormalized(chunk)
                latestInputLevel = rms
                onLevelsUpdated(rms, latestOutputLevel)
                onAudioCaptured(chunk)
            }
        }
    }

    private fun playbackLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var idlePolls = 0

        while (running.get()) {
            val chunk = try {
                playQueue.poll(150, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            }

            val track = audioTrack ?: break

            if (chunk == null) {
                idlePolls++
                if (!isModelSpeaking() && latestOutputLevel != 0f) {
                    latestOutputLevel = 0f
                    onLevelsUpdated(latestInputLevel, 0f)
                }
                // Pause AudioTrack after ~450ms of silence to completely eliminate AudioTrack underrun logs & pops
                if (idlePolls >= 3 && trackPlaying.compareAndSet(true, false)) {
                    try {
                        track.pause()
                        track.flush()
                    } catch (_: Throwable) {}
                    latestOutputLevel = 0f
                    onLevelsUpdated(latestInputLevel, 0f)
                    try {
                        onPlaybackIdle()
                    } catch (t: Throwable) {
                        Log.w(TAG, "onPlaybackIdle error: ${t.message}")
                    }
                }
                continue
            }

            if (callPausedState.get()) {
                continue
            }

            idlePolls = 0
            if (trackPlaying.compareAndSet(false, true)) {
                try {
                    track.play()
                } catch (_: Throwable) {}
            }

            lastOutputPlayedAt.set(System.currentTimeMillis())
            val outRms = computeRmsNormalized(chunk)
            latestOutputLevel = outRms
            onLevelsUpdated(latestInputLevel, outRms)
            try {
                track.write(chunk, 0, chunk.size)
            } catch (t: Throwable) {
                Log.w(TAG, "AudioTrack write error: ${t.message}")
            }
        }
    }

    fun enqueuePlayback(pcm24kBytes: ByteArray) {
        if (!running.get() || callPausedState.get() || pcm24kBytes.isEmpty()) return
        if (!playQueue.offer(pcm24kBytes)) {
            playQueue.poll()
            playQueue.offer(pcm24kBytes)
        }
    }

    fun flushPlayback() {
        playQueue.clear()
        trackPlaying.set(false)
        latestOutputLevel = 0f
        onLevelsUpdated(latestInputLevel, 0f)
        try {
            audioTrack?.let { t ->
                t.pause()
                t.flush()
            }
        } catch (_: Throwable) {}
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    fun isModelSpeaking(): Boolean =
        playQueue.isNotEmpty() || (System.currentTimeMillis() - lastOutputPlayedAt.get()) < ECHO_GATE_TAIL_MS

    @Suppress("DEPRECATION")
    fun stop() {
        if (!running.getAndSet(false)) return
        playQueue.clear()
        trackPlaying.set(false)
        latestInputLevel = 0f
        latestOutputLevel = 0f

        val recThread = recordThread
        val plyThread = playThread
        recordThread = null
        playThread = null

        try { recThread?.interrupt() } catch (_: Throwable) {}
        try { plyThread?.interrupt() } catch (_: Throwable) {}
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioTrack?.pause() } catch (_: Throwable) {}
        try { audioTrack?.stop() } catch (_: Throwable) {}

        try { recThread?.join(300L) } catch (_: Throwable) {}
        try { plyThread?.join(300L) } catch (_: Throwable) {}

        try { audioRecord?.release() } catch (_: Throwable) {}
        releaseAudioEffects()
        try { audioTrack?.release() } catch (_: Throwable) {}

        val am = audioManager
        if (am != null) {
            try {
                deviceCallback?.let { am.unregisterAudioDeviceCallback(it) }
            } catch (_: Throwable) {}
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    (modeChangedListener as? AudioManager.OnModeChangedListener)?.let {
                        am.removeOnModeChangedListener(it)
                    }
                } catch (_: Throwable) {}
                try {
                    am.clearCommunicationDevice()
                } catch (_: Throwable) {}
            } else {
                try {
                    am.isSpeakerphoneOn = false
                } catch (_: Throwable) {}
            }
            try {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } catch (_: Throwable) {}
        }

        audioRecord = null
        audioTrack = null
        audioManager = null
        focusRequest = null
        deviceCallback = null
        modeChangedListener = null
        aec = null
        ns = null
        agc = null
    }

    private fun releaseAudioEffects() {
        try { aec?.release() } catch (_: Throwable) {}
        try { ns?.release() } catch (_: Throwable) {}
        try { agc?.release() } catch (_: Throwable) {}
        aec = null
        ns = null
        agc = null
    }

    private fun computeRmsNormalized(pcm16Le: ByteArray): Float {
        if (pcm16Le.size < 2) return 0f
        var sumSq = 0.0
        val samples = pcm16Le.size / 2
        var i = 0
        while (i + 1 < pcm16Le.size) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSq += (sample * sample).toDouble()
            i += 2
        }
        val rms = sqrt(sumSq / samples)
        return (rms / 6500.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val TAG = "LiveAudioEngine"
        private const val INPUT_SAMPLE_RATE = 16_000
        private const val OUTPUT_SAMPLE_RATE = 24_000
        private const val CAPTURE_CHUNK_BYTES = 3200
        private const val ECHO_GATE_TAIL_MS = 400L
    }
}
