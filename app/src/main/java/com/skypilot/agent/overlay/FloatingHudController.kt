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
import android.util.Log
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
import com.skypilot.agent.config.ScreenPrivacy
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.ui.PointerMood
import com.skypilot.agent.i18n.verbs
import com.skypilot.agent.i18n.DeckCopy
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
 *   1. The bar: the character on its state colour, what SkyPilot does, the step, and a permanent stop button,
 *      velocity-first magnetic edge snapping (PathInterpolator 0.32,0.72,0,1 / 280ms), and expandable drawer
 *      holding Mic/Vision controls, plan steps, caption, and Open App.
 *   2. A solid line around the screen while SkyPilot is in control.
 *   3. The travelling pointer that shows every tap and swipe.
 *   4. Confirmation sheet from the bottom edge, over a 40% scrim (instant tap for standard actions; 1.0s linear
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
    private val onEmergencyStop: () -> Unit,
    private val onTakeOver: () -> Unit = {},
    private val onCarryOn: () -> Unit = {}
) {

    /** The bar is always dark: it must stand out on any app, light or dark. */
    private val barPalette: SkyPilotPalette.Scheme = SkyPilotPalette.Dark

    private fun palette(): SkyPilotPalette.Scheme = SkyPilotPalette.forDark(isDarkThemeProvider())

    private fun TextView.readex(weight: Int) {
        typeface = try {
            context.resources.getFont(R.font.readex_pro)
        } catch (_: android.content.res.Resources.NotFoundException) {
            return
        }
        fontVariationSettings = "'wght' $weight"
    }

    enum class ConfirmationOutcome { APPROVED_TOUCH, APPROVED_VOICE, CANCELLED, TIMED_OUT, NOT_SHOWN }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val drawerInterpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    private val easeOutInterpolator = PathInterpolator(0.23f, 1f, 0.32f, 1f)

    private var activeWm: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillDrawable: GradientDrawable? = null
    private var statusText: TextView? = null
    private var stepText: TextView? = null
    private var pointerView: PointerView? = null
    private var pointerField: View? = null
    private var takeOverChip: TextView? = null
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

    private var edgeGlowView: EdgeGlowOverlayView? = null
    private var aimReticleView: TravellingPointerView? = null
    private var confirmOverlayView: View? = null
    private var confirmTimer: CountDownTimer? = null
    private var confirmHoldRunnable: Runnable? = null

    private data class HudSnapshot(
        val phase: AgentPhase,
        val banner: String,
        val isMuted: Boolean,
        val isVisionOn: Boolean,
        val liveCaption: String,
        val planSteps: List<PlanStep>,
        val stepLine: String = "",
        val needsUser: Boolean = false,
        val handedOver: Boolean = false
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

    /**
     * Never reuse a cached manager: when Android restarts the accessibility service, the old one keeps a dead window
     * token and every overlay, including the confirmation card, silently fails to appear.
     */
    private fun windowManagerOf(ctx: Context): WindowManager =
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { activeWm = it }

    /** Windows of a replaced accessibility service are gone from the screen while their views still say "attached". */
    private fun isHostedByLiveService(view: View): Boolean =
        view.context === (resolveOverlayHost()?.first ?: view.context)

    private fun isPillAlive(): Boolean {
        val rv = rootView ?: return false
        if (!isHostedByLiveService(rv)) return false
        return !pillDetachedUnexpectedly && (!pillHasAttached || rv.isAttachedToWindow)
    }

    private fun isEdgeGlowAlive(): Boolean {
        val gv = edgeGlowView ?: return false
        if (!isHostedByLiveService(gv)) return false
        return !edgeGlowDetachedUnexpectedly && (!edgeGlowHasAttached || gv.isAttachedToWindow)
    }

    private fun cleanupDeadOverlaysLocked() {
        snapAnimator?.cancel()
        snapAnimator = null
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
        statusText = null
        stepText = null
        barLabels = null
        barOpen = false
        pointerView = null
        pointerField = null
        takeOverChip = null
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

    private var travelMs = 210L
    private var smallBar = true

    /** Small bar only: touched by the user, so the text and the stop button are shown for a few seconds. */
    private var barOpen = false
    private var barLabels: View? = null
    private val closeBar = Runnable {
        barOpen = false
        layoutBarLocked()
    }

    /** Shows only the round character, or the whole bar when it was touched or when the user has something to decide. */
    private fun layoutBarLocked() {
        val s = latestSnapshot
        val open = !smallBar || barOpen || isExpanded || s?.handedOver == true
        val visibility = if (open) View.VISIBLE else View.GONE
        if (barLabels?.visibility == visibility) return
        barLabels?.visibility = visibility
        stopContainer?.visibility = visibility
        rootView?.post { clampPillToSafeBoundsLocked(snapToEdge = true) }
    }

    private var aside = 0
    private val comeBack = Runnable { applyAsideLocked(false) }

    /** While SkyPilot touches the screen its bar must not catch the touch: it lets it through and steps back visually. */
    private fun setAside(on: Boolean) {
        mainHandler.post {
            aside = (aside + if (on) 1 else -1).coerceAtLeast(0)
            mainHandler.removeCallbacks(comeBack)
            if (aside > 0) applyAsideLocked(true) else mainHandler.postDelayed(comeBack, 160L)
        }
    }

    /** True once the window manager has seen the change, two frames after it was asked for. */
    @Volatile
    private var stoodAside = false

    private fun barBounds(): android.graphics.Rect? {
        val bar = rootView?.takeIf { it.isAttachedToWindow && it.visibility == View.VISIBLE } ?: return null
        val at = IntArray(2)
        bar.getLocationOnScreen(at)
        return android.graphics.Rect(at[0] - 12, at[1] - 12, at[0] + bar.width + 12, at[1] + bar.height + 12)
    }

    private fun applyAsideLocked(on: Boolean) {
        if (!on) stoodAside = false
        else android.view.Choreographer.getInstance().let { frames -> frames.postFrameCallback { frames.postFrameCallback { if (aside > 0) stoodAside = true } } }
        val root = rootView ?: return
        val params = pillParams ?: return
        if (!root.isAttachedToWindow) return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (on) params.flags or flag else params.flags and flag.inv()
        root.alpha = if (on) 0.35f else 1f
        if (flags == params.flags) return
        params.flags = flags
        try {
            activeWm?.updateViewLayout(root, params)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Bar is gone: ${e.message}")
        }
    }

    fun configureVisuals(edgeGlow: Boolean, aimReticle: Boolean, pointerTravelMs: Long = 210L, small: Boolean = true) {
        travelMs = pointerTravelMs
        smallBar = small
        SkyPilotAccessibilityService.overlayYield = ::setAside
        SkyPilotAccessibilityService.overlayBounds = ::barBounds
        SkyPilotAccessibilityService.overlayStoodAside = { stoodAside }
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
            windowManagerOf(ctx)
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
        val pal = barPalette
        pillDrawable?.setColor(pal.canvas.argb())
        statusText?.setTextColor(pal.text.argb())
        stepText?.setTextColor(pal.text2.argb())
        drawerDividerView?.setBackgroundColor(pal.hairline.argb())
        drawerCaptionText?.setTextColor(pal.text2.argb())
        drawerOpenChip?.setTextColor(pal.text.argb())
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun buildAndAttachPillLocked(ctx: Context, winType: Int) {
        val wm = activeWm ?: return
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)
        val pal = barPalette
        val copy = DeckCopy.forCode(str.langCode)

        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(32).toFloat()
            setColor(pal.canvas.argb())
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

        // [character on its field colour] [what it does / step] [stop, or carry on after a take-over]
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (smallBar) 52 else 64)
            setPadding(dp(if (smallBar) 5 else 8), 0, dp(if (smallBar) 5 else 6), 0)
        }
        val field = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.go.argb())
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(if (smallBar) 42 else 48), dp(if (smallBar) 42 else 48))
        }
        val figure = PointerView(ctx, fill = Color.WHITE, line = pal.onGo.argb(), tail = pal.hold.argb()).apply {
            layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
        }
        field.addView(figure)

        val label = TextView(ctx).apply {
            text = fd.appName
            setTextColor(pal.text.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            readex(500)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val stepTv = TextView(ctx).apply {
            setTextColor(pal.text2.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            readex(400)
            maxLines = 1
            visibility = View.GONE
        }
        val labels = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(84)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12); marginEnd = dp(8) }
            addView(label)
            addView(stepTv)
        }
        label.maxWidth = dp(170)
        stepTv.maxWidth = dp(170)

        val stopDisc = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.hold.argb())
            }
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
        }
        val stopIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_hud_stop)
            setColorFilter(pal.onHold.argb())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(11)
            setPadding(pad, pad, pad, pad)
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
        }
        stopDisc.addView(stopIcon)

        val stopBox = FrameLayout(ctx).apply {
            contentDescription = fd.killSwitchDesc
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            addView(stopDisc)
            setOnClickListener {
                if (latestSnapshot?.handedOver == true) {
                    it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    onCarryOn()
                } else {
                    it.performHapticFeedback(HapticFeedbackConstants.REJECT)
                    onEmergencyStop()
                }
            }
        }

        topRow.addView(field)
        topRow.addView(labels)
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
                readex(500)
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
            readex(400)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            text = str.hudTapToOpen
        }
        val openChip = TextView(ctx).apply {
            text = str.hudOpenAppBtn
            setTextColor(pal.text.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            readex(600)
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
        val takeOver = TextView(ctx).apply {
            text = copy.takeOver
            setTextColor(pal.onGo.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            readex(600)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(pal.go.argb())
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(8) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                isExpanded = false
                setDrawerExpandedLocked(drawer, false)
                onTakeOver()
            }
        }
        drawer.addView(divider)
        drawer.addView(takeOver)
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
                        mainHandler.removeCallbacks(closeBar)
                        if (smallBar && !barOpen) {
                            barOpen = true
                        } else {
                            isExpanded = !isExpanded
                            setDrawerExpandedLocked(drawer, isExpanded)
                        }
                        layoutBarLocked()
                        if (!isExpanded) mainHandler.postDelayed(closeBar, 4_000L)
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
            statusText = label
            barLabels = labels
            stepText = stepTv
            pointerView = figure
            pointerField = field
            takeOverChip = takeOver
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
        } catch (t: Throwable) {
            Log.w(TAG, "Floating pill could not be shown", t)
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
        val wm = windowManagerOf(ctx)
        if (edgeGlowView != null && isEdgeGlowAlive()) return
        edgeGlowView?.let { v ->
            v.stopAnimation()
            try { wm.removeView(v) } catch (_: Throwable) {}
        }
        edgeGlowView = null
        edgeGlowHasAttached = false
        edgeGlowDetachedUnexpectedly = false

        val glow = EdgeGlowOverlayView(ctx, barPalette.go.argb())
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
        } catch (t: Throwable) {
            Log.w(TAG, "Edge glow could not be shown", t)
        }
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
        planSteps: List<PlanStep> = emptyList(),
        stepLine: String = "",
        needsUser: Boolean = false,
        handedOver: Boolean = false
    ) {
        val snapshot = HudSnapshot(phase, banner, isMuted, isVisionOn, liveCaption, planSteps, stepLine, needsUser, handedOver)
        latestSnapshot = snapshot
        if (!isShowing && !showRequested) return
        mainHandler.post {
            if (!isShowing && !showRequested) return@post
            applySnapshotLocked(snapshot)
        }
    }

    private fun applySnapshotLocked(snapshot: HudSnapshot) {
        if (!isPillAlive()) {
            if (rootView != null) cleanupDeadOverlaysLocked()
            if (!showRequested) return
            val (ctx, winType) = resolveOverlayHost() ?: return
            windowManagerOf(ctx)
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
        val pal = barPalette
        applyThemeToPillLocked()

        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)
        val copy = DeckCopy.forCode(str.langCode)
        val fieldColor = when {
            snapshot.handedOver -> pal.surface3.argb()
            snapshot.needsUser -> pal.hold.argb()
            else -> pal.go.argb()
        }
        (pointerField?.background as? GradientDrawable)?.setColor(fieldColor)
        pointerView?.apply {
            fill = if (snapshot.handedOver) pal.go.argb() else Color.WHITE
            tail = if (snapshot.needsUser) pal.go.argb() else pal.hold.argb()
            mood = when {
                snapshot.handedOver -> PointerMood.RESTING
                snapshot.needsUser -> PointerMood.WAITING
                else -> PointerMood.of(snapshot.phase)
            }
        }
        rootView?.layoutDirection = if (str.isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        statusText?.text = when {
            snapshot.handedOver -> copy.yourTurn
            snapshot.phase == AgentPhase.LISTENING -> copy.listening
            else -> snapshot.banner.ifBlank { AppStrings.phaseLabel(snapshot.phase, str.langCode) }.trimEnd('.', '…')
        }
        stepText?.text = snapshot.stepLine
        stepText?.visibility = if (snapshot.stepLine.isBlank() || snapshot.handedOver) View.GONE else View.VISIBLE
        stopIconView?.setImageResource(if (snapshot.handedOver) R.drawable.ic_hud_play else R.drawable.ic_hud_stop)
        stopIconView?.setColorFilter(if (snapshot.handedOver) pal.onGo.argb() else pal.onHold.argb())
        (stopDiscView?.background as? GradientDrawable)?.setColor(if (snapshot.handedOver) pal.go.argb() else pal.hold.argb())
        stopContainer?.contentDescription = if (snapshot.handedOver) copy.carryOn else fd.killSwitchDesc
        takeOverChip?.text = copy.takeOver
        layoutBarLocked()
        takeOverChip?.visibility = if (snapshot.phase == AgentPhase.ACTING || snapshot.phase == AgentPhase.THINKING) View.VISIBLE else View.GONE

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

        aimReticleView?.working = !snapshot.handedOver && (snapshot.phase == AgentPhase.ACTING || snapshot.phase == AgentPhase.THINKING)
        edgeGlowView?.setPhaseColor(if (snapshot.needsUser) pal.hold.argb() else pal.go.argb(), active = snapshot.phase != AgentPhase.IDLE && !snapshot.handedOver)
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
            val wm = windowManagerOf(ctx)
            ensureAimLayerLocked(ctx, wm, winType)
            aimReticleView?.tapAt(xPx, yPx, travelMs)
        }
    }

    /** Guide mode: the pointer goes there and explains, without touching anything. */
    fun showMe(xPx: Float, yPx: Float, caption: String) {
        mainHandler.post {
            val (ctx, winType) = resolveOverlayHost() ?: return@post
            ensureAimLayerLocked(ctx, windowManagerOf(ctx), winType)
            aimReticleView?.pointAt(xPx, yPx, caption)
        }
    }

    fun showSwipeTrail(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (!aimReticleAllowed) return
        mainHandler.post {
            val (ctx, winType) = resolveOverlayHost() ?: return@post
            val wm = windowManagerOf(ctx)
            ensureAimLayerLocked(ctx, wm, winType)
            aimReticleView?.swipe(x1, y1, x2, y2)
        }
    }

    private fun ensureAimLayerLocked(ctx: Context, wm: WindowManager, winType: Int) {
        val current = aimReticleView
        if (current != null && current.isAttachedToWindow && isHostedByLiveService(current)) return
        aimReticleView?.let { v ->
            v.stopAnimation()
            try { wm.removeView(v) } catch (_: Throwable) {}
        }
        aimReticleView = null

        val v = TravellingPointerView(ctx)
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
        } catch (t: Throwable) {
            Log.w(TAG, "Travelling pointer could not be shown", t)
        }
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
        timeoutMs: Long = 20_000L,
        toolName: String = ""
    ): ConfirmationOutcome {
        val deferred = CompletableDeferred<ConfirmationOutcome>()
        pendingConfirmation = deferred
        pendingConfirmationDestructive = destructive
        mainHandler.post {
            showConfirmationCardLocked(titleArabic, summaryArabic, destructive, timeoutMs, deferred, toolName)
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

    fun cancelPendingConfirmation() {
        pendingConfirmation?.complete(ConfirmationOutcome.CANCELLED)
    }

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
        deferred: CompletableDeferred<ConfirmationOutcome>,
        toolName: String
    ) {
        dismissConfirmationCardLocked()
        val (ctx, winType) = resolveOverlayHost() ?: run {
            deferred.complete(ConfirmationOutcome.NOT_SHOWN)
            return
        }
        val wm = windowManagerOf(ctx)
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val reducedMotion = isReducedMotion(ctx)
        val pal = palette()
        val str = AppStrings.forCode(uiLanguageProvider())
        val fd = FlightDeckStrings.forCode(str.langCode)
        val (yes, no) = DeckCopy.forCode(str.langCode).verbs(toolName)

        // Check isTouchExplorationEnabled (NOT isEnabled, since SkyPilot itself is an accessibility service).
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val touchExplorationActive = am?.isTouchExplorationEnabled == true
        val requireHold = destructive && !touchExplorationActive

        val corner = dp(34).toFloat()
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
            setColor(pal.hold.argb())
        }
        val navBar = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (str.isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = cardBg
            setPadding(dp(24), dp(22), dp(24), dp(20) + navBar)
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val titleTv = TextView(ctx).apply {
            text = titleText
            setTextColor(pal.onHold.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            readex(600)
            setPadding(0, 0, dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val figure = PointerView(ctx, fill = Color.WHITE, line = pal.onHold.argb(), tail = pal.go.argb()).apply {
            mood = PointerMood.WAITING
            layoutParams = LinearLayout.LayoutParams(dp(92), dp(92))
        }
        headerRow.addView(titleTv)
        headerRow.addView(figure)

        // The exact content, never shortened: what cannot be read cannot be approved.
        val bodyTv = TextView(ctx).apply {
            text = summaryText
            setTextColor(0xFF14181A.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            readex(400)
            setLineSpacing(0f, 1.2f)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val bodyScroll = object : android.widget.ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec((resources.displayMetrics.heightPixels * 0.36f).toInt(), MeasureSpec.AT_MOST))
        }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
            }
            addView(bodyTv)
        }
        val countdownTv = TextView(ctx).apply {
            text = "${timeoutMs / 1000}"
            setTextColor(pal.onHold.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            readex(500)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(12))
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cancelBtn = TextView(ctx).apply {
            text = no
            gravity = Gravity.CENTER
            minimumHeight = dp(56)
            filterTouchesWhenObscured = true
            setTextColor(pal.onHold.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            readex(600)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(pal.onHold.withAlpha(36))
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply {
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

        val allowButtonView = HoldFillButtonView(
            context = ctx,
            baseColor = if (requireHold) pal.onHold.withAlpha(150) else pal.onHold.argb(),
            fillColor = pal.onHold.argb(),
            labelColor = Color.WHITE,
            filledLabelColor = Color.WHITE,
            cornerRadiusPx = dp(28).toFloat(),
            label = if (requireHold) fd.holdToConfirm else yes
        ).apply {
            contentDescription = if (requireHold) fd.holdToConfirm else yes
            isClickable = true
            isFocusable = true
            filterTouchesWhenObscured = true
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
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
        container.addView(bodyScroll)
        container.addView(countdownTv)
        container.addView(btnRow)

        val scrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(102, 0, 0, 0)) // 40% scrim
            addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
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
                ScreenPrivacy.secureFlag(serviceContext),
            PixelFormat.TRANSLUCENT
        )

        try {
            try {
                wm.addView(scrim, params)
            } catch (e: RuntimeException) {
                if (!Settings.canDrawOverlays(serviceContext)) throw e
                Log.w(TAG, "Confirmation card refused by the accessibility overlay, using the app overlay", e)
                params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                windowManagerOf(serviceContext).addView(scrim, params)
            }
            confirmOverlayView = scrim
            if (!reducedMotion) {
                scrim.alpha = 0f
                container.translationY = dp(120).toFloat()
                scrim.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(easeOutInterpolator)
                    .start()
                container.animate()
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(easeOutInterpolator)
                    .start()
            }
            confirmTimer = object : CountDownTimer(timeoutMs, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    countdownTv.text = "${(millisUntilFinished / 1000L) + 1}"
                }

                override fun onFinish() {
                    if (deferred.isActive) {
                        deferred.complete(ConfirmationOutcome.TIMED_OUT)
                    }
                }
            }.start()
        } catch (t: Throwable) {
            Log.e(TAG, "Confirmation card could not be shown", t)
            deferred.complete(ConfirmationOutcome.NOT_SHOWN)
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
        SkyPilotAccessibilityService.overlayYield = null
        SkyPilotAccessibilityService.overlayBounds = null
        SkyPilotAccessibilityService.overlayStoodAside = null
        mainHandler.removeCallbacks(closeBar)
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

    /** A solid line around the screen: lime while SkyPilot is in control, orange while it waits for the user. */
    private class EdgeGlowOverlayView(context: Context, initialAccent: Int) : View(context) {
        private val rect = RectF()
        private var cornerRadiusPx = 68f
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f * context.resources.displayMetrics.density
            color = initialAccent
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.let { r ->
                    if (r > 0) cornerRadiusPx = r.toFloat()
                }
            }
        }

        fun setPhaseColor(color: Int, active: Boolean) {
            line.color = color
            visibility = if (active) VISIBLE else GONE
            invalidate()
        }

        fun stopAnimation() = Unit

        override fun onDraw(canvas: Canvas) {
            val half = line.strokeWidth / 2f
            rect.set(half, half, width - half, height - half)
            canvas.drawRoundRect(rect, cornerRadiusPx - half, cornerRadiusPx - half, line)
        }
    }

    companion object {
        private const val TAG = "SkyPilotHud"

        private val APPROVE_WORDS = setOf(
            "نعم", "أجل", "اجل", "أكيد", "اكيد", "أكد", "اكد", "موافق", "أرسل", "ارسل", "أرسلها", "ارسلها",
            "واخا", "أه", "اه", "yes", "yeah", "yep", "ok", "okay", "confirm", "confirmed", "approve", "send",
            "oui", "confirme", "envoie", "envoyer"
        )

        /** Words that may surround an approval without changing it. */
        private val NEUTRAL_WORDS = setOf(
            "please", "it", "now", "go", "ahead", "sure", "the", "message", "that", "this", "just",
            "من", "فضلك", "الآن", "الان", "الرسالة", "عفاك", "دابا", "ها",
            "le", "la", "les", "maintenant", "svp", "s'il", "te", "vous", "plaît", "plait", "message"
        )

        private val CANCEL_WORDS = setOf(
            "لا", "ألغ", "الغ", "إلغاء", "الغاء", "توقف", "وقف", "بلاش", "ما", "ليس", "مش", "ماشي", "انتظر", "استنى",
            "no", "not", "never", "cancel", "stop", "wait", "don't", "dont", "nope",
            "non", "ne", "pas", "annule", "annuler", "attends", "arrête", "arrete"
        )

        /** Darija negates by wrapping the verb: "ماتسيفطش" means "do not send". */
        private val DARIJA_NEGATION = Regex("^ما?\\p{L}{2,}ش$")
        private val WORD = Regex("[\\p{L}\\p{M}']+")

        /**
         * Approves only when the whole utterance is an approval. "Don't send it" contains "send", and an unclear answer
         * must leave the card waiting instead of sending something.
         */
        fun matchConfirmationSpeech(transcript: String): ConfirmationOutcome? {
            val words = WORD.findAll(transcript.lowercase(Locale.ROOT).replace('’', '\'')).map { it.value }.toList()
            return when {
                words.isEmpty() -> null
                words.any { it in CANCEL_WORDS || DARIJA_NEGATION.matches(it) } -> ConfirmationOutcome.CANCELLED
                words.any { it in APPROVE_WORDS } && words.all { it in APPROVE_WORDS || it in NEUTRAL_WORDS } ->
                    ConfirmationOutcome.APPROVED_VOICE
                else -> null
            }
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
