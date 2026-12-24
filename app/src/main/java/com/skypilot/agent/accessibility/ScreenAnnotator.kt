package com.skypilot.agent.accessibility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Downscales screenshots for fast Live API ingestion (<= 1280px long edge),
 * automatically redacts password/OTP input rectangles for privacy before transmission,
 * optionally draws Set-of-Marks numbered bounding boxes + a 0..1000 ruler grid,
 * and creates lightweight thumbnails for Mission History cards.
 */
object ScreenAnnotator {

    private const val MAX_LONG_EDGE = 1280
    private const val JPEG_QUALITY = 74

    fun encodeFrame(
        source: Bitmap,
        snapshot: ScreenSnapshot?,
        drawSetOfMarks: Boolean,
        redactSensitiveFields: Boolean = true,
        longEdge: Int = MAX_LONG_EDGE
    ): ByteArray {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = (longEdge.toFloat() / max(srcW, srcH)).coerceAtMost(1f)
        val outW = (srcW * scale).toInt().coerceAtLeast(1)
        val outH = (srcH * scale).toInt().coerceAtLeast(1)

        val working = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(working)
        val destRect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
        canvas.drawBitmap(source, null, destRect, Paint(Paint.FILTER_BITMAP_FLAG))

        // Privacy shield: redact password/OTP boxes BEFORE sending JPEG to the model
        if (redactSensitiveFields && snapshot != null && snapshot.sensitiveRectsPx.isNotEmpty()) {
            drawPrivacyRedaction(canvas, snapshot, outW, outH)
        }

        if (drawSetOfMarks) {
            drawRulerGrid(canvas, outW, outH)
            if (snapshot != null && snapshot.elements.isNotEmpty()) {
                drawElementMarks(canvas, snapshot, outW, outH)
            }
        }

        val baos = ByteArrayOutputStream(64 * 1024)
        working.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
        working.recycle()
        return baos.toByteArray()
    }

    /**
     * Generates a compact JPEG thumbnail (max 240px wide) for Mission Cards and Black-Box timeline.
     */
    fun createThumbnailJpeg(source: Bitmap, snapshot: ScreenSnapshot? = null): ByteArray {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = (220f / srcW).coerceAtMost(1f)
        val outW = (srcW * scale).toInt().coerceAtLeast(1)
        val outH = (srcH * scale).toInt().coerceAtLeast(1)

        val thumb = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(thumb)
        canvas.drawBitmap(source, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        if (snapshot != null && snapshot.sensitiveRectsPx.isNotEmpty()) {
            drawPrivacyRedaction(canvas, snapshot, outW, outH)
        }
        val baos = ByteArrayOutputStream(12 * 1024)
        thumb.compress(Bitmap.CompressFormat.JPEG, 60, baos)
        thumb.recycle()
        return baos.toByteArray()
    }

    /**
     * Produces a full-resolution mutable copy with sensitive password/OTP rectangles masked
     * for safe sharing via Android Share Sheet (`share_screenshot`).
     */
    fun redactBitmapCopy(source: Bitmap, snapshot: ScreenSnapshot?): Bitmap {
        val copy = source.copy(Bitmap.Config.ARGB_8888, true)
        if (snapshot != null && snapshot.sensitiveRectsPx.isNotEmpty()) {
            drawPrivacyRedaction(Canvas(copy), snapshot, copy.width, copy.height)
        }
        return copy
    }

    /**
     * Part of the screen at full sharpness, for small print and icons. The parts are given in thousandths of the screen; the numbers
     * along the edges are the same coordinates tap(x, y) takes.
     */
    fun magnify(source: Bitmap, snapshot: ScreenSnapshot?, left: Int, top: Int, right: Int, bottom: Int): ByteArray {
        val safe = redactBitmapCopy(source, snapshot)
        val l = left.coerceIn(0, 990) * safe.width / 1000
        val t = top.coerceIn(0, 990) * safe.height / 1000
        val w = (right.coerceIn(left + 10, 1000) * safe.width / 1000 - l).coerceAtLeast(1)
        val h = (bottom.coerceIn(top + 10, 1000) * safe.height / 1000 - t).coerceAtLeast(1)
        val scale = (1_400f / max(w, h)).coerceAtMost(4f)
        val out = Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(safe, Rect(l, t, l + w, t + h), RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        safe.recycle()
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 0, 90); textSize = 26f; isFakeBoldText = true; setShadowLayer(4f, 0f, 0f, Color.WHITE) }
        val line = Paint().apply { color = Color.rgb(200, 0, 90); strokeWidth = 2f }
        for (i in 1..9) {
            val x = out.width * i / 10f
            val y = out.height * i / 10f
            canvas.drawLine(x, 0f, x, 10f, line)
            canvas.drawText((left + (right - left) * i / 10).toString(), x - 18f, 34f, ink)
            if (out.height > 400) {
                canvas.drawLine(0f, y, 10f, y, line)
                canvas.drawText((top + (bottom - top) * i / 10).toString(), 12f, y + 9f, ink)
            }
        }
        return ByteArrayOutputStream(96 * 1024).also { out.compress(Bitmap.CompressFormat.JPEG, 82, it); out.recycle() }.toByteArray()
    }

    private fun drawPrivacyRedaction(canvas: Canvas, snapshot: ScreenSnapshot, outW: Int, outH: Int) {
        val sx = outW.toFloat() / snapshot.screenWidth.coerceAtLeast(1)
        val sy = outH.toFloat() / snapshot.screenHeight.coerceAtLeast(1)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(59, 130, 246)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            textSize = (outW * 0.028f).coerceIn(10f, 18f)
            textAlign = Paint.Align.CENTER
        }

        for (r in snapshot.sensitiveRectsPx) {
            val rect = RectF(
                (r.left * sx - 4f).coerceAtLeast(0f),
                (r.top * sy - 4f).coerceAtLeast(0f),
                (r.right * sx + 4f).coerceAtMost(outW.toFloat()),
                (r.bottom * sy + 4f).coerceAtMost(outH.toFloat())
            )
            if (rect.width() < 8f || rect.height() < 8f) continue
            canvas.drawRoundRect(rect, 8f, 8f, fillPaint)
            canvas.drawRoundRect(rect, 8f, 8f, borderPaint)
            canvas.drawText("PROTECTED", rect.centerX(), rect.centerY() + labelPaint.textSize * 0.35f, labelPaint)
        }
    }

    private fun drawRulerGrid(canvas: Canvas, w: Int, h: Int) {
        val gridPaint = Paint().apply {
            color = Color.argb(65, 56, 189, 248)
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        val tickText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 186, 230, 253)
            textSize = 18f
            isFakeBoldText = true
        }

        for (step in listOf(250, 500, 750)) {
            val x = w * (step / 1000f)
            val y = h * (step / 1000f)
            canvas.drawLine(x, 0f, x, h.toFloat(), gridPaint)
            canvas.drawLine(0f, y, w.toFloat(), y, gridPaint)
            canvas.drawText("$step", x + 3f, 20f, tickText)
            canvas.drawText("$step", 4f, y - 4f, tickText)
        }
    }

    private fun drawElementMarks(canvas: Canvas, snapshot: ScreenSnapshot, outW: Int, outH: Int) {
        val denseScreen = snapshot.elements.size > 40
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (denseScreen) 1.4f else 2f
        }
        val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val badgeTextSize = if (denseScreen) 13f else 17f
        val badgeHeight = if (denseScreen) 15f else 20f
        val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = badgeTextSize
            isFakeBoldText = true
        }

        for (el in snapshot.elements) {
            val l = (el.normLeft / 1000f) * outW
            val t = (el.normTop / 1000f) * outH
            val r = (el.normRight / 1000f) * outW
            val b = (el.normBottom / 1000f) * outH
            val boxW = r - l
            val boxH = b - t
            if (boxW < 6f || boxH < 6f) continue

            val isInteractive = el.clickable || el.editable
            val isCompactSemanticTile = !isInteractive &&
                (el.text.isNotBlank() || el.contentDesc.isNotBlank()) &&
                boxW >= 18f && boxH >= 18f &&
                boxW <= outW * 0.65f && boxH <= outH * 0.28f

            if (!isInteractive && !isCompactSemanticTile) continue

            val accent = when {
                el.editable -> Color.rgb(16, 185, 129)         // emerald for text inputs
                el.clickable -> Color.rgb(244, 63, 94)         // rose for clickable controls
                else -> Color.argb(215, 245, 158, 11)          // amber for semantic tiles / board squares
            }
            boxPaint.color = accent
            badgeBg.color = accent

            canvas.drawRect(l, t, r, b, boxPaint)

            val tag = el.id.toString()
            val textW = badgeText.measureText(tag)
            val padX = if (denseScreen) 3f else 4f
            val bx = l.coerceIn(0f, (outW - textW - padX * 2f).coerceAtLeast(0f))
            // On dense grids (e.g. 64-square Chessboard), keep badge tucked cleanly inside top-left of tile
            val rawBy = if (denseScreen && boxH >= badgeHeight + 6f) t + 1f else t - badgeHeight
            val by = rawBy.coerceIn(0f, (outH - badgeHeight - 1f).coerceAtLeast(0f))
            val rect = RectF(bx, by, bx + textW + padX * 2f, by + badgeHeight)
            canvas.drawRoundRect(rect, 3.5f, 3.5f, badgeBg)
            canvas.drawText(tag, bx + padX, by + badgeHeight - (if (denseScreen) 3f else 5f), badgeText)
        }
    }
}
