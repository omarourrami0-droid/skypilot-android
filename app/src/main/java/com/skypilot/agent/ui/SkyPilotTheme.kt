package com.skypilot.agent.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.skypilot.agent.R

/**
 * Semantic cockpit colours (layer 2) that Material roles do not cover.
 * Legacy fields (`subtleBorder`, `*Glow`) stay so pre-Flight-Deck screens keep compiling.
 */
@Immutable
data class CockpitSemanticColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val liveActive: Color,
    val subtleBorder: Color,
    val actingGlow: Color,
    val thinkingGlow: Color,
    val speakingGlow: Color,
    val errorGlow: Color,
    val hairline: Color = subtleBorder,
    val dock: Color = Color.Unspecified,
    val surface1: Color = Color.Unspecified,
    val surface2: Color = Color.Unspecified,
    val surface3: Color = Color.Unspecified,
    val text2: Color = Color.Unspecified,
    /** Field colour while SkyPilot works. */
    val go: Color = Color.Unspecified,
    val onGo: Color = Color.Unspecified,
    val onGoMuted: Color = Color.Unspecified,
    /** Field colour while it waits for the user. */
    val hold: Color = Color.Unspecified,
    val onHold: Color = Color.Unspecified,
    val onLiveActive: Color = Color.White
)

/** Flight Deck motion tokens. Taps never bounce; only gestures that apply force may overshoot. */
object CockpitMotion {
    const val PressScale = 0.97f
    const val PressInMs = 100
    const val TabTransitionMs = 180
    const val TabExitMs = 120
    const val ShortTransitionMs = 150

    /** Strong ease-out for anything entering or answering a touch. */
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

    /** Strong ease-in-out for elements morphing on screen. */
    val EaseInOut = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

    /** iOS-like sheet/drawer curve. */
    val Drawer = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /** Release of a press: critically damped, zero bounce. */
    val PressSpring: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 900f)

    /** Sliding thumbs and indicators: settles in ~220ms with no visible overshoot. */
    val ThumbSpring: SpringSpec<Float> = spring(dampingRatio = 0.9f, stiffness = 650f)
}

/**
 * Press feedback: 0.97 in 100ms ease-out while held, critically damped spring on release.
 * Scale is applied in the draw layer, so pressing never recomposes the caller.
 */
@Composable
fun Modifier.cockpitPressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true
): Modifier {
    val reducedMotion = LocalReducedMotion.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = remember { Animatable(1f) }
    val active = enabled && !reducedMotion
    LaunchedEffect(isPressed, active) {
        if (active && isPressed) {
            scale.animateTo(CockpitMotion.PressScale, tween(CockpitMotion.PressInMs, easing = CockpitMotion.EaseOut))
        } else {
            scale.animateTo(1f, CockpitMotion.PressSpring)
        }
    }
    return this.graphicsLayer {
        val s = scale.value
        scaleX = s
        scaleY = s
    }
}

/** Adds tabular numerals so counters and timers never jitter as digits change. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

const val TabularNumerals = "tnum"

/** Readex Pro covers Latin and Arabic in one design, so mixed sentences keep one voice. */
@OptIn(ExperimentalTextApi::class)
private fun readex(weight: FontWeight) = Font(
    R.font.readex_pro,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))
)

val SkyPilotFontFamily = FontFamily(
    readex(FontWeight.Normal),
    readex(FontWeight.Medium),
    readex(FontWeight.SemiBold),
    readex(FontWeight.Bold)
)

/**
 * Three body sizes (16 / 14 / 13) plus display steps (32, 28 and 22). Nothing below 13sp.
 * Arabic gets zero negative tracking (it breaks cursive joins) and 2sp more leading for diacritics.
 */
private fun flightDeckTypography(isArabic: Boolean): Typography {
    val family = SkyPilotFontFamily
    val lead = if (isArabic) 2 else 0
    val displayTracking = if (isArabic) 0.em else (-0.02).em
    fun style(size: Int, line: Int, weight: FontWeight, tracking: androidx.compose.ui.unit.TextUnit = 0.em) = TextStyle(
        fontFamily = family,
        fontSize = size.sp,
        lineHeight = (line + lead).sp,
        fontWeight = weight,
        letterSpacing = tracking,
        textDirection = TextDirection.Content
    )
    return Typography(
        displaySmall = style(32, 40, FontWeight.SemiBold, displayTracking),
        headlineLarge = style(28, 34, FontWeight.SemiBold, displayTracking),
        headlineMedium = style(28, 34, FontWeight.SemiBold, displayTracking),
        headlineSmall = style(22, 28, FontWeight.Medium, displayTracking),
        titleLarge = style(22, 28, FontWeight.SemiBold, displayTracking),
        titleMedium = style(16, 24, FontWeight.SemiBold),
        titleSmall = style(14, 20, FontWeight.SemiBold),
        bodyLarge = style(16, 24, FontWeight.Normal),
        bodyMedium = style(14, 20, FontWeight.Normal),
        bodySmall = style(13, 18, FontWeight.Normal),
        labelLarge = style(14, 20, FontWeight.SemiBold),
        labelMedium = style(13, 18, FontWeight.Medium),
        labelSmall = style(13, 18, FontWeight.Medium)
    )
}

private val SkyPilotShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private fun SkyPilotPalette.Scheme.toMaterial(isDark: Boolean): ColorScheme {
    val c = { v: Long -> Color(v) }
    return if (isDark) {
        darkColorScheme(
            primary = c(primary), onPrimary = c(onPrimary),
            primaryContainer = c(primaryContainer), onPrimaryContainer = c(onPrimaryContainer),
            secondary = c(contrail), onSecondary = c(onPrimary),
            secondaryContainer = c(surface3), onSecondaryContainer = c(text),
            tertiary = c(runway), onTertiary = c(onRunway),
            tertiaryContainer = c(runwayContainer), onTertiaryContainer = c(text),
            background = c(canvas), onBackground = c(text),
            surface = c(canvas), onSurface = c(text),
            surfaceVariant = c(surface2), onSurfaceVariant = c(text2),
            surfaceContainerLowest = c(canvas), surfaceContainerLow = c(surface1),
            surfaceContainer = c(surface2), surfaceContainerHigh = c(surface2),
            surfaceContainerHighest = c(surface3),
            outline = c(outline), outlineVariant = c(hairline),
            error = c(antiCollision), onError = c(onAntiCollision),
            errorContainer = c(antiCollisionContainer), onErrorContainer = c(onAntiCollisionContainer)
        )
    } else {
        lightColorScheme(
            primary = c(primary), onPrimary = c(onPrimary),
            primaryContainer = c(primaryContainer), onPrimaryContainer = c(onPrimaryContainer),
            secondary = c(contrail), onSecondary = c(onPrimary),
            secondaryContainer = c(surface3), onSecondaryContainer = c(text),
            tertiary = c(runway), onTertiary = c(onRunway),
            tertiaryContainer = c(runwayContainer), onTertiaryContainer = c(text),
            background = c(canvas), onBackground = c(text),
            surface = c(canvas), onSurface = c(text),
            surfaceVariant = c(surface2), onSurfaceVariant = c(text2),
            surfaceContainerLowest = c(surface1), surfaceContainerLow = c(surface1),
            surfaceContainer = c(surface2), surfaceContainerHigh = c(surface2),
            surfaceContainerHighest = c(surface3),
            outline = c(outline), outlineVariant = c(hairline),
            error = c(antiCollision), onError = c(onAntiCollision),
            errorContainer = c(antiCollisionContainer), onErrorContainer = c(onAntiCollisionContainer)
        )
    }
}

private fun SkyPilotPalette.Scheme.toSemantic(): CockpitSemanticColors = CockpitSemanticColors(
    success = Color(runway),
    onSuccess = Color(onRunway),
    successContainer = Color(runwayContainer),
    warning = Color(beacon),
    warningContainer = Color(beaconContainer),
    liveActive = Color(antiCollision),
    subtleBorder = Color(hairline),
    actingGlow = Color(runway),
    thinkingGlow = Color(beacon),
    speakingGlow = Color(contrail),
    errorGlow = Color(antiCollision),
    hairline = Color(hairline),
    dock = Color(surface1),
    surface1 = Color(surface1),
    surface2 = Color(surface2),
    surface3 = Color(surface3),
    text2 = Color(text2),
    go = Color(go),
    onGo = Color(onGo),
    onGoMuted = Color(onGoMuted),
    hold = Color(hold),
    onHold = Color(onHold),
    onLiveActive = Color(onAntiCollision)
)

private val DarkSemantic = SkyPilotPalette.Dark.toSemantic()
private val LightSemantic = SkyPilotPalette.Light.toSemantic()
private val FlightDeckDarkScheme = SkyPilotPalette.Dark.toMaterial(isDark = true)
private val FlightDeckLightScheme = SkyPilotPalette.Light.toMaterial(isDark = false)
private val LatinTypography = flightDeckTypography(isArabic = false)
private val ArabicTypography = flightDeckTypography(isArabic = true)

val LocalCockpitColors = staticCompositionLocalOf { DarkSemantic }
val LocalReducedMotion = staticCompositionLocalOf { false }

private fun readReducedMotion(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Throwable) {
    false
}

@Composable
fun SkyPilotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    isArabic: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var reducedMotion by remember(context) { mutableStateOf(readReducedMotion(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reducedMotion = readReducedMotion(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Material You replaces only the accent family; surfaces and semantic signals stay Flight Deck.
    val base = if (darkTheme) FlightDeckDarkScheme else FlightDeckLightScheme
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dyn = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        base.copy(
            primary = dyn.primary,
            onPrimary = dyn.onPrimary,
            primaryContainer = dyn.primaryContainer,
            onPrimaryContainer = dyn.onPrimaryContainer,
            secondary = dyn.secondary,
            onSecondary = dyn.onSecondary
        )
    } else {
        base
    }

    val semantic = if (darkTheme) DarkSemantic else LightSemantic

    CompositionLocalProvider(
        LocalCockpitColors provides semantic,
        LocalReducedMotion provides reducedMotion
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (isArabic) ArabicTypography else LatinTypography,
            shapes = SkyPilotShapes,
            content = content
        )
    }
}
