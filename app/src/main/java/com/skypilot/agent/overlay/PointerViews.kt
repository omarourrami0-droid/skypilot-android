package com.skypilot.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.Settings
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import com.skypilot.agent.R
import com.skypilot.agent.ui.PointerMood
import com.skypilot.agent.ui.PointerPainter
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

private fun animationsOff(context: Context) =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** The character in windows drawn over other apps, where Compose is not available. */
internal class PointerView(context: Context, var fill: Int, var line: Int, var tail: Int) : View(context) {
    private val painter = PointerPainter()
    private var tilt = 0f
    private var turn = 0f

    var mood: PointerMood = PointerMood.IDLE
        set(value) {
            if (field == value) return
            field = value
            if (animationsOff(context)) tilt = value.tilt
            invalidate()
        }

    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            turn = it.animatedValue as Float
            tilt += (mood.tilt - tilt) * 0.16f
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animationsOff(context)) clock.start()
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        painter.draw(
            canvas, width.toFloat(), mood,
            tilt = tilt + mood.sway * sin(turn * 4f * PI.toFloat()),
            fill = fill, line = line, tailColor = tail,
            press = if (mood.clicks) PointerPainter.pressAt(turn) else 0f,
            blink = PointerPainter.blinkAt(turn)
        )
    }
}

/**
 * The cursor that works in other apps: it flies to a control, presses it with a ring, drags for swipes, and then stays there
 * until the next move, so the user always sees where SkyPilot is.
 */
internal class TravellingPointerView(context: Context) : View(context) {
    private val painter = PointerPainter()
    private val density = resources.displayMetrics.density
    private val sizePx = 62f * density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val origin = IntArray(2)
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK
        typeface = resources.getFont(R.font.readex_pro)
        fontVariationSettings = "'wght' 500"
    }
    private val glide = PathInterpolator(0.3f, 0.7f, 0.1f, 1f)

    private var x = -1f
    private var y = -1f
    private var fromX = 0f
    private var fromY = 0f
    private var toX = 0f
    private var toY = 0f
    private var arc = 0f
    private var travel = 1f
    private var press = 1f
    private var shown = 0f
    private var dragging = false
    private var animator: ValueAnimator? = null
    private var caption = ""
    private val rest: Runnable = Runnable { if (working) postDelayed(rest(), REST_MS) else fade() }

    /** While a task runs the pointer stays on screen, even when the model thinks for a while. */
    var working = false

    private fun rest() = rest

    fun tapAt(tx: Float, ty: Float, travelMs: Long) {
        caption = ""
        move(tx, ty, travelMs, drag = false)
    }

    /** Points at something and explains it without tapping. */
    fun pointAt(tx: Float, ty: Float, text: String) {
        move(tx, ty, 420L, drag = false)
        caption = text
        removeCallbacks(rest)
        postDelayed(rest, 7_000L)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        caption = ""
        x = x1
        y = y1
        move(x2, y2, 420L, drag = true)
    }

    private fun move(tx: Float, ty: Float, ms: Long, drag: Boolean) {
        removeCallbacks(rest)
        animator?.cancel()
        if (x < 0f) {
            // First appearance: come in from the nearest side edge, never out of nowhere on top of the target.
            x = if (tx < width / 2f) -sizePx else width + sizePx
            y = ty + 120f * density
        }
        fromX = x
        fromY = y
        toX = tx
        toY = ty
        dragging = drag
        arc = if (drag) 0f else (hypot(tx - fromX, ty - fromY) * 0.12f).coerceAtMost(60f * density)
        if (animationsOff(context)) {
            x = tx
            y = ty
            travel = 1f
            press = 0.5f
            shown = 1f
            invalidate()
            postDelayed(rest, REST_MS)
            return
        }
        val total = ms + PRESS_MS
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener {
                val at = (it.animatedValue as Float) * total
                travel = (at / ms).coerceAtMost(1f)
                press = ((at - ms) / PRESS_MS).coerceIn(0f, 1f)
                val p = glide.getInterpolation(travel)
                x = fromX + (toX - fromX) * p
                y = fromY + (toY - fromY) * p - arc * sin(p * PI.toFloat())
                shown = minOf(1f, shown + 0.2f)
                invalidate()
            }
            start()
        }
        postDelayed(rest, total + REST_MS)
    }

    private fun fade() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(shown, 0f).apply {
            duration = 220L
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimation() {
        removeCallbacks(rest)
        animator?.cancel()
        animator = null
        shown = 0f
        x = -1f
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (shown <= 0f) return
        // Targets are screen coordinates, but the system may start this window below the status bar or cutout.
        getLocationOnScreen(origin)
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        if (dragging && travel < 1f) {
            ring.color = ORANGE
            ring.alpha = 150
            ring.strokeWidth = 7f * density
            ring.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(fromX, fromY, x, y, ring)
        }
        if (travel >= 1f && press < 1f) {
            ring.color = ORANGE
            ring.alpha = ((1f - press) * 255).toInt()
            ring.strokeWidth = 4f * density
            canvas.drawCircle(toX, toY, (10f + 24f * press) * density, ring)
        }
        if (caption.isNotEmpty() && travel >= 1f) drawCaption(canvas)
        val layer = if (shown < 1f) canvas.saveLayerAlpha(null, (shown * 255).toInt()) else canvas.save()
        canvas.translate(x - PointerPainter.TIP_X / 200f * sizePx, y - PointerPainter.TIP_Y / 200f * sizePx)
        val squeeze = if (travel >= 1f) sin(press * PI.toFloat()) else 0f
        painter.draw(canvas, sizePx, PointerMood.ACTING, tilt = 0f, fill = LIME, line = INK, tailColor = ORANGE, press = squeeze)
        canvas.restoreToCount(layer)
    }

    /** A speech bubble below the pointer, or above it near the bottom edge, always inside the screen. */
    private fun drawCaption(canvas: Canvas) {
        ring.color = ORANGE
        ring.alpha = 255
        ring.strokeWidth = 4f * density
        canvas.drawCircle(toX, toY, 30f * density, ring)
        words.textSize = 17f * resources.displayMetrics.scaledDensity
        val screenW = resources.displayMetrics.widthPixels
        val layout = StaticLayout.Builder.obtain(caption, 0, caption.length, words, (screenW * 0.66f).toInt()).build()
        val pad = 14f * density
        val textW = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) }
        val left = (toX - textW / 2f - pad).coerceIn(12f * density, screenW - textW - 2 * pad - 12f * density)
        val below = toY + 62f * density
        val top = if (below + layout.height + 2 * pad < height) below else toY - 52f * density - layout.height - 2 * pad
        bubble.color = LIME
        canvas.drawRoundRect(left, top, left + textW + 2 * pad, top + layout.height + 2 * pad, 18f * density, 18f * density, bubble)
        canvas.save()
        val shift = if (layout.getParagraphDirection(0) == android.text.Layout.DIR_RIGHT_TO_LEFT) layout.width - textW else 0f
        canvas.translate(left + pad - shift, top + pad)
        layout.draw(canvas)
        canvas.restore()
    }

    companion object {
        private const val PRESS_MS = 300L
        private const val REST_MS = 3_500L
        private const val LIME = 0xFFD9F63F.toInt()
        private const val ORANGE = 0xFFFF6A1A.toInt()
        private val INK = Color.rgb(20, 24, 26)
    }
}
