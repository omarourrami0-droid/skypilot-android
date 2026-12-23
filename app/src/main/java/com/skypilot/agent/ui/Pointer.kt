package com.skypilot.agent.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import com.skypilot.agent.live.AgentPhase
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/** What the pointer's face and body do. [tilt] in degrees, [sway] how far it rocks around it, [clicks] = it keeps tapping. */
enum class PointerMood(val tilt: Float, val sway: Float = 0f, val clicks: Boolean = false) {
    IDLE(0f, 2f),
    LISTENING(8f, 3f),
    THINKING(-10f, 7f),
    ACTING(-6f, 0f, clicks = true),
    SPEAKING(4f, 5f),

    /** Waits for the user: still, wide-eyed. */
    WAITING(0f),
    HAPPY(10f, 5f),

    /** The user has the phone, or nothing to do. */
    RESTING(22f),
    TROUBLE(24f);

    companion object {
        fun of(phase: AgentPhase): PointerMood = when (phase) {
            AgentPhase.IDLE -> IDLE
            AgentPhase.CONNECTING, AgentPhase.RECONNECTING, AgentPhase.THINKING -> THINKING
            AgentPhase.LISTENING -> LISTENING
            AgentPhase.ACTING -> ACTING
            AgentPhase.SPEAKING -> SPEAKING
            AgentPhase.ERROR -> TROUBLE
        }
    }
}

/**
 * SkyPilot's character: a living mouse pointer with eyes and an orange tail. The same drawing is the app icon, the figure on
 * every screen, and the cursor that travels over other apps. Drawn in a 200 x 200 box; its tip is at [TIP_X], [TIP_Y].
 */
class PointerPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val body = Path().apply {
        moveTo(50f, 26f); lineTo(50f, 146f); lineTo(79f, 119f); lineTo(99f, 164f)
        lineTo(125f, 152f); lineTo(105f, 108f); lineTo(144f, 105f); close()
    }
    private val tail = Path().apply {
        moveTo(91f, 141f); lineTo(99f, 164f); lineTo(125f, 152f); lineTo(115f, 130f); close()
    }
    private val smile = Path()

    /**
     * [line] is the outline colour, or 0 for none. [press] 0..1 squeezes the body towards its tip. [blink] 1 closes the eyes.
     */
    fun draw(
        canvas: Canvas, size: Float, mood: PointerMood, tilt: Float, fill: Int, line: Int, tailColor: Int,
        press: Float = 0f, blink: Float = 0f, scale: Float = 1f
    ) {
        val save = canvas.save()
        canvas.scale(size / 200f, size / 200f)
        canvas.rotate(tilt, 92f, 92f)
        val s = scale * (1f - 0.10f * press)
        canvas.scale(s, s, if (press > 0f) TIP_X else 92f, if (press > 0f) TIP_Y else 92f)
        if (line != 0) shape(canvas, body, line, 30f)
        shape(canvas, body, fill, 14f)
        shape(canvas, tail, tailColor, 14f)
        eye(canvas, 68f, 86f, mood, blink)
        eye(canvas, 93f, 86f, mood, blink)
        canvas.restoreToCount(save)
    }

    private fun shape(canvas: Canvas, path: Path, color: Int, stroke: Float) {
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.color = color
        paint.strokeWidth = stroke
        canvas.drawPath(path, paint)
    }

    private fun eye(canvas: Canvas, x: Float, y: Float, mood: PointerMood, blink: Float) {
        paint.color = EYE
        if (mood == PointerMood.HAPPY || mood == PointerMood.RESTING || mood == PointerMood.TROUBLE) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5.5f
            smile.rewind()
            when (mood) {
                PointerMood.HAPPY -> { smile.moveTo(x - 8f, y + 4f); smile.quadTo(x, y - 10f, x + 8f, y + 4f) }
                PointerMood.RESTING -> { smile.moveTo(x - 8f, y - 2f); smile.quadTo(x, y + 8f, x + 8f, y - 2f) }
                else -> { smile.moveTo(x - 7f, y); smile.lineTo(x + 7f, y) }
            }
            canvas.drawPath(smile, paint)
            return
        }
        paint.style = Paint.Style.FILL
        val wide = mood == PointerMood.WAITING || mood == PointerMood.LISTENING
        val w = if (wide) 7f else 6f
        val open = (1f - blink).coerceAtLeast(0.12f)
        val h = (if (wide) 12f else if (mood == PointerMood.ACTING) 7f else 10f) * open
        val cy = if (mood == PointerMood.THINKING) y - 5f else if (mood == PointerMood.ACTING) y + 2f else y
        canvas.drawRoundRect(x - w, cy - h, x + w, cy + h, w, w.coerceAtMost(h), paint)
    }

    companion object {
        const val TIP_X = 46f
        const val TIP_Y = 20f
        private const val EYE = 0xFF14181A.toInt()

        /** Eyes stay open for most of a cycle and close briefly; [turn] runs 0..1. */
        fun blinkAt(turn: Float): Float {
            val d = kotlin.math.abs(turn - 0.94f)
            return max(0f, 1f - d / 0.035f)
        }

        /** Two quick taps per cycle, for a pointer that is shown working in one place. */
        fun pressAt(turn: Float): Float = max(0f, sin(turn * 4f * PI.toFloat() * 2f)).let { if (turn % 0.5f < 0.25f) it else 0f }
    }
}

/** The character inside the app. [level] (0..1) makes it bounce with the voice. */
@Composable
fun Pointer(
    mood: PointerMood,
    size: Dp,
    modifier: Modifier = Modifier,
    fill: Color = Color(SkyPilotPalette.Light.go),
    line: Color = Color(SkyPilotPalette.Light.text),
    tail: Color = Color(SkyPilotPalette.Light.hold),
    level: () -> Float = { 0f }
) {
    val still = LocalReducedMotion.current
    val tilt by animateFloatAsState(mood.tilt, if (still) snap() else spring(dampingRatio = 0.55f, stiffness = 190f), label = "pointerTilt")
    val sway by animateFloatAsState(if (still) 0f else mood.sway, tween(300), label = "pointerSway")
    val turn = if (still) null else rememberInfiniteTransition(label = "pointer").animateFloat(
        0f, 1f, infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart), label = "pointerTurn"
    )
    val painter = remember { PointerPainter() }
    Box(
        modifier.size(size).drawBehind {
            val t = turn?.value ?: 0f
            drawIntoCanvas {
                painter.draw(
                    it.nativeCanvas, this.size.width, mood,
                    tilt = tilt + sway * sin(t * 4f * PI.toFloat()),
                    fill = fill.toArgb(),
                    line = if (line.alpha == 0f) 0 else line.toArgb(),
                    tailColor = tail.toArgb(),
                    press = if (mood.clicks && !still) PointerPainter.pressAt(t) else 0f,
                    blink = if (still) 0f else PointerPainter.blinkAt(t),
                    scale = 1f + level().coerceIn(0f, 1f) * 0.12f
                )
            }
        }
    )
}
