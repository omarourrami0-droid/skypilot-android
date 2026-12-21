package com.skypilot.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.skypilot.agent.ui.components.orFallback
import kotlin.math.hypot

/**
 * Interactive 3x3 Android Pattern Lock Pad (dots numbered 1..9 left-to-right, top-to-bottom).
 * Emits hyphen-delimited dot sequences (e.g., "1-2-5-8-9") for local StrongBox/TEE encryption.
 */
@Composable
fun PatternLockPad(
    dots: List<Int>,
    onDotsChanged: (List<Int>) -> Unit,
    clearLabel: String,
    hintLabel: String,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val haptics = rememberCockpitHaptics()
    var padSize by remember { mutableStateOf(IntSize.Zero) }
    var dragFinger by remember { mutableStateOf<Offset?>(null) }

    fun dotCenter(dotIndex: Int, size: IntSize): Offset {
        val zero = dotIndex - 1
        val col = zero % 3
        val row = zero / 3
        val w = size.width.toFloat().coerceAtLeast(1f)
        val h = size.height.toFloat().coerceAtLeast(1f)
        return Offset(
            x = w * (1f / 6f + col / 3f),
            y = h * (1f / 6f + row / 3f)
        )
    }

    fun hitTestDot(pos: Offset, size: IntSize): Int? {
        val hitRadius = (minOf(size.width, size.height) / 6f) * 0.72f
        for (dot in 1..9) {
            val c = dotCenter(dot, size)
            if (hypot((pos.x - c.x).toDouble(), (pos.y - c.y).toDouble()) <= hitRadius) {
                return dot
            }
        }
        return null
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 220.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(semantic.surface2.orFallback(scheme.surfaceContainer))
                .onSizeChanged { padSize = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val first = hitTestDot(start, padSize)
                            if (first != null) {
                                haptics.segmentTick()
                                onDotsChanged(listOf(first))
                            } else {
                                onDotsChanged(emptyList())
                            }
                            dragFinger = start
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val pos = change.position
                            dragFinger = pos
                            val hit = hitTestDot(pos, padSize)
                            if (hit != null && hit !in dots) {
                                haptics.segmentTick()
                                onDotsChanged(dots + hit)
                            }
                        },
                        onDragEnd = { dragFinger = null },
                        onDragCancel = { dragFinger = null }
                    )
                }
                .padding(8.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val sz = IntSize(size.width.toInt(), size.height.toInt())
                // Draw connecting lines
                if (dots.size >= 2) {
                    for (i in 0 until dots.lastIndex) {
                        drawLine(
                            color = scheme.primary.copy(alpha = 0.85f),
                            start = dotCenter(dots[i], sz),
                            end = dotCenter(dots[i + 1], sz),
                            strokeWidth = 7f,
                            cap = StrokeCap.Round
                        )
                    }
                }
                // Trailing rubber-band line while dragging
                val finger = dragFinger
                if (finger != null && dots.isNotEmpty()) {
                    drawLine(
                        color = scheme.primary.copy(alpha = 0.45f),
                        start = dotCenter(dots.last(), sz),
                        end = finger,
                        strokeWidth = 5f,
                        cap = StrokeCap.Round
                    )
                }
                // Draw 9 grid nodes
                for (dot in 1..9) {
                    val center = dotCenter(dot, sz)
                    val active = dot in dots
                    if (active) {
                        drawCircle(
                            color = scheme.primary.copy(alpha = 0.22f),
                            radius = 22f,
                            center = center
                        )
                    }
                    drawCircle(
                        color = if (active) scheme.primary else scheme.outline.copy(alpha = 0.6f),
                        radius = if (active) 10f else 7f,
                        center = center
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (dots.isEmpty()) hintLabel else "${dots.size} dots",
                style = MaterialTheme.typography.bodySmall,
                color = if (dots.size in 1..3) scheme.error else scheme.onSurfaceVariant
            )
            if (dots.isNotEmpty()) {
                TextButton(onClick = { onDotsChanged(emptyList()) }) {
                    Text(clearLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
