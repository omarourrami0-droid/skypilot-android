package com.skypilot.agent.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.skypilot.agent.R
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.live.AgentPhase
import com.skypilot.agent.live.PlanStep
import com.skypilot.agent.ui.SkyPilotPalette
import com.skypilot.agent.ui.SkyPilotPalette.argb
import com.skypilot.agent.ui.SkyPilotPalette.withAlpha
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs

/**
 * Flight Deck Accessibility Overlay Engine (SkyPilot 3.0):
 * - Theme-aware across Dark & Light appearances via [SkyPilotPalette] and [isDarkThemeProvider].
 * - Uses TYPE_ACCESSIBILITY_OVERLAY when AccessibilityService is bound (zero Samsung overlay badge,
 *   exempt from Android 12+ untrusted touch blocking, excluded from API 34 takeScreenshotOfWindow).
 * - Houses 4 coordinated visual surfaces:
 *   1. Compact 48dp Dynamic Pill with phase halo dot, live status, permanent Anti-collision kill switch,
 *      velocity-first magnetic edge snapping (PathInterpolator 0.32,0.72,0,1 / 280ms), and expandable drawer
 *      holding Mic/Vision controls, plan steps, caption, and Open App.
 *   2. Perimeter-only Edge Glow Aura (zero-alloc cached SweepGradient + Matrix rotation).
 *   3. Pre-Tap Aiming Reticle & Swipe Trail.
 *   4. Centered Confirmation Card over 40% scrim (instant tap for standard actions; 1.0s linear
 *      hold-to-confirm with 200ms snap-back for destructive actions unless TalkBack touch exploration
 *      is active; app-verified voice confirmation always supported).
 */
class FloatingHudController(
    private val serviceContext: Context,
    private val uiLanguageProvider: () -> String = { "en" },
    private val isDarkThemeProvider: () -> Boolean = { true },
    private val onOpenApp: () -> Unit,
    private val onToggleMute: () -> Unit,
    private val onToggleVision: () -> Unit,
    private val onEmergencyStop: () -> Unit
) {

    private fun palette(): SkyPilotPalette.Scheme = SkyPilotPalette.forDark(isDarkThemeProvider())

    enum class ConfirmationOutcome { APPROVED_TOUCH, APPROVED_VOICE, CANCELLED, TIMED_OUT }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val drawerInterpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    private val easeOutInterpolator = PathInterpolator(0.23f, 1f, 0.32f, 1f)

    private var activeWm: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillDrawable: GradientDrawable? = null
    private var dotHaloView: View? = null
    private var dotView: View? = null
    private var statusText: TextView? = null
    private var stopDiscView: View? = null
    private var stopIconView: ImageView? = null
    private var stopContainer: View? = null
    private var muteBtn: ImageView? = null
    private var muteLabelTv: TextView? = null
    private var muteContainer: LinearLayout? = null
    private var visionBtn: ImageView? = null
    private var visionLabelTv: TextView? = null
    private var visionContainer: LinearLayout? = null
    private var expandedDrawer: LinearLayout? = null
    private var drawerDividerView: View? = null
    private var drawerCaptionText: TextView? = null
    private var drawerPlanContainer: LinearLayout? = null
    private var drawerOpenChip: TextView? = null
    private var isExpanded = false

    private var pillHasAttached = false
    private var pillDetachedUnexpectedly = false
    private var edgeGlowHasAttached = false
    private var edgeGlowDetachedUnexpectedly = false
    private var lastPillYFraction: Float = -1f
    private var snapAnimator: ValueAnimator? = null
    private var dotPulseAnimator: ValueAnimator? = null

    private var edgeGlowView: EdgeGlowOverlayView? = null
    private var aimReticleView: AimReticleOverlayView? = null
    private var confirmOverlayView: View? = null
    private var confirmTimer: CountDownTimer? = null
    private var confirmHoldRunnable: Runnable? = null

    private data class HudSnapshot(
        val phase: AgentPhase,
        val banner: String,
        val isMuted: Boolean,
        val isVisionOn: Boolean,
        val liveCaption: String,
        val planSteps: List<PlanStep>
    )

    @Volatile
    private var latestSnapshot: HudSnapshot? = null

    @Volatile
    private var showRequested = false

    @Volatile
    private var pendingConfirmation: CompletableDeferred<ConfirmationOutcome>? = null

    @Volatile
    private var pendingConfirmationDestructive: Boolean = false

    @Volatile
    private var isShowing = false

    @Volatile
    private var edgeGlowAllowed = true

    @Volatile
    private var aimReticleAllowed = true

    private var lastDisplayW = 0
    private var lastDisplayH = 0

    private fun resolveOverlayHost(): Pair<Context, Int>? {
        val a11y = SkyPilotAccessibilityService.instance
        if (a11y != null) {
            return a11y to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        if (Settings.canDrawOverlays(serviceContext)) {
            return serviceContext to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        return null
    }

    private fun isPillAlive(): Boolean {
        val rv = rootView ?: return false
        return !pillDetachedUnexpectedly && (!pillHasAttached || rv.isAttachedToWindow)
    }

    private fun isEdgeGlowAlive(): Boolean {
        val gv = edgeGlowView ?: return false
        return !edgeGlowDetachedUnexpectedly && (!edgeGlowHasAttached || gv.isAttachedToWindow)
    }

    private fun cleanupDeadOverlaysLocked() {
        snapAnimator?.cancel()
        snapAnimator = null
        dotPulseAnimator?.cancel()
        dotPulseAnimator = null
        dismissConfirmationCardLocked()
        edgeGlowView?.let { v ->
            v.stopAnimation()
            try { activeWm?.removeView(v) } catch (_: Throwable) {}
        }
        edgeGlowView = null
        edgeGlowHasAttached = false
        edgeGlowDetachedUnexpectedly = false

        aimReticleView?.let { v ->
            v.stopAnimation()
            try { activeWm?.removeView(v) } catch (_: Throwable) {}
        }
        aimReticleView = null

        rootView?.let { v ->
            try { activeWm?.removeView(v) } catch (_: Throwable) {}
        }
        clearViewRefsLocked()
        pillHasAttached = false
        pillDetachedUnexpectedly = false
        isExpanded = false
        isShowing = false
    }

    private fun clearViewRefsLocked() {
        rootView = null
        pillParams = null
        pillDrawable = null
        dotHaloView = null
        dotView = null
        statusText = null
        stopDiscView = null
        stopIconView = null
        stopContainer = null
        muteBtn = null
        muteLabelTv = null
        muteContainer = null
        visionBtn = null
        visionLabelTv = null
        visionContainer = null
        expandedDrawer = null
        drawerDividerView = null
        drawerCaptionText = null
        drawerPlanContainer = null
        drawerOpenChip = null
    }

    fun configureVisuals(edgeGlow: Boolean, aimReticle: Boolean) {
        edgeGlowAllowed = edgeGlow
        aimReticleAllowed = aimReticle
        mainHandler.post {
            if (!edgeGlowAllowed) {
                removeEdgeGlowLocked()
            } else if (isShowing && (edgeGlowView == null || !isEdgeGlowAlive())) {
                removeEdgeGlowLocked()
                attachEdgeGlowLocked()
            }
        }
    }

    fun show() {
        showRequested = true
        mainHandler.post {
            if (!showRequested) return@post
            if (isShowing) {
                if (isPillAlive()) {
                    applyThemeToPillLocked()
                    latestSnapshot?.let { applySnapshotLocked(it) }
                    return@post
                }
                cleanupDeadOverlaysLocked()
            }
            val (ctx, winType) = resolveOverlayHost() ?: return@post
            activeWm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            buildAndAttachPillLocked(ctx, winType)
            if (edgeGlowAllowed) {
                attachEdgeGlowLocked()
            }
            latestSnapshot?.let { applySnapshotLocked(it) }
        }
    }

    private data class SafeBounds(val minX: Int, val maxX: Int, val minY: Int, val maxY: Int, val viewWidth: Int)

    private fun computeSafeBounds(wm: WindowManager, ctx: Context, view: View?): SafeBounds {
        val density = ctx.resources.displayMetrics.density
        val marginPx = (10 * density).toInt()
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val viewW = (view?.width?.takeIf { it > 0 }
            ?: view?.measuredWidth?.takeIf { it > 0 }
            ?: (232 * density).toInt())
        val viewH = (view?.height?.takeIf { it > 0 }
            ?: view?.measuredHeight?.takeIf { it > 0 }
            ?: (48 * density).toInt())
        val minX = insets.left + marginPx
        val maxX = (bounds.width() - insets.right - marginPx - viewW).coerceAtLeast(minX)
        val minY = insets.top + marginPx
        val maxY = (bounds.height() - insets.bottom - marginPx - viewH).coerceAtLeast(minY)
        return SafeBounds(minX, maxX, minY, maxY, viewW)
    }

    private fun applyThemeToPillLocked() {
        val pal = palette()
        pillDrawable?.setColor(pal.surface1.withAlpha(245))
        statusText?.setTextColor(pal.text.argb())
        (stopDiscView?.background as? GradientDrawable)?.setColor(pal.antiCollision.argb())
        stopIconView?.setColorFilter(pal.onAntiCollision.argb())
        drawerDividerView?.setBackgroundColor(pal.hairline.argb())
        drawerCaptionText?.setTextColor(pal.text2.argb())
        drawerOpenChip?.setTextColor(pal.primary.argb())
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun buildAndAttachPillLocked(ctx: Context, winType: Int) {
        val wm = activeWm ?: return
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)
        val pal = palette()

        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(pal.surface1.withAlpha(245))
        }
        pillDrawable = pillBg

        val root = object : LinearLayout(ctx) {
            override fun onConfigurationChanged(newConfig: Configuration?) {
                super.onConfigurationChanged(newConfig)
                post {
                    applyThemeToPillLocked()
                    latestSnapshot?.let { applySnapshotLocked(it) }
                    clampPillToSafeBoundsLocked(snapToEdge = true)
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (str.isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = pillBg
            elevation = dp(12).toFloat()
        }

        // Compact 48dp top pill bar: [10dp phase dot + halo] [14sp status] [permanent 36dp Anti-collision kill switch in 48dp hit box]
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(12), 0, dp(4), 0)
        }

        val dotHalo = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.primary.withAlpha(56))
            }
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        }
        val dot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.primary.argb())
            }
            layoutParams = FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER)
        }
        val dotBox = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(8)
            }
            addView(dotHalo)
            addView(dot)
        }

        val label = TextView(ctx).apply {
            text = fd.appName
            setTextColor(pal.text.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = dp(76)
            maxWidth = dp(172)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(4)
            }
        }

        val stopDisc = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.antiCollision.argb())
            }
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER)
        }
        val stopIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_hud_stop)
            setColorFilter(pal.onAntiCollision.argb())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(9)
            setPadding(pad, pad, pad, pad)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER)
        }
        stopDisc.addView(stopIcon)

        val stopBox = FrameLayout(ctx).apply {
            contentDescription = fd.killSwitchDesc
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(stopDisc)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.REJECT)
                onEmergencyStop()
            }
        }

        topRow.addView(dotBox)
        topRow.addView(label)
        topRow.addView(stopBox)

        // Expandable live drawer (Mic & Vision tonal controls + plan steps + caption + open app)
        val drawer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(2), dp(12), dp(10))
        }
        val divider = View(ctx).apply {
            setBackgroundColor(pal.hairline.argb())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(10)
            }
        }

        fun makeDrawerToggle(
            drawableRes: Int,
            textLabel: String,
            contentDesc: String,
            onClick: () -> Unit
        ): Triple<LinearLayout, ImageView, TextView> {
            val icon = ImageView(ctx).apply {
                setImageResource(drawableRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginEnd = dp(6)
                }
            }
            val tv = TextView(ctx).apply {
                text = textLabel
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                contentDescription = contentDesc
                isClickable = true
                isFocusable = true
                minimumHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(pal.surface2.argb())
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                addView(icon)
                addView(tv)
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                }
            }
            return Triple(box, icon, tv)
        }

        val (muteBox, muteIcon, muteTv) = makeDrawerToggle(
            R.drawable.ic_hud_mic,
            str.micLabel,
            str.hudMuteDesc,
            onToggleMute
        )
        (muteBox.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8)

        val (visionBox, visionIcon, visionTv) = makeDrawerToggle(
            R.drawable.ic_hud_vision,
            str.hudVisionDesc,
            str.hudVisionDesc,
            onToggleVision
        )

        val controlsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
            addView(muteBox)
            addView(visionBox)
        }

        val planContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(6))
        }
        val capTv = TextView(ctx).apply {
            setTextColor(pal.text2.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            text = str.hudTapToOpen
        }
        val openChip = TextView(ctx).apply {
            text = str.hudOpenAppBtn
            setTextColor(pal.primary.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            paint.isFakeBoldText = true
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                isExpanded = false
                setDrawerExpandedLocked(drawer, false)
                onOpenApp()
            }
        }
        drawer.addView(divider)
        drawer.addView(controlsRow)
        drawer.addView(planContainer)
        drawer.addView(capTv)
        drawer.addView(openChip)

        root.addView(topRow)
        root.addView(drawer)

        val initialSafe = computeSafeBounds(wm, ctx, null)
        val initialY = if (lastPillYFraction in 0f..1f) {
            initialSafe.minY + ((initialSafe.maxY - initialSafe.minY) * lastPillYFraction).toInt()
        } else {
            maxOf(dp(122), initialSafe.minY + dp(8)).coerceIn(initialSafe.minY, initialSafe.maxY)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = initialSafe.minX
            y = initialY
        }

        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.coerceAtLeast(8)
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        var dragged = false
        var velocityTracker: VelocityTracker? = null

        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    snapAnimator = null
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    initX = params.x
                    initY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        dragged = true
                        val safe = computeSafeBounds(wm, ctx, root)
                        params.x = (initX + dx).coerceIn(safe.minX, safe.maxX)
                        params.y = (initY + dy).coerceIn(safe.minY, safe.maxY)
                        try {
                            if (root.isAttachedToWindow) wm.updateViewLayout(root, params)
                        } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    var xVelocityPxPerMs = 0f
                    velocityTracker?.let { vt ->
                        vt.addMovement(event)
                        vt.computeCurrentVelocity(1) // px per ms
                        xVelocityPxPerMs = vt.xVelocity
                        vt.recycle()
                    }
                    velocityTracker = null

                    if (dragged) {
                        val safe = computeSafeBounds(wm, ctx, root)
                        val clampedY = params.y.coerceIn(safe.minY, safe.maxY)
                        params.y = clampedY
                        lastPillYFraction = if (safe.maxY > safe.minY) {
                            ((clampedY - safe.minY).toFloat() / (safe.maxY - safe.minY).toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        // Velocity decides first (flick > 0.11 px/ms); otherwise midpoint distance decides.
                        val midX = (safe.minX + safe.maxX) / 2
                        val targetX = when {
                            xVelocityPxPerMs > 0.11f -> safe.maxX
                            xVelocityPxPerMs < -0.11f -> safe.minX
                            params.x <= midX -> safe.minX
                            else -> safe.maxX
                        }
                        if (isReducedMotion(ctx)) {
                            params.x = targetX
                            try {
                                if (root.isAttachedToWindow) wm.updateViewLayout(root, params)
                            } catch (_: Throwable) {}
                        } else {
                            snapAnimator?.cancel()
                            snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
                                duration = 280L
                                interpolator = drawerInterpolator
                                addUpdateListener { anim ->
                                    params.x = anim.animatedValue as Int
                                    try {
                                        if (root.isAttachedToWindow) wm.updateViewLayout(root, params)
                                    } catch (_: Throwable) {}
                                }
                                start()
                            }
                        }
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        root.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        isExpanded = !isExpanded
                        setDrawerExpandedLocked(drawer, isExpanded)
                    }
                    true
                }
                else -> dragged
            }
        }

        pillHasAttached = false
        pillDetachedUnexpectedly = false
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                pillHasAttached = true
                pillDetachedUnexpectedly = false
            }

            override fun onViewDetachedFromWindow(v: View) {
                dotPulseAnimator?.cancel()
                dotPulseAnimator = null
                snapAnimator?.cancel()
                snapAnimator = null
                velocityTracker?.recycle()
                velocityTracker = null
                if (isShowing && rootView === v) {
                    pillDetachedUnexpectedly = true
                }
            }
        })

        try {
            wm.addView(root, params)
            val bounds = wm.currentWindowMetrics.bounds
            lastDisplayW = bounds.width()
            lastDisplayH = bounds.height()
            rootView = root
            pillParams = params
            dotHaloView = dotHalo
            dotView = dot
            statusText = label
            stopDiscView = stopDisc
            stopIconView = stopIcon
            stopContainer = stopBox
            muteBtn = muteIcon
            muteLabelTv = muteTv
            muteContainer = muteBox
            visionBtn = visionIcon
            visionLabelTv = visionTv
            visionContainer = visionBox
            expandedDrawer = drawer
            drawerDividerView = divider
            drawerCaptionText = capTv
            drawerPlanContainer = planContainer
            drawerOpenChip = openChip
            isShowing = true
        } catch (_: Throwable) {
            isShowing = false
        }
    }

    private fun clampPillToSafeBoundsLocked(snapToEdge: Boolean = false) {
        val rv = rootView ?: return
        val params = pillParams ?: return
        val wm = activeWm ?: return
        if (!rv.isAttachedToWindow) return
        val safe = computeSafeBounds(wm, rv.context, rv)
        val cx = params.x.coerceIn(safe.minX, safe.maxX)
        val cy = if (snapToEdge && lastPillYFraction in 0f..1f) {
            (safe.minY + ((safe.maxY - safe.minY) * lastPillYFraction).toInt()).coerceIn(safe.minY, safe.maxY)
        } else {
            params.y.coerceIn(safe.minY, safe.maxY)
        }
        val targetX = if (snapToEdge) {
            val midX = (safe.minX + safe.maxX) / 2
            if (cx <= midX) safe.minX else safe.maxX
        } else cx
        if (targetX != params.x || cy != params.y) {
            params.x = targetX
            params.y = cy
            try { wm.updateViewLayout(rv, params) } catch (_: Throwable) {}
        }
    }

    private fun setDrawerExpandedLocked(drawer: LinearLayout, expand: Boolean) {
        drawer.animate().cancel()
        val reduced = isReducedMotion(drawer.context)
        if (expand) {
            drawer.visibility = View.VISIBLE
            if (reduced) {
                drawer.alpha = 1f
            } else {
                drawer.alpha = 0f
                drawer.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(easeOutInterpolator)
                    .start()
            }
        } else {
            if (reduced) {
                drawer.visibility = View.GONE
                drawer.alpha = 1f
            } else {
                drawer.animate()
                    .alpha(0f)
                    .setDuration(120L)
                    .setInterpolator(easeOutInterpolator)
                    .withEndAction {
                        if (!isExpanded) {
                            drawer.visibility = View.GONE
                            drawer.alpha = 1f
                        }
                    }
                    .start()
            }
        }
        val rv = rootView ?: return
        val params = pillParams ?: return
        val wm = activeWm ?: return
        rv.post {
            if (!rv.isAttachedToWindow) return@post
            val safe = computeSafeBounds(wm, rv.context, rv)
            val cx = params.x.coerceIn(safe.minX, safe.maxX)
            val cy = params.y.coerceIn(safe.minY, safe.maxY)
            if (cx != params.x || cy != params.y) {
                params.x = cx
                params.y = cy
                try { wm.updateViewLayout(rv, params) } catch (_: Throwable) {}
            }
        }
    }

    private fun attachEdgeGlowLocked() {
        val (ctx, winType) = resolveOverlayHost() ?: return
        val wm = activeWm ?: return
        if (edgeGlowView != null && isEdgeGlowAlive()) return
        edgeGlowView?.let { v ->
            v.stopAnimation()
            try { wm.removeView(v) } catch (_: Throwable) {}
        }
        edgeGlowView = null
        edgeGlowHasAttached = false
        edgeGlowDetachedUnexpectedly = false

        val glow = EdgeGlowOverlayView(ctx, palette().primary.argb())
        glow.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                edgeGlowHasAttached = true
                edgeGlowDetachedUnexpectedly = false
            }

            override fun onViewDetachedFromWindow(v: View) {
                glow.stopAnimation()
                if (isShowing && edgeGlowView === v) {
                    edgeGlowDetachedUnexpectedly = true
                }
            }
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        try {
            wm.addView(glow, params)
            edgeGlowView = glow
        } catch (_: Throwable) {}
    }

    private fun removeEdgeGlowLocked() {
        edgeGlowView?.let { v ->
            v.stopAnimation()
            try { activeWm?.removeView(v) } catch (_: Throwable) {}
        }
        edgeGlowView = null
        edgeGlowHasAttached = false
        edgeGlowDetachedUnexpectedly = false
    }

    fun update(
        phase: AgentPhase,
        banner: String,
        isMuted: Boolean,
        isVisionOn: Boolean,
        liveCaption: String = "",
        planSteps: List<PlanStep> = emptyList()
    ) {
        val snapshot = HudSnapshot(phase, banner, isMuted, isVisionOn, liveCaption, planSteps)
        latestSnapshot = snapshot
        if (!isShowing && !showRequested) return
        mainHandler.post {
            if (!isShowing) return@post
            applySnapshotLocked(snapshot)
        }
    }

    private fun applySnapshotLocked(snapshot: HudSnapshot) {
        if (!isPillAlive()) {
            cleanupDeadOverlaysLocked()
            if (!showRequested) return
            val (ctx, winType) = resolveOverlayHost() ?: return
            activeWm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            buildAndAttachPillLocked(ctx, winType)
            if (edgeGlowAllowed) {
                attachEdgeGlowLocked()
            }
        } else if (edgeGlowAllowed && (edgeGlowView == null || !isEdgeGlowAlive())) {
            attachEdgeGlowLocked()
        }

        val wm = activeWm
        if (wm != null) {
            val b = wm.currentWindowMetrics.bounds
            if (b.width() != lastDisplayW || b.height() != lastDisplayH) {
                lastDisplayW = b.width()
                lastDisplayH = b.height()
                clampPillToSafeBoundsLocked(snapToEdge = true)
            }
        }

        val ctx = rootView?.context ?: serviceContext
        val pal = palette()
        applyThemeToPillLocked()

        val accent = phaseColor(snapshot.phase, pal)
        (dotView?.background as? GradientDrawable)?.setColor(accent)
        (dotHaloView?.background as? GradientDrawable)?.setColor(
            Color.argb(64, Color.red(accent), Color.green(accent), Color.blue(accent))
        )
        updateDotPulseLocked(ctx, active = snapshot.phase != AgentPhase.IDLE)

        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)
        rootView?.layoutDirection = if (str.isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        statusText?.text = snapshot.banner.ifBlank { AppStrings.phaseLabel(snapshot.phase, str.langCode) }.take(28)
        stopContainer?.contentDescription = fd.killSwitchDesc

        // Drawer Mic toggle
        muteBtn?.setImageResource(if (snapshot.isMuted) R.drawable.ic_hud_mic_off else R.drawable.ic_hud_mic)
        val muteBg = if (snapshot.isMuted) pal.antiCollisionContainer.argb() else pal.primaryContainer.argb()
        val muteFg = if (snapshot.isMuted) pal.onAntiCollisionContainer.argb() else pal.onPrimaryContainer.argb()
        (muteContainer?.background as? GradientDrawable)?.setColor(muteBg)
        muteBtn?.setColorFilter(muteFg)
        muteLabelTv?.setTextColor(muteFg)
        muteLabelTv?.text = if (snapshot.isMuted) str.mutedLabel else str.micLabel
        muteContainer?.contentDescription = str.hudMuteDesc

        // Drawer Vision toggle
        visionBtn?.setImageResource(if (snapshot.isVisionOn) R.drawable.ic_hud_vision else R.drawable.ic_hud_vision_off)
        val visBg = if (snapshot.isVisionOn) pal.runwayContainer.argb() else pal.surface2.argb()
        val visFg = if (snapshot.isVisionOn) pal.runway.argb() else pal.text2.argb()
        (visionContainer?.background as? GradientDrawable)?.setColor(visBg)
        visionBtn?.setColorFilter(visFg)
        visionLabelTv?.setTextColor(visFg)
        visionLabelTv?.text = str.hudVisionDesc
        visionContainer?.contentDescription = str.hudVisionDesc

        if (snapshot.liveCaption.isNotBlank()) {
            drawerCaptionText?.text = snapshot.liveCaption.take(120)
        } else {
            drawerCaptionText?.text = str.hudTapToOpen
        }
        drawerOpenChip?.text = str.hudOpenAppBtn
        renderPlanStepsLocked(ctx, snapshot.planSteps, pal)

        edgeGlowView?.setPhaseColor(accent, active = snapshot.phase != AgentPhase.IDLE)
    }

    private fun updateDotPulseLocked(ctx: Context, active: Boolean) {
        val halo = dotHaloView ?: return
        if (!active || isReducedMotion(ctx)) {
            dotPulseAnimator?.cancel()
            dotPulseAnimator = null
            halo.alpha = 0.85f
            return
        }
        if (dotPulseAnimator?.isRunning == true) return
        dotPulseAnimator?.cancel()
        dotPulseAnimator = ValueAnimator.ofFloat(0.25f, 1.0f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { anim ->
                dotHaloView?.alpha = anim.animatedValue as Float
            }
            start()
        }
    }

    private fun renderPlanStepsLocked(ctx: Context, planSteps: List<PlanStep>, pal: SkyPilotPalette.Scheme) {
        val container = drawerPlanContainer ?: return
        if (planSteps.isEmpty()) {
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        container.visibility = View.VISIBLE
        container.removeAllViews()
        for (step in planSteps) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }
            val badge = PlanStepBadgeView(ctx, step.status, pal).apply {
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                    marginEnd = dp(8)
                }
            }
            val titleTv = TextView(ctx).apply {
                text = step.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                when (step.status) {
                    PlanStep.Status.DONE -> setTextColor(pal.text2.argb())
                    PlanStep.Status.ACTIVE -> {
                        setTextColor(pal.text.argb())
                        paint.isFakeBoldText = true
                    }
                    PlanStep.Status.PENDING -> setTextColor(pal.text2.argb())
                }
            }
            row.addView(badge)
            row.addView(titleTv)
            container.addView(row)
        }
    }

    fun showPreTapAim(xPx: Float, yPx: Float, label: String = "") {
        if (!aimReticleAllowed) return
        mainHandler.post {
            val (ctx, winType) = resolveOverlayHost() ?: return@post
            val wm = activeWm ?: (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { activeWm = it }
            ensureAimLayerLocked(ctx, wm, winType)
            val pal = palette()
            aimReticleView?.setColors(pal.runway.argb(), pal.primary.argb())
            aimReticleView?.triggerTapReticle(xPx, yPx, label)
        }
    }

    fun showSwipeTrail(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (!aimReticleAllowed) return
        mainHandler.post {
            val (ctx, winType) = resolveOverlayHost() ?: return@post
            val wm = activeWm ?: (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { activeWm = it }
            ensureAimLayerLocked(ctx, wm, winType)
            val pal = palette()
            aimReticleView?.setColors(pal.runway.argb(), pal.primary.argb())
            aimReticleView?.triggerSwipeTrail(x1, y1, x2, y2)
        }
    }

    private fun ensureAimLayerLocked(ctx: Context, wm: WindowManager, winType: Int) {
        if (aimReticleView != null && aimReticleView?.isAttachedToWindow != false) return
        aimReticleView?.let { v ->
            v.stopAnimation()
            try { wm.removeView(v) } catch (_: Throwable) {}
        }
        aimReticleView = null

        val pal = palette()
        val v = AimReticleOverlayView(ctx, pal.runway.argb(), pal.primary.argb())
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(v, params)
            aimReticleView = v
        } catch (_: Throwable) {}
    }

    /**
     * Flight Deck Confirmation Card:
     * - Centered over a 40% scrim with scale 0.96 -> 1.0 + alpha fade (180ms in / 120ms out).
     * - Standard confirmations: single tap on Allow (primary).
     * - Destructive confirmations (banking/payment/wipe): 1.0s linear fill inside Anti-collision Allow
     *   with 200ms snap-back on early release. Falls back to single tap ONLY when TalkBack touch
     *   exploration (`isTouchExplorationEnabled`) is active. Voice confirmation always supported.
     */
    suspend fun requestConfirmation(
        titleArabic: String,
        summaryArabic: String,
        destructive: Boolean = false,
        timeoutMs: Long = 15_000L
    ): ConfirmationOutcome {
        val deferred = CompletableDeferred<ConfirmationOutcome>()
        pendingConfirmation = deferred
        pendingConfirmationDestructive = destructive
        mainHandler.post {
            showConfirmationCardLocked(titleArabic, summaryArabic, destructive, timeoutMs, deferred)
        }
        return try {
            withTimeoutOrNull(timeoutMs + 500L) {
                deferred.await()
            } ?: ConfirmationOutcome.TIMED_OUT
        } finally {
            if (pendingConfirmation === deferred) {
                pendingConfirmation = null
                pendingConfirmationDestructive = false
            }
            mainHandler.post { dismissConfirmationCardLocked() }
        }
    }

    fun isConfirmationPending(): Boolean = pendingConfirmation?.isActive == true

    fun tryResolveConfirmationFromUserSpeech(transcript: String): Boolean {
        val def = pendingConfirmation ?: return false
        if (!def.isActive) return false
        // Security: destructive/banking/shell confirmations MUST be approved via physical 1.0s hold (never voice)
        if (pendingConfirmationDestructive) return false
        val matched = matchConfirmationSpeech(transcript) ?: return false
        def.complete(matched)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showConfirmationCardLocked(
        titleText: String,
        summaryText: String,
        destructive: Boolean,
        timeoutMs: Long,
        deferred: CompletableDeferred<ConfirmationOutcome>
    ) {
        dismissConfirmationCardLocked()
        val (ctx, winType) = resolveOverlayHost() ?: run {
            deferred.complete(ConfirmationOutcome.CANCELLED)
            return
        }
        val wm = activeWm ?: (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { activeWm = it }
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val reducedMotion = isReducedMotion(ctx)
        val pal = palette()
        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)

        // Check isTouchExplorationEnabled (NOT isEnabled, since SkyPilot itself is an accessibility service).
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val touchExplorationActive = am?.isTouchExplorationEnabled == true
        val requireHold = destructive && !touchExplorationActive

        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(pal.surface1.argb())
        }

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (str.isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = cardBg
            setPadding(dp(20), dp(18), dp(20), dp(18))
            elevation = dp(20).toFloat()
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(ctx).apply {
            text = titleText
            setTextColor(if (destructive) pal.antiCollision.argb() else pal.text.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val countdownTv = TextView(ctx).apply {
            text = "${timeoutMs / 1000}s"
            setTextColor(pal.text2.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            fontFeatureSettings = "tnum"
        }
        headerRow.addView(titleTv)
        headerRow.addView(countdownTv)

        val bodyTv = TextView(ctx).apply {
            text = summaryText
            setTextColor(pal.text2.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, dp(16))
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cancelBtn = TextView(ctx).apply {
            text = str.confirmCancelBtn
            gravity = Gravity.CENTER
            minimumHeight = dp(52)
            filterTouchesWhenObscured = true
            setTextColor(pal.text.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(pal.surface2.argb())
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                marginEnd = dp(10)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.REJECT)
                deferred.complete(ConfirmationOutcome.CANCELLED)
            }
        }

        fun cancelHoldProgress() {
            confirmHoldRunnable?.let { mainHandler.removeCallbacks(it) }
            confirmHoldRunnable = null
        }

        val allowFillColor = if (destructive) pal.antiCollision.argb() else pal.primary.argb()
        val allowTextColor = if (destructive) pal.onAntiCollision.argb() else pal.onPrimary.argb()
        val allowBaseColor = if (destructive) {
            pal.antiCollisionContainer.argb()
        } else {
            pal.primary.argb()
        }

        val allowButtonView = HoldFillButtonView(
            context = ctx,
            baseColor = if (requireHold) allowBaseColor else allowFillColor,
            fillColor = allowFillColor,
            labelColor = if (requireHold) pal.onAntiCollisionContainer.argb() else allowTextColor,
            filledLabelColor = allowTextColor,
            cornerRadiusPx = dp(16).toFloat(),
            label = if (requireHold) fd.holdToConfirm else fd.allowAction
        ).apply {
            contentDescription = if (requireHold) fd.holdToConfirm else fd.allowAction
            isClickable = true
            isFocusable = true
            filterTouchesWhenObscured = true
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        }

        if (!requireHold) {
            allowButtonView.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                if (deferred.isActive) deferred.complete(ConfirmationOutcome.APPROVED_TOUCH)
            }
        } else {
            // TalkBack / accessibility action fallback
            allowButtonView.setOnClickListener {
                if (touchExplorationActive && deferred.isActive) {
                    it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    deferred.complete(ConfirmationOutcome.APPROVED_TOUCH)
                }
            }
            allowButtonView.setOnTouchListener { v, event ->
                // Tapjacking defense: reject obscured or partially obscured touches
                val obscured = (event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0 ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        (event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0)
                if (obscured) {
                    cancelHoldProgress()
                    allowButtonView.snapBackToZero(reducedMotion)
                    return@setOnTouchListener true
                }
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelHoldProgress()
                        allowButtonView.cancelSnapBack()
                        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        val startMs = SystemClock.uptimeMillis()
                        val ticker = object : Runnable {
                            override fun run() {
                                val elapsed = SystemClock.uptimeMillis() - startMs
                                val frac = (elapsed.toFloat() / 1000f).coerceIn(0f, 1f)
                                allowButtonView.setProgress(frac)
                                if (frac >= 1f) {
                                    if (deferred.isActive) {
                                        v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                        deferred.complete(ConfirmationOutcome.APPROVED_TOUCH)
                                    }
                                    confirmHoldRunnable = null
                                } else {
                                    mainHandler.postDelayed(this, 16L)
                                }
                            }
                        }
                        confirmHoldRunnable = ticker
                        mainHandler.postDelayed(ticker, 16L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val inside = event.x in 0f..v.width.toFloat() && event.y in 0f..v.height.toFloat()
                        if (!inside && confirmHoldRunnable != null) {
                            cancelHoldProgress()
                            allowButtonView.snapBackToZero(reducedMotion)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (allowButtonView.currentProgress() < 1f) {
                            cancelHoldProgress()
                            allowButtonView.snapBackToZero(reducedMotion)
                        }
                        true
                    }
                    else -> true
                }
            }
        }

        btnRow.addView(cancelBtn)
        btnRow.addView(allowButtonView)

        container.addView(headerRow)
        container.addView(bodyTv)
        container.addView(btnRow)

        val scrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(102, 0, 0, 0)) // 40% scrim
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    cancelHoldProgress()
                    allowButtonView.cancelSnapBack()
                    confirmTimer?.cancel()
                    confirmTimer = null
                }
            })
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )

        try {
            wm.addView(scrim, params)
            confirmOverlayView = scrim
            if (!reducedMotion) {
                scrim.alpha = 0f
                container.scaleX = 0.96f
                container.scaleY = 0.96f
                scrim.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(easeOutInterpolator)
                    .start()
                container.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(easeOutInterpolator)
                    .start()
            }
            confirmTimer = object : CountDownTimer(timeoutMs, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    countdownTv.text = "${(millisUntilFinished / 1000L) + 1}s"
                }

                override fun onFinish() {
                    if (deferred.isActive) {
                        deferred.complete(ConfirmationOutcome.TIMED_OUT)
                    }
                }
            }.start()
        } catch (_: Throwable) {
            deferred.complete(ConfirmationOutcome.CANCELLED)
        }
    }

    private fun dismissConfirmationCardLocked() {
        confirmHoldRunnable?.let { mainHandler.removeCallbacks(it) }
        confirmHoldRunnable = null
        confirmTimer?.cancel()
        confirmTimer = null
        val view = confirmOverlayView ?: return
        confirmOverlayView = null
        val wm = activeWm
        if (isReducedMotion(view.context)) {
            try { wm?.removeView(view) } catch (_: Throwable) {}
        } else {
            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .setDuration(120L)
                .setInterpolator(easeOutInterpolator)
                .withEndAction {
                    try { wm?.removeView(view) } catch (_: Throwable) {}
                }
                .start()
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        if (!isShowing) return
        mainHandler.post {
            val alpha = if (hidden) 0f else 1f
            rootView?.alpha = alpha
            edgeGlowView?.alpha = alpha
            aimReticleView?.alpha = alpha
            confirmOverlayView?.alpha = alpha
        }
    }

    fun dismiss() {
        showRequested = false
        latestSnapshot = null
        pendingConfirmation?.complete(ConfirmationOutcome.CANCELLED)
        pendingConfirmation = null
        pendingConfirmationDestructive = false
        mainHandler.post {
            val wasShowing = isShowing
            isShowing = false
            snapAnimator?.cancel()
            snapAnimator = null
            dotPulseAnimator?.cancel()
            dotPulseAnimator = null
            dismissConfirmationCardLocked()
            removeEdgeGlowLocked()
            aimReticleView?.let { v ->
                v.stopAnimation()
                try { activeWm?.removeView(v) } catch (_: Throwable) {}
            }
            aimReticleView = null

            if (wasShowing) {
                try {
                    rootView?.let { activeWm?.removeView(it) }
                } catch (_: Throwable) {}
            }
            clearViewRefsLocked()
            pillHasAttached = false
            pillDetachedUnexpectedly = false
            isExpanded = false
        }
    }

    private fun phaseColor(phase: AgentPhase, pal: SkyPilotPalette.Scheme): Int = when (phase) {
        AgentPhase.LISTENING -> pal.primary.argb()
        AgentPhase.THINKING, AgentPhase.CONNECTING, AgentPhase.RECONNECTING -> pal.beacon.argb()
        AgentPhase.ACTING -> pal.runway.argb()
        AgentPhase.SPEAKING -> pal.contrail.argb()
        AgentPhase.ERROR -> pal.antiCollision.argb()
        AgentPhase.IDLE -> pal.text2.argb()
    }

    /**
     * Button with an integrated linear hold-to-confirm fill bar and crisp 200ms snap-back on early release.
     */
    private class HoldFillButtonView(
        context: Context,
        private val baseColor: Int,
        private val fillColor: Int,
        private val labelColor: Int,
        private val filledLabelColor: Int,
        private val cornerRadiusPx: Float,
        private val label: String
    ) : View(context) {
        private var progress = 0f
        private var snapAnimator: ValueAnimator? = null
        private val rect = RectF()
        private val clipPath = Path()
        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = baseColor
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
            isFakeBoldText = true
        }

        fun currentProgress(): Float = progress

        fun setProgress(value: Float) {
            progress = value.coerceIn(0f, 1f)
            invalidate()
        }

        fun cancelSnapBack() {
            snapAnimator?.cancel()
            snapAnimator = null
        }

        fun snapBackToZero(reducedMotion: Boolean) {
            cancelSnapBack()
            if (reducedMotion || progress <= 0.01f) {
                progress = 0f
                invalidate()
                return
            }
            snapAnimator = ValueAnimator.ofFloat(progress, 0f).apply {
                duration = 200L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            rect.set(0f, 0f, w, h)
            clipPath.reset()
            clipPath.addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRect(0f, 0f, w, h, basePaint)
            if (progress > 0f) {
                val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
                if (isRtl) {
                    canvas.drawRect(w * (1f - progress), 0f, w, h, fillPaint)
                } else {
                    canvas.drawRect(0f, 0f, w * progress, h, fillPaint)
                }
            }
            val fm = textPaint.fontMetrics
            val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
            textPaint.color = if (progress >= 0.45f) filledLabelColor else labelColor
            canvas.drawText(label, w / 2f, baseline, textPaint)
            canvas.restore()
        }
    }

    private class PlanStepBadgeView(
        context: Context,
        private val status: PlanStep.Status,
        pal: SkyPilotPalette.Scheme
    ) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = pal.onRunway.argb()
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.primary.argb()
        }
        private val checkPath = Path()

        init {
            val density = resources.displayMetrics.density
            background = when (status) {
                PlanStep.Status.DONE -> GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(pal.runway.argb())
                }
                PlanStep.Status.ACTIVE -> GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(pal.primary.withAlpha(48))
                    setStroke((1.5f * density).toInt().coerceAtLeast(1), pal.primary.argb())
                }
                PlanStep.Status.PENDING -> GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke((1.4f * density).toInt().coerceAtLeast(1), pal.outline.argb())
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            when (status) {
                PlanStep.Status.DONE -> {
                    strokePaint.strokeWidth = w * 0.14f
                    checkPath.reset()
                    checkPath.moveTo(w * 0.26f, h * 0.52f)
                    checkPath.lineTo(w * 0.44f, h * 0.70f)
                    checkPath.lineTo(w * 0.76f, h * 0.32f)
                    canvas.drawPath(checkPath, strokePaint)
                }
                PlanStep.Status.ACTIVE -> {
                    canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.22f, dotPaint)
                }
                PlanStep.Status.PENDING -> Unit
            }
        }
    }

    private class EdgeGlowOverlayView(context: Context, initialAccent: Int) : View(context) {
        private var accentColor = initialAccent
        private var pulseAlpha = 0.62f
        private var sweepAngle = 0f
        private val rect = RectF()
        private var cornerRadiusPx = 68f

        private val shaderMatrix = Matrix()
        private var cachedSweepShader: SweepGradient? = null
        private var cachedW = 0
        private var cachedH = 0
        private var cachedColor = 0
        private var reducedMotionCached = isReducedMotion(context)

        private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4200L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                sweepAngle = it.animatedValue as Float
                val s = kotlin.math.sin(Math.toRadians(sweepAngle.toDouble())).toFloat()
                pulseAlpha = 0.44f + 0.28f * ((s + 1f) * 0.5f)
                invalidate()
            }
        }

        private fun rebuildShaderIfNeeded(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            if (cachedSweepShader != null && cachedW == w && cachedH == h && cachedColor == accentColor) {
                return
            }
            val r = Color.red(accentColor)
            val g = Color.green(accentColor)
            val b = Color.blue(accentColor)
            val secondary = Color.argb(200, (r + 45).coerceAtMost(255), (g + 40).coerceAtMost(255), (b + 30).coerceAtMost(255))
            val primary = Color.argb(240, r, g, b)
            val faint = Color.argb(72, r, g, b)
            val shader = SweepGradient(
                w / 2f,
                h / 2f,
                intArrayOf(primary, faint, secondary, faint, primary),
                null
            )
            cachedSweepShader = shader
            cachedW = w
            cachedH = h
            cachedColor = accentColor
            outerPaint.shader = shader
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuildShaderIfNeeded(w, h)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            reducedMotionCached = isReducedMotion(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.let { r ->
                    if (r > 0) cornerRadiusPx = r.toFloat()
                }
            }
            if (visibility == VISIBLE && !reducedMotionCached && !animator.isStarted) {
                animator.start()
            }
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        fun setPhaseColor(color: Int, active: Boolean) {
            accentColor = color
            reducedMotionCached = isReducedMotion(context)
            rebuildShaderIfNeeded(width, height)
            visibility = if (active) VISIBLE else GONE
            if (active && !reducedMotionCached) {
                if (!animator.isStarted) animator.start()
            } else {
                animator.cancel()
                pulseAlpha = 0.62f
                sweepAngle = 0f
            }
            invalidate()
        }

        fun stopAnimation() {
            animator.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            rebuildShaderIfNeeded(width, height)

            val density = resources.displayMetrics.density
            val strokeOuter = 7.5f * density
            val strokeInner = 2.2f * density
            val reduced = reducedMotionCached

            outerPaint.strokeWidth = strokeOuter
            outerPaint.alpha = if (reduced) 165 else (pulseAlpha * 230f).toInt().coerceIn(0, 255)
            cachedSweepShader?.let { shader ->
                if (reduced) {
                    shaderMatrix.reset()
                } else {
                    shaderMatrix.setRotate(sweepAngle, w * 0.5f, h * 0.5f)
                }
                shader.setLocalMatrix(shaderMatrix)
            }

            innerPaint.strokeWidth = strokeInner
            innerPaint.color = accentColor
            innerPaint.alpha = if (reduced) 185 else (pulseAlpha * 230f).toInt().coerceIn(0, 255)

            rect.set(strokeOuter / 2f, strokeOuter / 2f, w - strokeOuter / 2f, h - strokeOuter / 2f)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, outerPaint)
            rect.set(strokeInner / 2f + 2f, strokeInner / 2f + 2f, w - strokeInner / 2f - 2f, h - strokeInner / 2f - 2f)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, innerPaint)
        }
    }

    private class AimReticleOverlayView(
        context: Context,
        initialRingColor: Int,
        initialDotColor: Int
    ) : View(context) {
        private var mode = 0
        private var tx = 0f
        private var ty = 0f
        private var sx = 0f
        private var sy = 0f
        private var progress = 1f
        private var anim: ValueAnimator? = null
        private val hideHandler = Handler(Looper.getMainLooper())
        private val clearRunnable = Runnable {
            mode = 0
            invalidate()
        }

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = initialRingColor
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = initialDotColor
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        fun setColors(ringColor: Int, dotColor: Int) {
            ringPaint.color = ringColor
            dotPaint.color = dotColor
        }

        fun triggerTapReticle(x: Float, y: Float, @Suppress("UNUSED_PARAMETER") label: String) {
            mode = 1
            tx = x
            ty = y
            startAnim(420L)
        }

        fun triggerSwipeTrail(x1: Float, y1: Float, x2: Float, y2: Float) {
            mode = 2
            sx = x1
            sy = y1
            tx = x2
            ty = y2
            val dCol = dotPaint.color
            val rCol = ringPaint.color
            trailPaint.shader = LinearGradient(
                sx, sy, tx, ty,
                Color.argb(30, Color.red(dCol), Color.green(dCol), Color.blue(dCol)),
                Color.argb(235, Color.red(rCol), Color.green(rCol), Color.blue(rCol)),
                Shader.TileMode.CLAMP
            )
            startAnim(460L)
        }

        private fun startAnim(dur: Long) {
            anim?.cancel()
            hideHandler.removeCallbacks(clearRunnable)
            if (isReducedMotion(context)) {
                progress = 0.5f
                invalidate()
                hideHandler.postDelayed(clearRunnable, 240L)
                return
            }
            progress = 0f
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dur
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    if (progress >= 0.99f) mode = 0
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimation() {
            anim?.cancel()
            anim = null
            hideHandler.removeCallbacks(clearRunnable)
            mode = 0
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (mode == 0) return
            val d = resources.displayMetrics.density
            val fade = (1f - progress).coerceIn(0f, 1f)
            if (mode == 1) {
                val radius = if (progress < 0.45f) {
                    (36f - 20f * (progress / 0.45f)) * d
                } else {
                    (16f + 26f * ((progress - 0.45f) / 0.55f)) * d
                }
                ringPaint.strokeWidth = 3f * d
                ringPaint.alpha = (fade * 240).toInt()
                canvas.drawCircle(tx, ty, radius, ringPaint)

                dotPaint.alpha = (fade * 255).toInt()
                canvas.drawCircle(tx, ty, 6f * d, dotPaint)
            } else if (mode == 2) {
                val curX = sx + (tx - sx) * progress
                val curY = sy + (ty - sy) * progress
                trailPaint.strokeWidth = 5f * d
                trailPaint.alpha = (fade * 245).toInt()
                canvas.drawLine(sx, sy, curX, curY, trailPaint)
                dotPaint.alpha = (fade * 255).toInt()
                canvas.drawCircle(curX, curY, 8f * d, dotPaint)
            }
        }
    }

    companion object {
        private val APPROVE_PATTERNS = listOf(
            "نعم", "أجل", "اجل", "أكيد", "اكيد", "أكد", "اكد", "موافق", "أرسل", "ارسل",
            "واخا", "أه", "اه", "yes", "confirm", "send", "oui"
        ).map { word ->
            Regex("(?<!\\p{L})${Regex.escape(word)}(?!\\p{L})", RegexOption.IGNORE_CASE)
        }

        private val CANCEL_PATTERNS = listOf(
            "لا", "ألغ", "الغ", "إلغاء", "الغاء", "توقف", "وقف", "بلاش",
            "no", "cancel", "stop", "non"
        ).map { word ->
            Regex("(?<!\\p{L})${Regex.escape(word)}(?!\\p{L})", RegexOption.IGNORE_CASE)
        }

        fun matchConfirmationSpeech(transcript: String): ConfirmationOutcome? {
            val t = transcript.trim().lowercase(Locale.ROOT)
            if (t.isEmpty()) return null
            if (CANCEL_PATTERNS.any { it.containsMatchIn(t) }) {
                return ConfirmationOutcome.CANCELLED
            }
            if (APPROVE_PATTERNS.any { it.containsMatchIn(t) }) {
                return ConfirmationOutcome.APPROVED_VOICE
            }
            return null
        }

        private fun isReducedMotion(context: Context): Boolean {
            return try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) == 0f
            } catch (_: Throwable) {
                false
            }
        }
    }
}
