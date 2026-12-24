package com.skypilot.agent.control

/**
 * Puts the screenfuls of a scrolled page together: what stays (title bar, bottom bar) appears once, what overlaps is not doubled.
 * Chats are often built upside down: going "on" in them brings older messages, which belong above what is there already.
 */
class PageText {
    private val head = ArrayList<String>()
    private val body = ArrayList<String>()
    private val foot = ArrayList<String>()
    private var last: List<String> = emptyList()
    private var upwards = false

    /** Returns true when the page brought something new. */
    fun add(page: List<String>): Boolean {
        if (last.isEmpty()) {
            body.addAll(page)
            last = page
            return page.isNotEmpty()
        }
        if (page == last) return false
        val shortest = minOf(last.size, page.size)
        val top = (0 until shortest).takeWhile { last[it] == page[it] }.size
        val bottom = (0 until shortest - top).takeWhile { last[last.size - 1 - it] == page[page.size - 1 - it] }.size
        if (head.isEmpty() && foot.isEmpty() && body == last) {
            // Only the second screenful shows which lines belong to the frame.
            head.addAll(last.take(top))
            foot.addAll(last.takeLast(bottom))
            body.clear()
            body.addAll(last.subList(top, last.size - bottom))
        }
        val now = page.subList(top, page.size - bottom)
        val before = last.subList(top, last.size - bottom)
        val most = minOf(before.size, now.size)
        val below = (most downTo 1).firstOrNull { k -> before.takeLast(k) == now.take(k) } ?: 0
        val above = (most downTo 1).firstOrNull { k -> before.take(k) == now.takeLast(k) } ?: 0
        if (below != above) upwards = above > below
        val fresh = if (upwards) now.dropLast(above) else now.drop(below)
        if (upwards) body.addAll(0, fresh) else body.addAll(fresh)
        last = page
        return fresh.isNotEmpty()
    }

    fun text(limit: Int): String = (head + body + foot).joinToString("\n").take(limit)
}
