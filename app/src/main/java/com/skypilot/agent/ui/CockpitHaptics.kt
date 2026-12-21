package com.skypilot.agent.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Purposeful haptics on top of `View.performHapticFeedback`, because the Compose BOM in use only
 * exposes two `HapticFeedbackType`s. Each call names the meaning of the moment, not the motor pattern.
 * minSdk is 30, so CONFIRM / REJECT / GESTURE_* are always available; API 34 adds segment and toggle ticks.
 */
@Stable
class CockpitHaptics internal constructor(private val view: View) {

    /** A session or command starts (orb start, send, allow). */
    fun confirm() = perform(HapticFeedbackConstants.CONFIRM)

    /** A session stops by the user's hand. */
    fun stop() = perform(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
    )

    /** A refusal or kill switch. */
    fun reject() = perform(HapticFeedbackConstants.REJECT)

    /** An ordinary tap on a control. */
    fun tap() = perform(HapticFeedbackConstants.CONTEXT_CLICK)

    /** A sliding thumb lands on a new segment. */
    fun segmentTick() = perform(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
    )

    /** A switch turns on or off. */
    fun toggle(on: Boolean) = perform(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
    )

    private fun perform(constant: Int) {
        view.performHapticFeedback(constant)
    }
}

@Composable
fun rememberCockpitHaptics(): CockpitHaptics {
    val view = LocalView.current
    return remember(view) { CockpitHaptics(view) }
}
