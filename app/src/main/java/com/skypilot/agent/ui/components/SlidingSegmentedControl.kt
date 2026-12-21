package com.skypilot.agent.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skypilot.agent.ui.CockpitMotion
import com.skypilot.agent.ui.LocalCockpitColors
import com.skypilot.agent.ui.LocalReducedMotion
import com.skypilot.agent.ui.rememberCockpitHaptics
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One segment of a [SlidingSegmentedControl]. [icon] is an optional 14dp leading glyph (e.g. fingerprint). */
@Immutable
data class SegmentItem(
    val label: String,
    val icon: ImageVector? = null,
    val iconDescription: String? = null
)

private val TrackInset = 4.dp
private val TrackShape = RoundedCornerShape(16.dp)

// Concentric with the track: outer radius 16 minus the 4dp inset.
private val ThumbShape = RoundedCornerShape(12.dp)

/**
 * Connected segmented control with a spring-sliding thumb.
 *
 * One physical-pixel value (`thumbLeftPx`) drives both the thumb (`absoluteOffset`) and the clip of the
 * selected-colour label layer, so thumb and colour change stay pixel-aligned in LTR and RTL. The thumb
 * position is read only in layout/draw, so sliding never recomposes the labels.
 *
 * Supports 1:1 horizontal drag with snap on release. Selection is owned by the caller: if the caller
 * declines a change (e.g. pending biometric), the thumb returns to [selectedIndex].
 */
@Composable
fun SlidingSegmentedControl(
    items: List<SegmentItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    thumbColor: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    selectedContentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compactWhenCrowded: Boolean = false,
    enableDrag: Boolean = true
) {
    val count = items.size
    if (count == 0) return

    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val isLight = scheme.background.luminance() > 0.5f
    val resolvedTrack = if (trackColor != Color.Unspecified) trackColor else semantic.surface2.orFallback(scheme.surfaceContainer)
    val resolvedThumb = when {
        thumbColor != Color.Unspecified -> thumbColor
        isLight -> semantic.surface1.orFallback(scheme.surface)
        else -> semantic.surface3.orFallback(scheme.surfaceContainerHighest)
    }

    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberCockpitHaptics()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val safeSelected = selectedIndex.coerceIn(0, count - 1)
    val currentSelected by rememberUpdatedState(safeSelected)
    val currentOnSelect by rememberUpdatedState(onSelect)

    val interactionSources = remember(count) { List(count) { MutableInteractionSource() } }
    var trackWidthPx by remember { mutableIntStateOf(0) }
    var settleEpoch by remember { mutableIntStateOf(0) }
    val position = remember { Animatable(safeSelected.toFloat()) }

    LaunchedEffect(safeSelected, settleEpoch, reducedMotion) {
        if (reducedMotion) {
            position.snapTo(safeSelected.toFloat())
        } else {
            position.animateTo(safeSelected.toFloat(), CockpitMotion.ThumbSpring)
        }
    }

    val insetPx = with(density) { TrackInset.toPx() }
    val segmentWidthPx = ((trackWidthPx - 2 * insetPx) / count).coerceAtLeast(0f)
    val segmentWidthDp = with(density) { segmentWidthPx.toDp() }

    // Physical left edge of the thumb; Row mirrors items in RTL, so the index maps from the right.
    fun thumbLeftPx(): Float {
        val logical = position.value
        val physicalIndex = if (rtl) (count - 1) - logical else logical
        return insetPx + physicalIndex * segmentWidthPx
    }

    val crowded = compactWhenCrowded && density.fontScale > 1.15f
    val baseStyle = MaterialTheme.typography.labelLarge
    val labelStyle = if (crowded) baseStyle.copy(fontSize = 12.sp, lineHeight = 16.sp) else baseStyle

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(TrackShape)
            .background(resolvedTrack)
            .onSizeChanged { trackWidthPx = it.width }
            .then(
                if (enableDrag && count > 1) {
                    Modifier.pointerInput(count, rtl, segmentWidthPx) {
                        if (segmentWidthPx <= 0f) return@pointerInput
                        var lastTick = -1
                        detectHorizontalDragGestures(
                            onDragStart = { lastTick = position.value.roundToInt() },
                            onDragEnd = {
                                val target = position.value.roundToInt().coerceIn(0, count - 1)
                                if (target != currentSelected) currentOnSelect(target)
                                settleEpoch++
                            },
                            onDragCancel = { settleEpoch++ },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val logicalDelta = if (rtl) -dragAmount else dragAmount
                                val next = (position.value + logicalDelta / segmentWidthPx)
                                    .coerceIn(0f, (count - 1).toFloat())
                                val tick = next.roundToInt()
                                if (tick != lastTick) {
                                    lastTick = tick
                                    haptics.segmentTick()
                                }
                                scope.launch { position.snapTo(next) }
                            }
                        )
                    }
                } else {
                    Modifier
                }
            )
    ) {
        if (segmentWidthPx > 0f) {
            Box(
                modifier = Modifier
                    // Anchor at the physical left in both directions; the offset below is physical too.
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { IntOffset(thumbLeftPx().roundToInt(), 0) }
                    .padding(vertical = TrackInset)
                    .width(segmentWidthDp)
                    .fillMaxHeight()
                    .shadow(
                        elevation = if (isLight && resolvedThumb.alpha >= 0.99f) 1.dp else 0.dp,
                        shape = ThumbShape,
                        clip = false
                    )
                    .background(resolvedThumb, ThumbShape)
            )
        }

        // Base layer: interactive, unselected colour, carries all semantics.
        SegmentLabelsRow(
            items = items,
            color = contentColor,
            style = labelStyle,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = TrackInset)
                .selectableGroup(),
            itemModifier = { index ->
                Modifier.selectable(
                    selected = index == safeSelected,
                    role = Role.Tab,
                    interactionSource = interactionSources[index],
                    indication = null,
                    onClick = {
                        if (index != currentSelected) {
                            haptics.segmentTick()
                            currentOnSelect(index)
                            settleEpoch++
                        }
                    }
                )
            }
        )

        // Selected-colour duplicate, clipped to the thumb in the draw phase only (no colour crossfade).
        SegmentLabelsRow(
            items = items,
            color = selectedContentColor,
            style = labelStyle,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = TrackInset)
                .clearAndSetSemantics { }
                .drawWithContent {
                    // drawWithContent is applied after the horizontal padding, so shift back by the inset.
                    val left = thumbLeftPx() - insetPx
                    clipRect(left = left, top = 0f, right = left + segmentWidthPx, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
            itemModifier = { Modifier }
        )
    }
}

@Composable
private fun SegmentLabelsRow(
    items: List<SegmentItem>,
    color: Color,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier,
    itemModifier: (Int) -> Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { index, item ->
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(itemModifier(index))
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.icon != null) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.iconDescription,
                        tint = color,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = item.label,
                    style = style,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal fun Color.orFallback(fallback: Color): Color = if (this != Color.Unspecified) this else fallback
