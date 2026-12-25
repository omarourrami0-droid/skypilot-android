package com.skypilot.agent.accessibility

import kotlin.math.abs

/**
 * What a number or a label means on the screen as it is now. A number of an earlier screen once pressed "Save" after the editor had
 * closed and opened a menu instead, and "Search" where the bin had taken its place. No Android calls, so every rule is unit-tested.
 */
object LiveTarget {
    private const val NEAR_X = 22
    private const val NEAR_Y = 12

    /** The element of [live] that [target] of the [old] screen stands for, or null when nobody can tell. */
    fun pick(old: List<UiElement>, live: List<UiElement>, target: UiElement): UiElement? {
        val same = live.filter { alike(target, it) }
        same.filter { near(target, it) }.minByOrNull { abs(it.normCenterX - target.normCenterX) + abs(it.normCenterY - target.normCenterY) }?.let { return it }
        // A row that shows a clock, a price or a percentage has other words every second, but it is the same row.
        val ticking = steady(target.primaryLabel())
        if (ticking.contains('#')) {
            fun sameRow(e: UiElement) = e.viewId == target.viewId && e.className == target.className && steady(e.primaryLabel()) == ticking
            if (old.count(::sameRow) == 1) live.singleOrNull { near(target, it) && sameRow(it) }?.let { return it }
        }
        // It has moved. With several "Follow" buttons the one that is left belongs to somebody else, so it must have been the only one before, too.
        if (target.isUnnamedIcon()) return null
        return same.singleOrNull()?.takeIf { old.count { o -> alike(target, o) } == 1 }
    }

    /** The control at the same place, whatever it is called or shows by now. */
    fun sameControl(before: UiElement, live: List<UiElement>): UiElement? =
        live.firstOrNull { it.viewId == before.viewId && it.className == before.className && near(before, it) }

    private fun steady(label: String) = UiTreeExtractor.normalizeSearchText(label).replace(Regex("\\d+(?:[:.,]\\d+)+|\\d+\\s*%|\\d+\\s*(?:s|sec|min|h)\\b"), "#")

    /** Number [n] of [inOrder]. 0 is often only filled in for "the one": then a button comes before a heading with the same words. */
    fun number(n: Int, inOrder: List<UiElement>): UiElement? = if (n == 0) inOrder.firstOrNull { it.clickable } ?: inOrder.firstOrNull() else inOrder.getOrNull(n)

    /** Whether something that was chosen before is still there and no longer chosen. */
    fun letGo(before: List<UiElement>, after: List<UiElement>): Boolean =
        before.any { b -> (b.selected || b.checked == true) && sameControl(b, after)?.let { !it.selected && it.checked != true } == true }

    /**
     * The best matches as a person counts them: from top to bottom, those in the list before those in a toolbar, and a button and
     * the words on it as one.
     */
    fun inReadingOrder(found: List<UiElement>): List<UiElement> {
        val best = found.maxOfOrNull { it.matchScore } ?: return emptyList()
        val kept = ArrayList<UiElement>()
        found.filter { it.matchScore == best }.sortedByDescending { it.clickable }.forEach { el -> if (kept.none { oneInside(it, el) }) kept.add(el) }
        return kept.sortedWith(compareByDescending<UiElement> { it.inList }.thenBy { it.normTop }.thenBy { it.normLeft })
    }

    private fun near(a: UiElement, b: UiElement) = abs(a.normCenterX - b.normCenterX) <= NEAR_X && abs(a.normCenterY - b.normCenterY) <= NEAR_Y

    private fun oneInside(a: UiElement, b: UiElement) = holds(a, b) || holds(b, a)

    private fun holds(a: UiElement, b: UiElement) = b.normCenterX in a.normLeft..a.normRight && b.normCenterY in a.normTop..a.normBottom

    /** What a field holds changes while it is filled in, a button's words do not. */
    private fun alike(a: UiElement, b: UiElement): Boolean = a.viewId == b.viewId && a.className == b.className && a.editable == b.editable &&
        (if (a.editable) a.hint == b.hint else UiTreeExtractor.normalizeSearchText(a.primaryLabel()) == UiTreeExtractor.normalizeSearchText(b.primaryLabel()))
}
