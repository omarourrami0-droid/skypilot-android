package com.skypilot.agent.control

/** Puts the screenfuls of a scrolled page together: what stays (title bar, bottom bar) appears once, what overlaps is not doubled. */
class PageText {
    private val lines = ArrayList<String>()
    private var last: List<String> = emptyList()

    /** Returns true when the page brought something new. */
    fun add(page: List<String>): Boolean {
        if (last.isEmpty()) {
            lines.addAll(page)
            last = page
            return page.isNotEmpty()
        }
        if (page == last) return false
        val shortest = minOf(last.size, page.size)
        val head = (0 until shortest).takeWhile { last[it] == page[it] }.size
        val foot = (0 until shortest - head).takeWhile { last[last.size - 1 - it] == page[page.size - 1 - it] }.size
        val before = last.subList(head, last.size - foot)
        val now = page.subList(head, page.size - foot)
        val overlap = (minOf(before.size, now.size) downTo 1).firstOrNull { k -> before.subList(before.size - k, before.size) == now.subList(0, k) } ?: 0
        val fresh = now.drop(overlap)
        // The bottom bar was written after the first screenful: new lines belong before it.
        if (foot > 0 && lines.size >= foot && lines.subList(lines.size - foot, lines.size) == page.subList(page.size - foot, page.size)) {
            lines.addAll(lines.size - foot, fresh)
        } else {
            lines.addAll(fresh)
        }
        last = page
        return fresh.isNotEmpty()
    }

    fun text(limit: Int): String = lines.joinToString("\n").take(limit)
}
