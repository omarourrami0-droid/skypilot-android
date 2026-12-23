package com.skypilot.agent.control

import com.skypilot.agent.config.TrustLevel

/**
 * Several touches in one step, without asking the model in between: calculator keys, or a control that fades away again before
 * the next answer would arrive.
 *
 * It is never a way around a question. A button that would send, pay, delete or allow something ends the sequence, at every
 * trust level, and has to be touched on its own.
 *
 * It also keeps time. A model cannot count three seconds, because every answer takes a different time; the phone measures from
 * one touch to the next.
 */
object TapSequence {

    const val MAX = 12
    private const val MAX_WAIT_MS = 30_000L
    private const val GAP_MS = 50L
    private const val NOTICE_MS = 450L
    private const val FIRST_NOTICE_MS = 150L
    private const val APPEAR_MS = 900L
    private const val POLL_MS = 90L

    /** The last look before a timed touch happens this long ahead, so that looking can never delay the touch. */
    private const val READY_MS = 600L
    private const val PREPARE_MS = 260L

    /** What the model can do about a video window in the way. */
    const val MOVE_IT = "Drag that window to a free place with swipe (see floating_window in screen_now), then try again."

    sealed interface Step {
        data class Label(val text: String) : Step
        data class Point(val x: Int, val y: Int) : Step

        /** Time from the touch before to the touch after it. */
        data class Wait(val ms: Long) : Step
    }

    data class Parsed(val steps: List<Step>, val problem: String?)

    /** What a step stands for at this moment. [x] and [y] are pixels. */
    data class Target(val label: String, val resId: String, val x: Int, val y: Int, val covered: Boolean = false)

    /** [waits]: how long each wait really was, from touch to touch. */
    data class Report(val done: List<String>, val why: String? = null, val needsOwner: Boolean = false, val waits: List<Long> = emptyList(), val again: List<String> = emptyList())

    /** The phone, as far as a sequence needs it. */
    /** PRESSED: the app reported a press. CHANGED: it did not, but the screen moved, so the touch may well have arrived. */
    enum class Notice { PRESSED, CHANGED, NOTHING }

    interface Hands {
        /** The app in front, or an empty string while a protected app is visible. */
        fun app(): String
        fun find(step: Step): Target?
        fun now(): Long

        /** Touches at the time [at], or at once if that has passed. Returns when it really happened, or null if it was not accepted. */
        suspend fun touch(target: Target, at: Long): Long?
        suspend fun pause(ms: Long)

        /** What came of the touch made [at], as soon as it is known, or NOTHING after [within] ms. */
        suspend fun noticed(at: Long, within: Long): Notice
    }

    private val waitRegex = Regex("""^wait\s+(\d+(?:[.,]\d+)?)\s*(?:s|sec|seconds?)?$""", RegexOption.IGNORE_CASE)

    /** "3|4|×|@500,300|wait 3|=": labels, places in 0..1000 behind an @, and waits in seconds. */
    fun parse(raw: String): Parsed {
        val parts = raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val steps = parts.map { part ->
            waitRegex.find(part)?.let { return@map Step.Wait((it.groupValues[1].replace(',', '.').toDouble() * 1000).toLong()) }
            if (!part.startsWith("@")) return@map Step.Label(part)
            val xy = part.drop(1).split(',').map { it.trim().toIntOrNull() }
            if (xy.size != 2 || xy.any { it == null || it !in 0..1000 }) {
                return Parsed(emptyList(), "'$part' is not a place. Write @x,y with both numbers in 0..1000.")
            }
            Step.Point(xy[0]!!, xy[1]!!)
        }
        val touches = steps.count { it !is Step.Wait }
        val problem = when {
            touches < 2 -> "A sequence needs at least two touches separated by '|'. Use tap_text or tap for a single touch."
            touches > MAX -> "At most $MAX touches in one sequence. Look at the screen after the first part."
            steps.first() is Step.Wait || steps.last() is Step.Wait -> "A wait belongs between two touches."
            steps.sumOf { (it as? Step.Wait)?.ms ?: 0L } > MAX_WAIT_MS -> "At most ${MAX_WAIT_MS / 1000} seconds of waiting in one sequence. Use set_timer for longer times."
            else -> null
        }
        return Parsed(if (problem == null) steps else emptyList(), problem)
    }

    /** The writing that was not there before, longest first and at most four of it: usually the result of what was pressed. */
    fun appeared(before: List<String>, after: List<String>): List<String> =
        (after - before.toSet()).distinct().sortedByDescending { it.length }.take(4).map { it.take(80) }

    /** One short line for the owner: the labels, the seconds, and a dot for a bare place. */
    fun preview(raw: String): String =
        raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ") { part ->
            waitRegex.find(part)?.let { "${it.groupValues[1]}s" } ?: if (part.startsWith("@")) "•" else part
        }

    /** A touch and the time that has to pass between the one before and this one; 0 means as soon as possible. */
    private class Touch(val step: Step, val waitMs: Long)

    /** The seconds of a plain "start, wait, stop", the only case that says something about an app's clock. */
    fun soleWait(steps: List<Step>): Long? = steps.takeIf { it.size == 3 }?.get(1)?.let { it as? Step.Wait }?.ms

    private fun touchesOf(steps: List<Step>): List<Touch> {
        val out = ArrayList<Touch>(steps.size)
        var wait = 0L
        for (step in steps) {
            if (step is Step.Wait) wait += step.ms else { out += Touch(step, wait); wait = 0L }
        }
        return out
    }

    /** [lag]: how much later than a touch this app starts its clock, see [ClockLag]. */
    suspend fun run(steps: List<Step>, hands: Hands, lag: Long = 0L): Report {
        val touches = touchesOf(steps)
        val app = hands.app()
        // One yes from the owner covers one touch in a banking or password app, never a row of them.
        if (app.isEmpty()) return Report(emptyList(), "No sequence on a protected screen. Touch one thing at a time.", needsOwner = true)
        // Everything is checked before the first touch, because half a calculation is worse than none.
        touches.forEachIndexed { i, touch ->
            val target = hands.find(touch.step)
            if (target == null) {
                if (!mayAppearLater(i, touches)) {
                    return Report(emptyList(), "${name(touch.step)} is not on the screen, so nothing was touched. If an earlier touch brings it up, put 'wait 1' before it.")
                }
            } else {
                refuse(target, touch.step, app)?.let { return it }
            }
        }
        val done = ArrayList<String>(touches.size)
        val waits = ArrayList<Long>()
        val again = ArrayList<String>()
        var speaks = false // this app reports presses
        var last = 0L
        touches.forEachIndexed { i, touch ->
            val due = when {
                i > 0 && touch.waitMs > 0 -> last + touch.waitMs + lag
                // The touch that starts a clock is prepared the same way as the one that stops it, or it would come later than it says.
                touches.getOrNull(i + 1)?.waitMs?.let { it > 0 } == true -> hands.now() + PREPARE_MS
                else -> 0L
            }
            val timed = i > 0 && touch.waitMs > 0
            if (i > 0) hands.pause(if (timed) (due - READY_MS - hands.now()).coerceAtLeast(0) else GAP_MS)
            var target = hands.find(touch.step)
            val giveUp = maxOf(hands.now(), due) + APPEAR_MS
            while (target == null && mayAppearLater(i, touches) && hands.now() < giveUp) {
                hands.pause(POLL_MS)
                target = hands.find(touch.step)
            }
            if (hands.app() != app) return Report(done, "Another app or a protected screen came to the front.", waits = waits)
            if (target == null) return Report(done, "${name(touch.step)} is not on the screen any more.", waits = waits)
            refuse(target, touch.step, app)?.let { return it.copy(done = done, waits = waits) }
            val at = hands.touch(target, due) ?: return Report(done, "Android did not accept the touch on ${name(touch.step)}.", waits = waits)
            if (timed) waits += at - last
            last = at
            // Once in a while a busy phone loses a touch, and one missing digit spoils the whole calculation. Only an app that reported
            // the presses before can tell, and nothing that belongs to a measured time is ever pressed twice.
            val measured = timed || touches.getOrNull(i + 1)?.waitMs?.let { it > 0 } == true
            if (!measured) {
                val notice = hands.noticed(at, if (speaks) NOTICE_MS else FIRST_NOTICE_MS)
                if (notice == Notice.PRESSED) speaks = true
                if (notice == Notice.NOTHING && speaks && touch.step is Step.Label && hands.app() == app) {
                    hands.find(touch.step)?.takeIf { it == target }?.let {
                        hands.touch(it, 0L)?.let { t -> last = t; again += target.label.ifEmpty { name(touch.step) }; hands.noticed(t, NOTICE_MS) }
                    }
                }
            }
            done += target.label.ifEmpty { name(touch.step) }
        }
        return Report(done, waits = waits, again = again)
    }

    /** The second of a pair, and anything behind a wait: an earlier touch may bring it up. */
    private fun mayAppearLater(index: Int, touches: List<Touch>) = index > 0 && (touches.size == 2 || touches[index].waitMs > 0)

    private fun refuse(target: Target, step: Step, app: String): Report? = when {
        target.covered -> Report(emptyList(), "${name(step)} is hidden by a floating window and was not touched. $MOVE_IT")
        // Asked at the careful level on purpose: with full authority a single touch may send, but never one inside a sequence.
        SafetyGuard.evaluateTapTarget(target.label, target.resId, app, TrustLevel.INTERACTIVE).decision != SafetyGuard.DecisionType.ALLOW -> Report(
            emptyList(),
            "'${target.label.ifBlank { name(step) }}' may not be part of a sequence. Touch it on its own with tap_text, so that the owner can be asked.",
            needsOwner = true
        )
        else -> null
    }

    private fun name(step: Step): String = when (step) {
        is Step.Label -> "'${step.text}'"
        is Step.Point -> "@${step.x},${step.y}"
        is Step.Wait -> "wait"
    }
}
