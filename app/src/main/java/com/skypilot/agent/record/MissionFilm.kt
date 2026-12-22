package com.skypilot.agent.record

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import com.skypilot.agent.R
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.ui.PointerMood
import com.skypilot.agent.ui.PointerPainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Films a whole session, one task after the other, from the first word to the last result: the phone's screen with the pointer, and under it what the user said,
 * what SkyPilot answered and the current step. It uses the accessibility screenshots SkyPilot already has permission for, so
 * no recording dialog appears; about three pictures a second are enough to follow every tap. Films never leave the phone.
 *
 * [isPrivate] is asked before every picture: banking and password apps, and SkyPilot's own screens, are replaced by a card.
 */
class MissionFilm(
    private val context: Context,
    val id: String,
    private val firstTitle: String,
    private val isPrivate: () -> Boolean
) {
    private data class Event(val atMs: Long, val kind: String, val text: String)

    private val startedAt = System.currentTimeMillis()
    private val events = ArrayList<Event>()
    private var job: Job? = null
    @Volatile private var title = firstTitle

    @Volatile private var finishing = false
    @Volatile private var keep = false
    @Volatile private var idleSince = 0L
    @Volatile private var ended = false
    @Volatile private var writer: Writer? = null

    /** Still running and able to take another task. */
    val open: Boolean get() = !finishing && !ended

    private val positionMs: Int get() = ((writer?.writtenUs ?: 0L) / 1000).toInt()
    @Volatile private var said = title
    @Volatile private var answered = ""
    @Volatile private var step = ""

    fun start(scope: CoroutineScope) {
        note("user", title)
        job = scope.launch(Dispatchers.Default) { film() }
    }

    /** The next task of the same session. Returns where in the film it begins. */
    fun nextTask(prompt: String): Int {
        title = prompt
        said = prompt
        answered = ""
        step = ""
        idleSince = 0L
        note("user", prompt)
        return positionMs
    }

    /** A task is over. Filming goes on for a moment and then waits, without recording, for the next one. */
    fun taskDone(outcome: String, result: String) {
        note("result", "$outcome: $result")
        keep = true
        File(Films.dir(context), "$id.json").writeText(timeline()) // so that the film can be finished later if Android ends the app now
        idleSince = System.currentTimeMillis()
    }

    fun userSaid(text: String) {
        said = text
        note("user", text)
    }

    fun skyPilotSaid(text: String) {
        answered = text
        note("skypilot", text)
    }

    fun step(label: String) {
        step = label
        note("step", label)
    }

    /** Ends the film a moment later, so that the result is still on it. A film without any finished task is thrown away. */
    fun finish() {
        finishing = true
    }

    @Synchronized
    private fun note(kind: String, text: String) {
        if (text.isNotBlank() && events.size < 2_000) events.add(Event(positionMs.toLong(), kind, text.take(400)))
    }

    private suspend fun film() {
        val dir = Films.dir(context)
        val target = File(dir, "$id.mp4")
        val part = File(dir, "$id.part")
        try {
            val writer = Writer(part).also { this.writer = it }
            var endAt = Long.MAX_VALUE
            var started = false
            while (kotlin.coroutines.coroutineContext.isActive && System.currentTimeMillis() - startedAt < MAX_LENGTH_MS) {
                if (finishing && endAt == Long.MAX_VALUE) endAt = System.currentTimeMillis() + TAIL_MS
                if (System.currentTimeMillis() > endAt) break
                val waiting = idleSince.let { if (it == 0L) 0L else System.currentTimeMillis() - it }
                if (waiting > MAX_WAIT_MS) break
                if (waiting > TAIL_MS && endAt == Long.MAX_VALUE) {
                    delay(150)
                    continue
                }
                val next = System.currentTimeMillis() + FRAME_MS
                val hidden = isPrivate()
                val service = SkyPilotAccessibilityService.instance
                val shot = if (hidden) null else service?.captureForFilm()
                val secrets = if (hidden) emptyList() else service?.lastSnapshot?.sensitiveRectsPx.orEmpty()
                // Android refuses a shot now and then because the last one was too recent: the previous picture then simply stays.
                if (hidden || shot != null || !started) writer.frame { draw(it, shot, secrets) }
                started = true
                shot?.recycle()
                delay((next - System.currentTimeMillis()).coerceAtLeast(20L))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Film stopped: ${e.message}")
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Film stopped: ${e.message}") // the encoder was taken away, for example by a video call
        } finally {
            ended = true
            writer?.close()
            if (keep && FilmFile.toMp4(part, target)) {
                File(dir, "$id.json").writeText(timeline())
                Films.prune(context)
            }
            part.delete()
        }
    }

    @Synchronized
    private fun timeline(): String = JSONObject().put("title", firstTitle).put("startedAt", startedAt)
        .put("events", JSONArray(events.map { JSONObject().put("ms", it.atMs).put("kind", it.kind).put("text", it.text) })).toString()

    // ---- picture ----

    private val font = context.resources.getFont(R.font.readex_pro)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointer = PointerPainter()

    private fun text(sizePx: Float, color: Int, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizePx
        this.color = color
        typeface = font
        fontVariationSettings = "'wght' $weight"
    }

    private val userPaint = text(25f, LIME, 600)
    private val answerPaint = text(23f, Color.WHITE, 400)
    private val stepPaint = text(20f, 0xFFA9B5B3.toInt(), 400)
    private val titlePaint = text(40f, INK, 600)

    private fun draw(canvas: Canvas, shot: Bitmap?, secrets: List<Rect>) {
        canvas.drawColor(INK)
        if (shot != null) {
            canvas.drawBitmap(shot, null, RectF(0f, 0f, WIDTH.toFloat(), SCREEN_H.toFloat()), picture)
            solid.color = Color.BLACK
            val k = WIDTH / shot.width.toFloat()
            secrets.forEach { canvas.drawRect(it.left * k, it.top * k, it.right * k, it.bottom * k, solid) }
        } else {
            solid.color = LIME
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), SCREEN_H.toFloat(), solid)
            canvas.save()
            canvas.translate(WIDTH / 2f - 130f, 260f)
            pointer.draw(canvas, 260f, PointerMood.IDLE, 0f, Color.WHITE, INK, 0xFFFF6A1A.toInt())
            canvas.restore()
            lines(canvas, title, titlePaint, 40f, 600f, 6)
        }
        var y = SCREEN_H + 14f
        y += lines(canvas, said, userPaint, 20f, y, 2) + 6f
        if (answered.isNotBlank()) y += lines(canvas, answered, answerPaint, 20f, y, 2) + 4f
        if (step.isNotBlank() && y < HEIGHT - 28f) lines(canvas, step, stepPaint, 20f, y, 1)
    }

    private fun lines(canvas: Canvas, words: String, paint: TextPaint, left: Float, top: Float, max: Int): Float {
        val layout = StaticLayout.Builder.obtain(words, 0, words.length, paint, WIDTH - (left * 2).toInt())
            .setMaxLines(max).setEllipsize(TextUtils.TruncateAt.END).build()
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    /** H.264 through the encoder's own surface into a [FilmFile]. */
    private class Writer(file: File) {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        private val surface: Surface
        private val out = DataOutputStream(BufferedOutputStream(FileOutputStream(file)))
        private val info = MediaCodec.BufferInfo()
        private var ready = false
        private var lastUs = -1L
        private var cutUs = 0L

        /** Length of the film so far. */
        @Volatile
        var writtenUs = 0L
            private set

        init {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, 3)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 4)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
        }

        fun frame(draw: (Canvas) -> Unit) {
            val canvas = surface.lockHardwareCanvas()
            try {
                draw(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            drain(waitUs = 0)
        }

        private fun drain(waitUs: Long): Boolean {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, waitUs)
                when {
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        FilmFile.begin(out, codec.outputFormat)
                        ready = true
                    }
                    i >= 0 -> {
                        val data = codec.getOutputBuffer(i)
                        if (data != null && ready && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            // The film starts at zero, and the time spent waiting for the next task is cut out.
                            val raw = info.presentationTimeUs
                            if (lastUs < 0) cutUs = raw else if (raw - lastUs > LONG_PAUSE_US) cutUs += raw - lastUs - 1_000_000L
                            lastUs = raw
                            info.presentationTimeUs = raw - cutUs
                            writtenUs = info.presentationTimeUs
                            FilmFile.sample(out, data, info)
                        }
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    }
                    else -> return false
                }
            }
        }

        fun close() {
            try {
                codec.signalEndOfInputStream()
                var rounds = 0
                while (!drain(waitUs = 50_000) && rounds++ < 40) Unit
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Film ends early: ${e.message}")
            } finally {
                codec.release()
                surface.release()
                out.close()
            }
        }
    }

    companion object {
        private const val TAG = "SkyPilotFilm"
        private const val WIDTH = 544
        private const val SCREEN_H = 1178
        private const val HEIGHT = 1344
        private const val BIT_RATE = 700_000
        private const val FRAME_MS = 350L
        private const val TAIL_MS = 2_500L
        private const val MAX_WAIT_MS = 5 * 60_000L
        private const val LONG_PAUSE_US = 4_000_000L
        private const val MAX_LENGTH_MS = 20 * 60_000L
        private const val LIME = 0xFFD9F63F.toInt()
        private const val INK = 0xFF14181A.toInt()
    }
}

/**
 * A film that is still being made. An MP4 file can only be played after it was closed properly, so a film was lost whenever
 * Android ended the app. This plain list of pictures can be turned into an MP4 at any time, up to its last complete picture.
 */
private object FilmFile {
    private const val MAGIC = 0x534B5946

    fun begin(out: DataOutputStream, format: MediaFormat) {
        out.writeInt(MAGIC)
        out.writeInt(format.getInteger(MediaFormat.KEY_WIDTH))
        out.writeInt(format.getInteger(MediaFormat.KEY_HEIGHT))
        for (key in listOf("csd-0", "csd-1")) bytes(out, format.getByteBuffer(key) ?: ByteBuffer.allocate(0))
        out.flush()
    }

    fun sample(out: DataOutputStream, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        out.writeLong(info.presentationTimeUs)
        out.writeInt(info.flags)
        data.position(info.offset).limit(info.offset + info.size)
        bytes(out, data)
        out.flush()
    }

    private fun bytes(out: DataOutputStream, data: ByteBuffer) {
        val copy = ByteArray(data.remaining()).also { data.get(it) }
        out.writeInt(copy.size)
        out.write(copy)
    }

    /** Returns true when [target] can be played. */
    fun toMp4(part: File, target: File): Boolean {
        if (!part.isFile || part.length() < 1_000) return false
        val temp = File(target.path + ".tmp")
        var samples = 0
        var muxer: MediaMuxer? = null
        try {
            DataInputStream(BufferedInputStream(FileInputStream(part))).use { input ->
                if (input.readInt() != MAGIC) return false
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, input.readInt(), input.readInt())
                for (key in listOf("csd-0", "csd-1")) format.setByteBuffer(key, ByteBuffer.wrap(block(input)))
                val out = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
                val track = out.addTrack(format)
                out.start()
                val info = MediaCodec.BufferInfo()
                try {
                    while (true) {
                        val time = input.readLong()
                        val flags = input.readInt()
                        val data = block(input)
                        info.set(0, data.size, time, flags)
                        out.writeSampleData(track, ByteBuffer.wrap(data), info)
                        samples++
                    }
                } catch (_: EOFException) {
                    // the end, or a picture that was cut off
                }
                if (samples > 1) out.stop()
            }
            return samples > 1 && temp.renameTo(target)
        } catch (e: IOException) {
            Log.w("SkyPilotFilm", "Film not usable: ${e.message}")
        } catch (e: IllegalStateException) {
            Log.w("SkyPilotFilm", "Film not usable: ${e.message}")
        } finally {
            muxer?.release()
            temp.delete()
        }
        return false
    }

    private fun block(input: DataInputStream): ByteArray {
        val size = input.readInt()
        if (size !in 0..8_000_000) throw EOFException()
        return ByteArray(size).also { input.readFully(it) }
    }
}

/** Where films are kept: private app storage, newest ones up to a fixed size. */
object Films {
    private const val MAX_BYTES = 400L * 1024 * 1024

    fun dir(context: Context): File = File(context.filesDir, "films").apply { mkdirs() }

    /** Finishes films that were being made when Android ended the app. Call before a new film starts. */
    fun recover(context: Context) {
        val dir = dir(context)
        dir.listFiles { f -> f.extension == "part" }?.forEach { part ->
            val made = FilmFile.toMp4(part, File(dir, "${part.nameWithoutExtension}.mp4"))
            Log.i("SkyPilotFilm", "Unfinished film ${part.nameWithoutExtension}: ${if (made) "saved" else "dropped"}")
            part.delete()
        }
    }

    fun of(context: Context, missionId: String): File? = File(dir(context), "$missionId.mp4").takeIf { it.isFile }

    fun delete(context: Context, missionId: String) {
        File(dir(context), "$missionId.mp4").delete()
        File(dir(context), "$missionId.json").delete()
    }

    fun deleteAll(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }

    fun prune(context: Context) {
        var total = 0L
        dir(context).listFiles { f -> f.extension == "mp4" }?.sortedByDescending { it.lastModified() }?.forEach { f ->
            total += f.length()
            if (total > MAX_BYTES) delete(context, f.nameWithoutExtension)
        }
    }
}
