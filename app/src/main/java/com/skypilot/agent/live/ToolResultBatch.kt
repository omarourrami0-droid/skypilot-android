package com.skypilot.agent.live

/**
 * Holds tool results until every call the model has made so far is finished, then releases them together.
 *
 * A model often asks for several steps at once ("7", "×", "8", "="). Answering after the first one makes it continue
 * from a picture that is already outdated: it asked for the remaining steps a second time and got 448 instead of 56.
 */
class ToolResultBatch {
    private var waiting = 0
    private val finished = ArrayList<ToolCallOutcome>()

    /** Returns how many calls are now open. */
    @Synchronized
    fun received(): Int = ++waiting

    /** Returns the results to send now; empty while other calls are still open. */
    @Synchronized
    fun finished(outcome: ToolCallOutcome): List<ToolCallOutcome> {
        finished.add(outcome)
        if (waiting > 0) waiting--
        if (waiting > 0) return emptyList()
        // Only the newest picture shows the screen as it is now.
        val newest = finished.indexOfLast { it.inlineJpegBytes != null }
        val batch = finished.mapIndexed { i, o ->
            if (i == newest || o.inlineJpegBytes == null) o
            else o.copy(inlineJpegBytes = null, resultJson = o.resultJson.put("screenshot_attached", false))
        }
        finished.clear()
        return batch
    }

    @Synchronized
    fun reset() {
        waiting = 0
        finished.clear()
    }
}
