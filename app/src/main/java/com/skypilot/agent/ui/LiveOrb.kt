package com.skypilot.agent.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.AgentPhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val VuSegments = 48

/**
 * SkyPilot Flight Deck orb.
 *
 * - The sculpted AGSL sphere renders even while idle (frozen at t = 0, energy = 0). Idle reads no frame
 *   clock and no audio, so nothing invalidates its draw: zero idle frames.
 * - Live: a 48-segment ring lights with the real level (input while listening, output while speaking),
 *   a comet arc orbits while thinking (1.6s per turn), four runway brackets lock on while acting, and
 *   error shows a still anti-collision bezel.
 * - Audio and the frame clock are read only in the draw phase, so 20Hz levels never recompose callers.
 * - API < 33 falls back to cached radial gradients with the same light model (no per-frame allocation).
 */
@Composable
fun LiveOrb(
    phase: AgentPhase,
    isRunning: Boolean,
    audioEnergyProvider: () -> Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    orbSize: Dp = 232.dp,
    inputLevelProvider: (() -> Float)? = null,
    outputLevelProvider: (() -> Float)? = null
) {
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberCockpitHaptics()
    val scheme = MaterialTheme.colorScheme
    val semantic = LocalCockpitColors.current
    val str = LocalStrings.current
    val interactionSource = remember { MutableInteractionSource() }

    val skyDeep = if (semantic.orbDeep != Color.Unspecified) semantic.orbDeep else lerp(scheme.primary, Color.Black, 0.6f)
    val skyLight = if (semantic.orbLight != Color.Unspecified) semantic.orbLight else lerp(scheme.primary, Color.White, 0.7f)

    val targetCore = when (phase) {
        AgentPhase.IDLE, AgentPhase.LISTENING -> scheme.primary
        AgentPhase.CONNECTING, AgentPhase.RECONNECTING, AgentPhase.THINKING -> semantic.warning
        AgentPhase.ACTING -> semantic.success
        AgentPhase.SPEAKING -> scheme.secondary
        AgentPhase.ERROR -> scheme.error
    }
    val targetRim = when (phase) {
        AgentPhase.IDLE, AgentPhase.LISTENING, AgentPhase.SPEAKING -> skyLight
        AgentPhase.ACTING -> lerp(semantic.actingGlow, Color.White, 0.35f)
        AgentPhase.CONNECTING, AgentPhase.RECONNECTING, AgentPhase.THINKING -> lerp(semantic.thinkingGlow, Color.White, 0.35f)
        AgentPhase.ERROR -> lerp(semantic.errorGlow, Color.White, 0.25f)
    }
    val targetDeep = when (phase) {
        AgentPhase.IDLE, AgentPhase.LISTENING, AgentPhase.SPEAKING -> skyDeep
        else -> lerp(targetCore, Color.Black, 0.62f)
    }
    val targetLight = when (phase) {
        AgentPhase.IDLE, AgentPhase.LISTENING, AgentPhase.SPEAKING -> skyLight
        else -> lerp(targetCore, Color.White, 0.6f)
    }

    // Phase colours morph on screen: ease-in-out; reduced motion snaps.
    val colorSpec = if (reducedMotion) snap<Color>() else tween<Color>(280, easing = CockpitMotion.EaseInOut)
    // Kept as State (no `by`) so reads happen in the draw phase only.
    val coreState = animateColorAsState(targetCore, colorSpec, label = "orbCore")
    val rimState = animateColorAsState(targetRim, colorSpec, label = "orbRim")
    val deepState = animateColorAsState(targetDeep, colorSpec, label = "orbDeep")
    val lightState = animateColorAsState(targetLight, colorSpec, label = "orbLight")

    // Frame clock runs only while live and motion is allowed.
    val shaderTimeState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isRunning, reducedMotion) {
        if (!isRunning || reducedMotion) {
            shaderTimeState.floatValue = 0f
            return@LaunchedEffect
        }
        var lastNanos = 0L
        var elapsed = 0f
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                    // Wrap on a multiple of every phase period so the loop never visibly jumps.
                    elapsed = (elapsed + dt) % 480f
                    shaderTimeState.floatValue = elapsed
                }
                lastNanos = nanos
            }
        }
    }

    val fluidHandle = remember { AgslOrbShader.createFluidHandle() }
    val smoothed = remember { FloatArray(1) }
    val bezelColor = scheme.outline
    val unlitSegment = scheme.outlineVariant
    val glyphColor = scheme.onPrimary

    val phaseMode = when (phase) {
        AgentPhase.IDLE -> 0
        AgentPhase.CONNECTING, AgentPhase.RECONNECTING -> 1
        AgentPhase.LISTENING -> 2
        AgentPhase.THINKING -> 3
        AgentPhase.ACTING -> 4
        AgentPhase.SPEAKING -> 5
        AgentPhase.ERROR -> 6
    }
    val live = isRunning && phase != AgentPhase.IDLE

    Box(
        modifier = modifier
            .size(orbSize)
            .semantics {
                contentDescription = if (isRunning) str.orbStopDesc else str.orbStartDesc
                stateDescription = AppStrings.phaseLabel(phase, str.langCode)
            }
            .cockpitPressScale(interactionSource)
            .drawWithCache {
                val center = Offset(size.width / 2f, size.height / 2f)
                val minDim = min(size.width, size.height)
                val coreBaseR = minDim * 0.33f
                val bezelR = minDim * 0.465f
                val vuInnerR = minDim * 0.405f
                val vuOuterR = minDim * 0.445f
                val hairStroke = Stroke(width = 1.dp.toPx())
                val vuStroke = 2.dp.toPx()
                val arcStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                val bracketStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                val errorStroke = Stroke(width = 1.6.dp.toPx())
                val notchLen = 6.dp.toPx()
                val bracketGap = 10.dp.toPx()

                // Segment unit vectors, computed once per size.
                val cosA = FloatArray(VuSegments)
                val sinA = FloatArray(VuSegments)
                for (i in 0 until VuSegments) {
                    val rad = (-90.0 + i * (360.0 / VuSegments)) * PI / 180.0
                    cosA[i] = cos(rad).toFloat()
                    sinA[i] = sin(rad).toFloat()
                }

                // Colour-dependent brushes rebuild only while a phase colour is morphing.
                val core = coreState.value
                val rim = rimState.value
                val deep = deepState.value
                val light = lightState.value
                val haloBrush = Brush.radialGradient(
                    0f to core.copy(alpha = 0.20f),
                    0.70f to core.copy(alpha = 0.06f),
                    1f to Color.Transparent,
                    center = center,
                    radius = bezelR
                )
                val cometBrush = Brush.sweepGradient(
                    0f to Color.Transparent,
                    0.19f to core.copy(alpha = 0.95f),
                    0.195f to Color.Transparent,
                    1f to Color.Transparent,
                    center = center
                )
                val fallbackBody = Brush.radialGradient(
                    0f to light,
                    0.45f to core,
                    1f to deep,
                    center = Offset(center.x - coreBaseR * 0.35f, center.y - coreBaseR * 0.40f),
                    radius = coreBaseR * 1.55f
                )
                val fallbackRim = Brush.radialGradient(
                    0.78f to Color.Transparent,
                    1f to rim.copy(alpha = 0.55f),
                    center = center,
                    radius = coreBaseR
                )
                val fallbackSpec = Brush.radialGradient(
                    0f to Color.White.copy(alpha = 0.85f),
                    1f to Color.Transparent,
                    center = Offset(center.x - coreBaseR * 0.36f, center.y - coreBaseR * 0.42f),
                    radius = coreBaseR * 0.24f
                )

                onDrawBehind {
                    // Guardrail: no frame-clock read while idle or in reduced motion.
                    val t = if (isRunning && !reducedMotion) shaderTimeState.floatValue else 0f

                    val energy = if (!isRunning) {
                        smoothed[0] = 0f
                        0f
                    } else {
                        val raw = when (phase) {
                            AgentPhase.LISTENING -> (inputLevelProvider ?: audioEnergyProvider)()
                            AgentPhase.SPEAKING -> (outputLevelProvider ?: audioEnergyProvider)()
                            else -> audioEnergyProvider()
                        }.coerceIn(0f, 1f)
                        val prev = smoothed[0]
                        val next = prev + (raw - prev) * (if (raw > prev) 0.36f else 0.14f)
                        smoothed[0] = next
                        // Reduced motion keeps the information but in four calm steps.
                        if (reducedMotion) (next * 4f).roundToInt() / 4f else next
                    }

                    // Halo breathes with the voice, scaled (not re-allocated).
                    scale(scale = 1f + energy * 0.06f, pivot = center) {
                        drawCircle(brush = haloBrush, radius = bezelR, center = center)
                    }

                    when {
                        !live -> {
                            // Idle instrument: one hairline bezel and a heading notch.
                            drawCircle(color = bezelColor.copy(alpha = 0.55f), radius = bezelR, center = center, style = hairStroke)
                            drawLine(
                                color = core.copy(alpha = 0.9f),
                                start = Offset(center.x, center.y - bezelR - notchLen / 2f),
                                end = Offset(center.x, center.y - bezelR + notchLen / 2f),
                                strokeWidth = 2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        phase == AgentPhase.ERROR -> {
                            drawCircle(color = core.copy(alpha = 0.85f), radius = bezelR, center = center, style = errorStroke)
                        }

                        else -> {
                            // VU ring: segments light symmetrically from the heading with the real level.
                            val voicePhase = phase == AgentPhase.LISTENING || phase == AgentPhase.SPEAKING
                            val litHalf = if (voicePhase) energy * (VuSegments / 2f) else -1f
                            for (i in 0 until VuSegments) {
                                val distance = min(i, VuSegments - i).toFloat()
                                val lit = distance <= litHalf
                                drawLine(
                                    color = if (lit) core.copy(alpha = 0.95f) else unlitSegment.copy(alpha = 0.55f),
                                    start = Offset(center.x + vuInnerR * cosA[i], center.y + vuInnerR * sinA[i]),
                                    end = Offset(center.x + vuOuterR * cosA[i], center.y + vuOuterR * sinA[i]),
                                    strokeWidth = vuStroke,
                                    cap = StrokeCap.Round
                                )
                            }

                            when (phase) {
                                AgentPhase.THINKING -> {
                                    // Comet: 1.6s per turn, head leads a fading tail.
                                    val heading = -90f + (t * 225f) % 360f
                                    rotate(degrees = heading - 70f, pivot = center) {
                                        drawArc(
                                            brush = cometBrush,
                                            startAngle = 0f,
                                            sweepAngle = 70f,
                                            useCenter = false,
                                            topLeft = Offset(center.x - bezelR, center.y - bezelR),
                                            size = Size(bezelR * 2f, bezelR * 2f),
                                            style = arcStroke
                                        )
                                    }
                                }

                                AgentPhase.CONNECTING, AgentPhase.RECONNECTING -> {
                                    val start = -90f + (t * 190f) % 360f
                                    drawArc(
                                        color = core.copy(alpha = 0.85f),
                                        startAngle = start,
                                        sweepAngle = 92f,
                                        useCenter = false,
                                        topLeft = Offset(center.x - bezelR, center.y - bezelR),
                                        size = Size(bezelR * 2f, bezelR * 2f),
                                        style = arcStroke
                                    )
                                }

                                AgentPhase.ACTING -> {
                                    val lockR = coreBaseR + bracketGap
                                    val base = (t * 54f) % 360f
                                    for (q in 0 until 4) {
                                        drawArc(
                                            color = core,
                                            startAngle = base + q * 90f - 18f,
                                            sweepAngle = 36f,
                                            useCenter = false,
                                            topLeft = Offset(center.x - lockR, center.y - lockR),
                                            size = Size(lockR * 2f, lockR * 2f),
                                            style = bracketStroke
                                        )
                                    }
                                }

                                else -> Unit
                            }
                        }
                    }

                    // Sculpted core: listening breathes slowly (4s), voice adds a little volume.
                    val breath = if (live && !reducedMotion && phase == AgentPhase.LISTENING) {
                        1f + 0.02f * sin(t * (2f * PI.toFloat() / 4f))
                    } else {
                        1f
                    }
                    val coreR = coreBaseR * (breath + energy * 0.05f)

                    val shaderBrush = if (fluidHandle != null) {
                        AgslOrbShader.updateFluidHandle(
                            handle = fluidHandle,
                            centerX = center.x,
                            centerY = center.y,
                            radiusPx = coreR,
                            timeSec = t,
                            energy = energy,
                            primary = core,
                            secondary = rim,
                            deep = deep,
                            light = light,
                            phaseMode = if (live) phaseMode else 0
                        )
                    } else {
                        null
                    }

                    if (shaderBrush != null) {
                        drawCircle(brush = shaderBrush, radius = coreR + 1f, center = center)
                    } else {
                        scale(scale = coreR / coreBaseR, pivot = center) {
                            drawCircle(brush = fallbackBody, radius = coreBaseR, center = center)
                            drawCircle(brush = fallbackRim, radius = coreBaseR, center = center)
                            drawCircle(brush = fallbackSpec, radius = coreBaseR, center = center)
                        }
                    }
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (isRunning) haptics.stop() else haptics.confirm()
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(
            targetState = isRunning,
            animationSpec = tween(if (reducedMotion) 0 else CockpitMotion.ShortTransitionMs, easing = CockpitMotion.EaseOut),
            label = "orbGlyph"
        ) { running ->
            Icon(
                imageVector = if (running) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                tint = glyphColor,
                modifier = Modifier.size(36.dp)
            )
        }
    }
}
