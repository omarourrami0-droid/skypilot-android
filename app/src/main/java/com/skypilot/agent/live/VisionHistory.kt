package com.skypilot.agent.live

import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps a REST chat history valid while it is shortened. Both the Anthropic and OpenAI formats reject a request whose
 * tool results have no matching tool call (or the reverse), so whole exchanges are dropped, never single messages.
 */
object VisionHistory {
    const val SCREEN_UPDATE_TEXT = "Updated screen after tool execution:"
    private const val IMAGE_PLACEHOLDER = "[previous screen frame omitted]"

    fun trim(history: MutableList<JSONObject>, maxItems: Int, maxImages: Int = 2) {
        while (history.size > maxItems) {
            val nextTurn = (1 until history.size).firstOrNull { isUserRequest(history[it]) }
            if (nextTurn != null) {
                history.subList(0, nextTurn).clear()
                continue
            }
            // One long task: keep its request and drop the oldest call together with its results.
            val calls = history.indices.filter { history[it].optString("role") == "assistant" }
            if (calls.size < 2) break
            history.subList(calls[0], calls[1]).clear()
        }
        pruneImages(history, maxImages)
    }

    /** After a cancelled turn, removes the last tool call if any of its results never arrived. */
    fun dropUnansweredCalls(history: MutableList<JSONObject>) {
        val last = history.indexOfLast { it.optString("role") == "assistant" }
        if (last < 0) return
        val asked = callIds(history[last])
        if (asked.isEmpty()) return
        val answered = history.drop(last + 1).flatMap { answeredIds(it) }.toSet()
        if (!answered.containsAll(asked)) history.subList(last, history.size).clear()
    }

    /** True for a message the user wrote, as opposed to tool results or a screenshot sent after a tool. */
    fun isUserRequest(message: JSONObject): Boolean {
        if (message.optString("role") != "user") return false
        val parts = message.optJSONArray("content") ?: return true
        return parts.objects().none {
            it.optString("type") == "tool_result" || it.optString("text") == SCREEN_UPDATE_TEXT
        }
    }

    private fun callIds(message: JSONObject): Set<String> {
        val anthropic = message.optJSONArray("content")?.objects().orEmpty()
            .filter { it.optString("type") == "tool_use" }.map { it.optString("id") }
        val openAi = message.optJSONArray("tool_calls")?.objects().orEmpty().map { it.optString("id") }
        return (anthropic + openAi).toSet()
    }

    private fun answeredIds(message: JSONObject): List<String> =
        if (message.optString("role") == "tool") listOf(message.optString("tool_call_id"))
        else message.optJSONArray("content")?.objects().orEmpty()
            .filter { it.optString("type") == "tool_result" }.map { it.optString("tool_use_id") }

    private fun pruneImages(history: List<JSONObject>, maxImages: Int) {
        var kept = 0
        fun prune(parts: JSONArray): JSONArray {
            val out = ArrayDeque<JSONObject>()
            for (part in parts.objects().asReversed()) {
                when (part.optString("type")) {
                    "image", "image_url" -> if (++kept <= maxImages) out.addFirst(part)
                    "tool_result" -> {
                        part.optJSONArray("content")?.let { part.put("content", prune(it)) }
                        out.addFirst(part)
                    }
                    else -> out.addFirst(part)
                }
            }
            if (out.isEmpty()) out.add(JSONObject().put("type", "text").put("text", IMAGE_PLACEHOLDER))
            return JSONArray(out.toList())
        }
        for (message in history.asReversed()) {
            message.optJSONArray("content")?.let { message.put("content", prune(it)) }
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
