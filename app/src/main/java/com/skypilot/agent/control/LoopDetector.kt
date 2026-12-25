package com.skypilot.agent.control

/**
 * Multi-pattern loop detector combining (action signature + screen structuralHash)
 * over a sliding window of recent steps:
 * - Detects exact repeated actions on an unchanged screen
 * - Detects A -> B -> A -> B oscillation cycles
 * - Detects 4+ different taps on a completely frozen screen
 * Escalates in 2 stages: HINT_ALTERNATIVE first, then PAUSE_ASK_USER.
 */
class LoopDetector(private val windowSize: Int = 8) {

    enum class Status { OK, HINT_ALTERNATIVE, PAUSE_ASK_USER }

    data class Verdict(
        val status: Status,
        val message: String = ""
    )

    private data class StepRecord(
        val tool: String,
        val argsKey: String,
        val screenHash: Int
    )

    private val history = ArrayDeque<StepRecord>(windowSize + 2)
    private var hintIssuedCount = 0
    private var cleanChangingSteps = 0
    private var lastScreenHash = 0
    private var lastOpenAppKey = ""
    private var consecutiveOpenAppCount = 0
    private var sameTarget = 0
    private val recentTools = ArrayDeque<String>()
    private var lastTool = ""
    private var lastArgs = ""

    private val guardedTools = setOf(
        "tap", "tap_element", "tap_text", "tap_sequence", "double_tap", "long_press",
        "swipe", "set_slider", "scroll", "type_text", "press_key"
    )

    fun reset() {
        history.clear()
        hintIssuedCount = 0
        cleanChangingSteps = 0
        lastScreenHash = 0
        lastOpenAppKey = ""
        consecutiveOpenAppCount = 0
        sameTarget = 0
        recentTools.clear()
    }

    private companion object {
        /** High enough for a volume or number button that is really meant to be pressed several times. */
        const val SAME_TARGET_LIMIT = 8
    }

    fun recordAndEvaluate(
        tool: String,
        argsKey: String,
        screenHash: Int,
        elementCount: Int = -1
    ): Verdict {
        // From one app to the other and back, with nothing done in either: the way on is unknown, and changing apps will not show it.
        if (tool !in setOf("update_plan", "report_result")) {
            recentTools.addLast(if (tool == "open_app") "open_app:" + argsKey.trim().lowercase() else tool)
            while (recentTools.size > 7) recentTools.removeFirst()
            val opened = recentTools.filter { it.startsWith("open_app:") }
            if (tool == "open_app" && opened.size >= 5 && opened.distinct().size <= 3) {
                recentTools.clear()
                return escalate("You go back and forth between apps without doing anything in them. Stay in the one where the next part has to be done and look for the way there: its menus, its settings, a long press, its search.", screenHash)
            }
        }
        if (tool == "open_app") {
            val normalizedKey = argsKey.trim().lowercase()
            if (normalizedKey.isNotEmpty() && normalizedKey == lastOpenAppKey) {
                consecutiveOpenAppCount++
                if (consecutiveOpenAppCount >= 2) {
                    return escalate(
                        "App ($argsKey) was just opened $consecutiveOpenAppCount times in a row. Interact with the app directly or inspect the screenshot instead of calling open_app again.",
                        screenHash
                    )
                }
            } else {
                lastOpenAppKey = normalizedKey
                consecutiveOpenAppCount = 1
                hintIssuedCount = 0
                cleanChangingSteps = 0
            }
            return Verdict(Status.OK)
        }

        // Any other tool breaks consecutive open_app repetition tracking
        lastOpenAppKey = ""
        consecutiveOpenAppCount = 0

        if (tool !in guardedTools) {
            // Non-navigation tools or direct shortcuts break visual loops
            if (tool in setOf("open_url", "whatsapp_send", "toggle_setting", "open_settings_page")) {
                hintIssuedCount = 0
                cleanChangingSteps = 0
            }
            return Verdict(Status.OK)
        }

        val current = StepRecord(tool, argsKey, screenHash)
        history.addLast(current)
        while (history.size > windowSize) history.removeFirst()

        val list = history.toList()
        val n = list.size

        // Pattern 1: Same exact action on same unchanged screen repeated 3 times
        val exactSameCount = list.takeLast(3).count {
            it.tool == current.tool && it.argsKey == current.argsKey && it.screenHash == current.screenHash
        }
        if (exactSameCount >= 3) {
            return escalate("Identical action ($tool) repeated 3 times without changing the screen.", screenHash)
        }

        // Pattern 1b: the same target again and again. A video or an animation makes every screen look new, so do not ask the screen.
        sameTarget = if (tool == lastTool && argsKey == lastArgs) sameTarget + 1 else 1
        lastTool = tool
        lastArgs = argsKey
        if (sameTarget >= SAME_TARGET_LIMIT && tool !in setOf("swipe", "set_slider", "scroll")) {
            sameTarget = 0
            return escalate("The same $tool was done $SAME_TARGET_LIMIT times in a row.", screenHash)
        }

        // Pattern 1c: the same switch on, off, on, off. Each touch does change the screen, and tells somebody about a like that is gone again.
        if (n >= 4) {
            val last = list.takeLast(4)
            if (last.all { it.tool == tool && it.argsKey == argsKey } && tool in setOf("tap", "tap_element", "tap_text") &&
                last[0].screenHash == last[2].screenHash && last[1].screenHash == last[3].screenHash && last[0].screenHash != last[1].screenHash
            ) return escalate("The same $tool switches something on and off again. Look at its state (selected, checked) and leave it as it was asked for.", screenHash)
        }

        // Pattern 2: Oscillation A -> B -> A -> B on unchanged screen hashes
        if (n >= 4) {
            val a1 = list[n - 4]
            val b1 = list[n - 3]
            val a2 = list[n - 2]
            val b2 = list[n - 1]
            val sameA = a1.tool == a2.tool && a1.argsKey == a2.argsKey
            val sameB = b1.tool == b2.tool && b1.argsKey == b2.argsKey
            val diffAB = !(a1.tool == b1.tool && a1.argsKey == b1.argsKey)
            val sameScreen = a1.screenHash == a2.screenHash && b1.screenHash == b2.screenHash && a1.screenHash != 0
            if (sameA && sameB && diffAB && sameScreen) {
                return escalate("Oscillation loop detected (${a1.tool} <-> ${b1.tool}).", screenHash)
            }
        }

        // Pattern 3: Consecutive UI interactions on an identical unchanged screen hash.
        // Canvas/game screens with <= 4 a11y nodes legitimately keep a static structuralHash across distinct moves,
        // so allow up to 6 distinct interactions there while keeping the strict 4-step threshold on normal UI screens.
        val frozenThreshold = if (elementCount in 0..4) 7 else 4
        if (n >= frozenThreshold && screenHash != 0) {
            val recent = list.takeLast(frozenThreshold)
            if (recent.all { it.screenHash == screenHash }) {
                return escalate("$frozenThreshold consecutive UI interactions produced no screen change.", screenHash)
            }
        }

        if (screenHash != 0 && lastScreenHash != 0 && screenHash != lastScreenHash) {
            cleanChangingSteps++
            if (cleanChangingSteps >= 3) {
                hintIssuedCount = 0
                cleanChangingSteps = 0
            }
        } else {
            cleanChangingSteps = 0
        }
        lastScreenHash = screenHash

        return Verdict(Status.OK)
    }

    private fun escalate(reason: String, screenHash: Int): Verdict {
        cleanChangingSteps = 0
        lastScreenHash = screenHash
        hintIssuedCount++
        return if (hintIssuedCount == 1) {
            Verdict(
                Status.HINT_ALTERNATIVE,
                "$reason Try a completely different route: scroll, press back, use a direct shortcut tool, or call see_screen."
            )
        } else {
            Verdict(
                Status.PAUSE_ASK_USER,
                "Stopped to avoid an infinite loop ($reason). Briefly explain the obstacle to the user and ask how they want to proceed."
            )
        }
    }
}
