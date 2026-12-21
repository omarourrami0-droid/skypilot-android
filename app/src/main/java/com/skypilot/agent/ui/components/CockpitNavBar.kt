package com.skypilot.agent.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.skypilot.agent.ui.CockpitMotion
import com.skypilot.agent.ui.LocalCockpitColors
import com.skypilot.agent.ui.LocalReducedMotion
import com.skypilot.agent.ui.rememberCockpitHaptics
import kotlin.math.roundToInt

/** One destination of [CockpitNavBar] / [CockpitNavRail]. [badgeCount] > 0 shows a numeric badge. */
@Immutable
data class NavDestinationItem(
    val label: String,
    val icon: ImageVector,
    val badgeCount: Int = 0
)

private val IndicatorWidth = 56.dp
private val IndicatorHeight = 32.dp
private val IndicatorShape = RoundedCornerShape(16.dp)

/**
 * Bottom navigation for compact widths: 64dp tall on surface-1 plus the navigation-bar inset, no top border.
 * A single physical-pixel position drives the 56x32 indicator pill, which springs between items.
 */
@Composable
fun CockpitNavBar(
    items: List<NavDestinationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val count = items.size
    if (count == 0) return
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val container = semantic.dock.orFallback(scheme.surfaceContainerLow)
    val indicatorColor = scheme.primary.copy(alpha = 0.16f)
    val reducedMotion = LocalReducedMotion.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val haptics = rememberCockpitHaptics()

    val safeSelected = selectedIndex.coerceIn(0, count - 1)
    var widthPx by remember { mutableIntStateOf(0) }
    val position = remember { Animatable(safeSelected.toFloat()) }
    LaunchedEffect(safeSelected, reducedMotion) {
        if (reducedMotion) position.snapTo(safeSelected.toFloat())
        else position.animateTo(safeSelected.toFloat(), CockpitMotion.ThumbSpring)
    }
    val interactionSources = remember(count) { List(count) { MutableInteractionSource() } }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(container)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .height(64.dp)
            .onSizeChanged { widthPx = it.width }
    ) {
        if (widthPx > 0) {
            val itemWidthPx = widthPx.toFloat() / count
            val indicatorWidthPx = with(density) { IndicatorWidth.toPx() }
            val topPx = with(density) { 8.dp.roundToPx() }
            Box(
                modifier = Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset {
                        val logical = position.value
                        val physicalIndex = if (rtl) (count - 1) - logical else logical
                        val left = physicalIndex * itemWidthPx + (itemWidthPx - indicatorWidthPx) / 2f
                        IntOffset(left.roundToInt(), topPx)
                    }
                    .size(IndicatorWidth, IndicatorHeight)
                    .background(indicatorColor, IndicatorShape)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item ->
                val selected = index == safeSelected
                val tint by animateColorAsState(
                    targetValue = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                    animationSpec = tween(if (reducedMotion) 0 else CockpitMotion.ShortTransitionMs, easing = CockpitMotion.EaseOut),
                    label = "navTint$index"
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            interactionSource = interactionSources[index],
                            indication = null,
                            onClick = {
                                if (!selected) {
                                    haptics.segmentTick()
                                    onSelect(index)
                                }
                            }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top
                ) {
                    Spacer(Modifier.height(12.dp))
                    NavIcon(item = item, tint = tint)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Navigation rail for widths >= 600dp, same visual language: surface-1, sliding 56x32 pill, no border.
 */
@Composable
fun CockpitNavRail(
    items: List<NavDestinationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val count = items.size
    if (count == 0) return
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val container = semantic.dock.orFallback(scheme.surfaceContainerLow)
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberCockpitHaptics()
    val density = LocalDensity.current
    val itemHeight = 72.dp
    val safeSelected = selectedIndex.coerceIn(0, count - 1)
    val position = remember { Animatable(safeSelected.toFloat()) }
    LaunchedEffect(safeSelected, reducedMotion) {
        if (reducedMotion) position.snapTo(safeSelected.toFloat())
        else position.animateTo(safeSelected.toFloat(), CockpitMotion.ThumbSpring)
    }
    val interactionSources = remember(count) { List(count) { MutableInteractionSource() } }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(88.dp)
            .background(container)
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .padding(top = 16.dp)
    ) {
        val itemHeightPx = with(density) { itemHeight.toPx() }
        val leftPx = with(density) { ((88.dp - IndicatorWidth) / 2).roundToPx() }
        val topInsetPx = with(density) { 8.dp.toPx() }
        Box(
            modifier = Modifier
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { IntOffset(leftPx, (position.value * itemHeightPx + topInsetPx).roundToInt()) }
                .size(IndicatorWidth, IndicatorHeight)
                .background(scheme.primary.copy(alpha = 0.16f), IndicatorShape)
        )
        Column(modifier = Modifier.selectableGroup()) {
            items.forEachIndexed { index, item ->
                val selected = index == safeSelected
                val tint = if (selected) scheme.onSurface else scheme.onSurfaceVariant
                Column(
                    modifier = Modifier
                        .width(88.dp)
                        .height(itemHeight)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            interactionSource = interactionSources[index],
                            indication = null,
                            onClick = {
                                if (!selected) {
                                    haptics.segmentTick()
                                    onSelect(index)
                                }
                            }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(12.dp))
                    NavIcon(item = item, tint = tint)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun NavIcon(item: NavDestinationItem, tint: Color) {
    // The label beside the icon already names the destination; the icon itself stays silent for TalkBack.
    if (item.badgeCount > 0) {
        BadgedBox(badge = { Badge { Text(item.badgeCount.toString()) } }) {
            Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
    } else {
        Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
    }
}
