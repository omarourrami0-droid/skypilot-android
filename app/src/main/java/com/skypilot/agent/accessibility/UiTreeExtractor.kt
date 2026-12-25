package com.skypilot.agent.accessibility

import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

/** Longest label the model gets of one element. */
private const val LABEL_LENGTH = 200

data class UiElement(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val hint: String,
    val className: String,
    val viewId: String,
    val boundsPx: Rect,
    val normCenterX: Int,
    val normCenterY: Int,
    val normLeft: Int,
    val normTop: Int,
    val normRight: Int,
    val normBottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
    val isPassword: Boolean,
    /** The window it belongs to, to know what lies on top of it. */
    val windowId: Int = -1,
    /** Where a slider stands, 0 to 100; null for everything that is no slider. */
    val sliderPercent: Int? = null,
    /** Chosen or switched on, as the app itself says it: a filled star, a marked row, the open tab. */
    val selected: Boolean = false,
    /** Greyed out: pressing it does nothing. */
    val disabled: Boolean = false
) {
    /** The control itself, where a caller needs to ask it again. Not part of what makes two elements equal. */
    var node: AccessibilityNodeInfo? = null

    /** How well its words fit a search, without any bonus, and whether it lies in something that scrolls. */
    var matchScore: Int = 0
    var inList: Boolean = false

    /** Asks the control itself, which takes milliseconds where searching the screen takes a tenth of a second. */
    fun isStillThere(): Boolean {
        val n = node ?: return false
        return try {
            val now = Rect()
            n.refresh() && n.isVisibleToUser && !UiTreeExtractor.isUnderCovered(n) && n.text?.toString()?.trim().orEmpty() == text &&
                n.contentDescription?.toString()?.trim().orEmpty() == contentDesc && now.also { n.getBoundsInScreen(it) } == boundsPx
        } catch (_: Throwable) {
            false
        }
    }

    fun primaryLabel(): String = when {
        text.isNotBlank() -> text
        contentDesc.isNotBlank() -> contentDesc
        hint.isNotBlank() -> hint
        viewId.isNotBlank() -> viewId.substringAfterLast('/')
        else -> className.substringAfterLast('.')
    }

    /** Cut words have to look cut: an address that simply ended after 80 characters was completed from imagination. */
    private fun shownLabel(): String = primaryLabel().let { if (it.length <= LABEL_LENGTH) it else it.take(LABEL_LENGTH - 1) + "…" }

    /** An icon drawn as a letter of a private font, or with no words at all: nothing but the picture tells what it does. */
    fun isUnnamedIcon(): Boolean = clickable && !editable && viewId.isBlank() &&
        (text + contentDesc + hint).codePoints().allMatch { Character.isWhitespace(it) || Character.getType(it) == Character.PRIVATE_USE.toInt() }

    fun semanticKey(): String = "${viewId.substringAfterLast('/')}|${primaryLabel().take(40)}|${normCenterX / 20},${normCenterY / 20}"

    /**
     * Clamps the element bounds inside the visible screen viewport before taking the center,
     * preventing off-screen taps on partially scrolled items or overhanging containers.
     */
    fun safeTapPoint(screenWidth: Int, screenHeight: Int): Pair<Int, Int> =
        UiTreeExtractor.clampTapCoords(boundsPx.left, boundsPx.top, boundsPx.right, boundsPx.bottom, screenWidth, screenHeight)

    fun toCompactJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", shownLabel())
        if (isUnnamedIcon()) put("unnamed_icon", true)
        put("x", normCenterX)
        put("y", normCenterY)
        if (clickable) put("clickable", true)
        if (editable) put("editable", true)
        if (checked != null) put("checked", checked)
        if (selected) put("selected", true)
        if (disabled) put("disabled", true)
        if (sliderPercent != null) put("slider_percent", sliderPercent)
        if (focused) put("focused", true)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", shownLabel())
        if (isUnnamedIcon()) put("unnamed_icon", true)
        if (text.isNotBlank() && text != primaryLabel()) put("text", text.take(LABEL_LENGTH))
        if (contentDesc.isNotBlank() && contentDesc != primaryLabel()) put("desc", contentDesc.take(80))
        if (viewId.isNotBlank()) put("res", viewId.substringAfterLast('/').take(48))
        put("type", className.substringAfterLast('.'))
        put("x", normCenterX)
        put("y", normCenterY)
        put("bounds", "[$normLeft,$normTop,$normRight,$normBottom]")
        if (clickable) put("clickable", true)
        if (editable) put("editable", true)
        if (scrollable) put("scrollable", true)
        if (checked != null) put("checked", checked)
        if (selected) put("selected", true)
        if (disabled) put("disabled", true)
        if (sliderPercent != null) put("slider_percent", sliderPercent)
        if (focused) put("focused", true)
        if (isPassword) put("password", true)
    }
}

data class ScreenSnapshot(
    val epoch: Long,
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val elements: List<UiElement>,
    val structuralHash: Int,
    val sensitiveRectsPx: List<Rect> = emptyList()
) {
    /** Drops what lies under the open keyboard (a tap there would press a key), keeping the navigation bar. */
    fun withoutCovered(keyboard: Rect): ScreenSnapshot = copy(
        elements = elements.filterNot {
            it.normCenterY < 950 && it.normCenterY * screenHeight / 1000 in keyboard.top..keyboard.bottom
        },
        structuralHash = structuralHash * 31 + 1
    )

    /** True when the app on screen exposes no named control: only system bars and edge handles are left. */
    fun controlsUnreadable(): Boolean = elements.none {
        it.normTop > 40 && it.normBottom < 935 && (it.text.isNotBlank() || it.contentDesc.isNotBlank())
    }

    /** What the focused (or only) text field holds; null when it is empty, a password, or not certain which one. */
    fun typedInput(): String? {
        val fields = elements.filter { it.editable && !it.isPassword }
        val field = fields.firstOrNull { it.focused } ?: fields.singleOrNull() ?: return null
        return field.text.takeIf { it.isNotBlank() && it != field.hint }?.take(200)
    }

    fun toSummaryJson(): JSONObject = JSONObject().apply {
        put("epoch", epoch)
        put("app_package", packageName)
        put("screen_px", "${screenWidth}x${screenHeight}")
        put("element_count", elements.size)
        val arr = JSONArray()
        elements.forEach { arr.put(it.toJson()) }
        put("elements", arr)
    }

    /**
     * Compact diff payload when staying within the same app package.
     * ALWAYS includes the complete, up-to-date `elements` ID table (using compact entries
     * for unchanged items) so element IDs NEVER drift after layout updates!
     */
    fun toDiffJson(previous: ScreenSnapshot?): JSONObject {
        if (previous == null || previous.packageName != packageName) {
            return toSummaryJson()
        }
        val prevKeys = previous.elements.map { it.semanticKey() }.toHashSet()
        val currKeys = elements.map { it.semanticKey() }.toHashSet()
        val added = elements.filter { it.semanticKey() !in prevKeys }
        val removedCount = previous.elements.count { it.semanticKey() !in currKeys }

        // If >50% of the screen changed or the screen is small, send full summary
        if (added.size > (elements.size * 0.5f) || elements.size <= 32) {
            return toSummaryJson()
        }

        val addedIdSet = added.map { it.id }.toHashSet()
        val allArr = JSONArray()
        elements.forEach { el ->
            allArr.put(if (el.id in addedIdSet) el.toJson() else el.toCompactJson())
        }

        val addedIds = JSONArray()
        added.forEach { addedIds.put(it.id) }

        return JSONObject().apply {
            put("epoch", epoch)
            put("app_package", packageName)
            put("screen_px", "${screenWidth}x${screenHeight}")
            put("diff_mode", true)
            put("screen_changed", structuralHash != previous.structuralHash)
            put("element_count", elements.size)
            put("removed_count", removedCount)
            put("added_ids", addedIds)
            put("elements", allArr)
        }
    }
}

object UiTreeExtractor {

    private const val MAX_ELEMENTS = 128
    private const val MIN_SEEN_PX = 14
    private const val WEB_PAGE = "android.webkit.WebView"

    /**
     * Web pages that lie under another one. Some apps keep every page they have opened on a pile, and the phone reports all of them as
     * visible: the products of a shop's home page were touched through the cart that covered it. Found anew with every snapshot.
     */
    @Volatile
    var covered: Set<AccessibilityNodeInfo> = emptySet()
        private set

    fun isCovered(node: AccessibilityNodeInfo): Boolean = covered.isNotEmpty() && node.className == WEB_PAGE && node in covered

    /** Whether [node] lies somewhere in a covered page. */
    fun isUnderCovered(node: AccessibilityNodeInfo): Boolean = covered.isNotEmpty() && generateSequence(node) { it.parent }.take(40).any(::isCovered)

    /** Looks for covered pages without reading any of them, for callers that do not take a snapshot. */
    fun renewCovered(root: AccessibilityNodeInfo) {
        val pages = ArrayList<AccessibilityNodeInfo>(2)
        var looked = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 34 || looked++ > 900 || !node.isVisibleToUser) return
            if (node.className == WEB_PAGE) { pages.add(node); return }
            for (i in 0 until node.childCount) (try { node.getChild(i) } catch (_: IllegalStateException) { null })?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        covered = if (pages.size > 1) coveredAmong(pages) else emptySet()
    }

    private fun coveredAmong(pages: List<AccessibilityNodeInfo>): Set<AccessibilityNodeInfo> {
        class Page(val node: AccessibilityNodeInfo) {
            val area = Rect().also { node.getBoundsInScreen(it) }
            val order = generateSequence(node) { it.parent }.take(40).map { it.drawingOrder }.toList().asReversed()
        }
        val all = pages.map { Page(it) }
        return all.filter { low -> all.any { high -> high !== low && high.node.windowId == low.node.windowId && liesAbove(high.order, low.order) && covers(high.area, low.area) } }.map { it.node }.toSet()
    }

    /** Compares the way from the window down to two views of the same window: where they part, the one drawn later lies on top. */
    fun liesAbove(a: List<Int>, b: List<Int>): Boolean {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i] > b[i]
        return a.size > b.size
    }

    private fun covers(high: Rect, low: Rect): Boolean {
        val both = Rect(high)
        if (low.isEmpty || !both.intersect(low)) return false
        return both.width().toLong() * both.height() >= low.width().toLong() * low.height() * 4 / 5
    }
    private const val OWN_PACKAGE = "com.skypilot.agent"

    private val arabicDiacriticsRegex = Regex("[\\u064B-\\u065F\\u0670\\u0640]")
    private val multiSpaceRegex = Regex("\\s+")
    private val invisibleCharsRegex = Regex("[\\p{Cf}\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    private val confusableMap = mapOf(
        'а' to 'a', 'в' to 'b', 'е' to 'e', 'ё' to 'e', 'і' to 'i', 'ї' to 'i',
        'ј' to 'j', 'к' to 'k', 'м' to 'm', 'н' to 'h', 'о' to 'o', 'р' to 'p',
        'с' to 'c', 'т' to 't', 'у' to 'y', 'х' to 'x', 'ѕ' to 's', 'ԁ' to 'd',
        'ԛ' to 'q', 'ԝ' to 'w', 'һ' to 'h', 'ӏ' to 'l',
        'α' to 'a', 'β' to 'b', 'ε' to 'e', 'η' to 'n', 'ι' to 'i', 'κ' to 'k',
        'ν' to 'v', 'ο' to 'o', 'ρ' to 'p', 'τ' to 't', 'υ' to 'u', 'χ' to 'x',
        'ϲ' to 'c', 'ϳ' to 'j'
    )

    /**
     * Strips invisible BiDi / zero-width / format control characters and applies NFKC normalization
     * to untrusted UI strings before they reach the model or safety evaluators.
     */
    fun sanitizeUntrustedUiText(raw: String): String {
        if (raw.isEmpty()) return ""
        return java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace(invisibleCharsRegex, "")
            .trim()
    }

    /**
     * Normalizes NFKC + Arabic letters + invisible chars AND folds Cyrillic/Greek lookalike homoglyphs
     * ("Ѕеnd", "Рау") to Latin so UI spoofing cannot bypass risky-button safety checks.
     */
    fun foldConfusables(raw: String): String {
        val norm = normalizeSearchText(raw)
        if (norm.isEmpty()) return ""
        val sb = StringBuilder(norm.length)
        for (ch in norm) {
            sb.append(confusableMap[ch] ?: ch)
        }
        return sb.toString()
    }

    /**
     * Where to touch something that lies partly under floating windows, given as left, top, right, bottom: its middle when that
     * is free, else the middle of the widest free strip, or null when no finger-sized part of it is left.
     */
    fun freePoint(target: IntArray, covers: List<IntArray>, minStrip: Int): Pair<Int, Int>? {
        var free = target
        repeat(covers.size + 1) {
            val x = (free[0] + free[2]) / 2
            val y = (free[1] + free[3]) / 2
            val c = covers.firstOrNull { x >= it[0] && x < it[2] && y >= it[1] && y < it[3] } ?: return x to y
            free = listOf(
                intArrayOf(free[0], free[1], minOf(free[2], c[0]), free[3]),
                intArrayOf(maxOf(free[0], c[2]), free[1], free[2], free[3]),
                intArrayOf(free[0], free[1], free[2], minOf(free[3], c[1])),
                intArrayOf(free[0], maxOf(free[1], c[3]), free[2], free[3])
            ).maxBy { minOf(it[2] - it[0], it[3] - it[1]) }
            if (minOf(free[2] - free[0], free[3] - free[1]) < minStrip) return null
        }
        return null
    }

    fun clampTapCoords(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Int, Int> {
        val w = screenWidth.coerceAtLeast(16)
        val h = screenHeight.coerceAtLeast(16)
        val margin = 4
        val cl = left.coerceIn(margin, w - margin)
        val ct = top.coerceIn(margin, h - margin)
        val cr = right.coerceIn(margin, w - margin)
        val cb = bottom.coerceIn(margin, h - margin)
        val cx = if (cr > cl) (cl + cr) / 2 else ((left + right) / 2).coerceIn(margin, w - margin)
        val cy = if (cb > ct) (ct + cb) / 2 else ((top + bottom) / 2).coerceIn(margin, h - margin)
        return cx to cy
    }

    /**
     * Normalizes Arabic (strips harakat/tatweel, unifies alef/taa marbuta/yaa) and Latin text
     * for resilient semantic matching across buttons, chats, and board coordinates.
     */
    fun normalizeSearchText(raw: String): String {
        val cleaned = sanitizeUntrustedUiText(raw)
        if (cleaned.isBlank()) return ""
        val sb = StringBuilder(cleaned.length)
        for (ch in cleaned.lowercase()) {
            when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ة' -> sb.append('ه')
                'ى' -> sb.append('ي')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .replace(arabicDiacriticsRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /**
     * Scores how well a candidate node label matches a normalized query.
     * Returns 0 if no match, higher is better (100 = exact, 88 = word/token match, 70 = startsWith, 55 = contains).
     */
    fun labelMatchScore(candidateRaw: String, queryRaw: String, exact: Boolean = false): Int {
        val q = normalizeSearchText(queryRaw)
        val c = normalizeSearchText(candidateRaw)
        if (q.isEmpty() || c.isEmpty()) return 0
        if (c == q) return 100
        if (exact) return 0

        val tokens = c.split(' ', ',', '،', ':', ';', '/', '-', '_', '(', ')', '[', ']', '.', '|')
            .filter { it.isNotEmpty() }
        if (tokens.any { it == q }) return 88
        if (c.startsWith(q)) return 74

        // For short 2-char alphanumeric coordinates like "e7" or "a8", require token boundary so "a1" doesn't match "a10"
        if (q.length <= 2 && q.all { it.isLetterOrDigit() && it.code < 128 }) {
            return 0
        }
        if (c.contains(q)) return 58
        val qTokens = q.split(' ').filter { it.length >= 2 }
        if (qTokens.size >= 2 && qTokens.all { qt -> c.contains(qt) }) {
            return 52
        }
        return 0
    }

    /** A text field counts as a target only when its name matches; its content is merely what somebody typed. */
    fun matchBonus(editable: Boolean, clickable: Boolean, namedByItself: Boolean): Int = when {
        editable && !namedByItself -> -60
        clickable || editable -> 8
        else -> 0
    }

    /**
     * Searches the ENTIRE live visible Accessibility tree (no 128-element cap) for elements matching [query].
     * Ranked by match quality, interactivity, and compact bounds so exact buttons & board squares win.
     */
    fun findMatchingElements(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int,
        query: String,
        exact: Boolean = false,
        includeOwnPackage: Boolean = false
    ): List<UiElement> {
        val normQuery = normalizeSearchText(query)
        if (normQuery.isEmpty()) return emptyList()
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)

        val roots = collectVisibleRoots(windows, activeRoot, w, h, includeOwnPackage).first
        if (roots.isEmpty()) return emptyList()

        val scored = ArrayList<Pair<Int, UiElement>>()
        val seenKeys = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo, depth: Int, inList: Boolean, frame: Rect, hidden: Set<AccessibilityNodeInfo>, pages: MutableList<AccessibilityNodeInfo>?) {
            if (depth > 40 || !node.isVisibleToUser) return
            val isPage = node.className == WEB_PAGE
            if (isPage) {
                if (node in hidden) return
                pages?.add(node)
            }
            val full = scored.size >= 64
            if (full && (pages == null || isPage)) return

            val whole = Rect().also { node.getBoundsInScreen(it) }
            val rect = visiblePart(whole, frame)
            val inScreen = rect.width() > 4 && rect.height() > 4

            if (inScreen && !full) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val hint = node.hintText?.toString()?.trim().orEmpty()
                val viewId = node.viewIdResourceName.orEmpty()
                val resShort = viewId.substringAfterLast('/')

                val named = maxOf(labelMatchScore(text, normQuery, exact), labelMatchScore(desc, normQuery, exact), labelMatchScore(hint, normQuery, exact))
                val bestScore = maxOf(
                    labelMatchScore(text, normQuery, exact),
                    labelMatchScore(desc, normQuery, exact),
                    labelMatchScore(hint, normQuery, exact),
                    if (!exact && normQuery.length >= 3) labelMatchScore(resShort, normQuery, false) - 10 else 0
                )

                if (bestScore > 0) {
                    val isSensitiveField = isSensitiveNode(node)
                    val cx = ((rect.centerX().coerceIn(0, w) * 1000f) / w).toInt().coerceIn(0, 1000)
                    val cy = ((rect.centerY().coerceIn(0, h) * 1000f) / h).toInt().coerceIn(0, 1000)
                    val dedupKey = "${cx / 10}_${cy / 10}_${normalizeSearchText(text.ifBlank { desc }).take(28)}"
                    if (seenKeys.add(dedupKey)) {
                        val clickable = node.isClickable || node.isCheckable
                        val editable = node.isEditable
                        val areaBonus = if (rect.width() < w * 0.7f && rect.height() < h * 0.35f) 6 else 0
                        // "My Mom" typed into a search field is not the contact "My Mom" below it.
                        val interactBonus = matchBonus(editable, clickable, namedByItself = labelMatchScore(desc, normQuery, exact) > 0 || labelMatchScore(hint, normQuery, exact) > 0)
                        val nL = ((rect.left.coerceIn(0, w) * 1000f) / w).toInt().coerceIn(0, 1000)
                        val nT = ((rect.top.coerceIn(0, h) * 1000f) / h).toInt().coerceIn(0, 1000)
                        val nR = ((rect.right.coerceIn(0, w) * 1000f) / w).toInt().coerceIn(0, 1000)
                        val nB = ((rect.bottom.coerceIn(0, h) * 1000f) / h).toInt().coerceIn(0, 1000)

                        val el = UiElement(
                            id = 0,
                            text = if (isSensitiveField) "••••" else text,
                            contentDesc = desc,
                            hint = hint,
                            className = node.className?.toString().orEmpty(),
                            viewId = viewId,
                            boundsPx = Rect(rect),
                            normCenterX = cx,
                            normCenterY = cy,
                            normLeft = nL,
                            normTop = nT,
                            normRight = nR,
                            normBottom = nB,
                            clickable = clickable,
                            editable = editable,
                            scrollable = node.isScrollable,
                            checked = if (node.isCheckable) node.isChecked else null,
                            focused = node.isFocused,
                            isPassword = isSensitiveField,
                            windowId = node.windowId,
                            sliderPercent = sliderPercent(node),
                            selected = node.isSelected || clickable && selectedInside(node, 0),
                            disabled = clickable && !node.isEnabled
                        )
                        el.node = node
                        // What somebody has typed into a search field is not one of its results.
                        el.matchScore = (if (named > 0) named else bestScore) + minOf(interactBonus, 0)
                        el.inList = inList
                        scored.add((bestScore + areaBonus + interactBonus) to el)
                    }
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                walk(child, depth + 1, inList || node.isScrollable, frameInside(node, whole, frame), hidden, if (isPage) null else pages)
            }
        }

        val pages = ArrayList<AccessibilityNodeInfo>(2)
        roots.forEach { walk(it, 0, false, Rect(0, 0, w, h), emptySet(), pages) }
        val hidden = if (pages.size > 1) coveredAmong(pages) else emptySet()
        covered = hidden
        if (hidden.isNotEmpty()) {
            scored.clear()
            seenKeys.clear()
            roots.forEach { walk(it, 0, false, Rect(0, 0, w, h), hidden, null) }
        }
        return scored
            .sortedWith(
                compareByDescending<Pair<Int, UiElement>> { it.first }
                    .thenBy { it.second.boundsPx.width().toLong() * it.second.boundsPx.height().toLong() }
            )
            .mapIndexed { idx, (_, el) -> el.copy(id = idx + 1).also { it.node = el.node; it.matchScore = el.matchScore; it.inList = el.inList } }
    }

    /**
     * The part of [whole] that can be seen in [frame], empty when that is only an edge. A web page names everything below the fold, too: a shop's
     * "Delete" far down in the cart was touched where the bar at the bottom lies, and then counted as pressed.
     */
    fun visiblePart(whole: Rect, frame: Rect): Rect {
        val part = Rect(whole)
        if (!part.intersect(frame)) return Rect()
        val cut = part.width() < whole.width() || part.height() < whole.height()
        return if (cut && (part.height() < MIN_SEEN_PX || part.width() < MIN_SEEN_PX)) Rect() else part
    }

    /** What is drawn in a list or a web page ends at its edges. A frame of no size says nothing, some apps report that by mistake. */
    fun frameInside(node: AccessibilityNodeInfo, whole: Rect, frame: Rect): Rect {
        if (!node.isScrollable && node.className != WEB_PAGE) return frame
        val inner = Rect(whole)
        return if (inner.intersect(frame) && inner.width() > MIN_SEEN_PX && inner.height() > MIN_SEEN_PX) inner else frame
    }

    /** Often the button carries the words and a picture inside it, which nobody can press, carries the state. */
    private fun selectedInside(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 3) return false
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: IllegalStateException) { null } ?: continue
            if (child.isVisibleToUser && !child.isClickable && (child.isSelected || selectedInside(child, depth + 1))) return true
        }
        return false
    }

    private fun sliderPercent(node: AccessibilityNodeInfo): Int? {
        val range = node.rangeInfo?.takeIf { it.max > it.min } ?: return null
        // A progress bar has a range as well, but it cannot be moved.
        if (node.actionList.none { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id }) return null
        return ((range.current - range.min) / (range.max - range.min) * 100).toInt().coerceIn(0, 100)
    }

    private fun collectVisibleRoots(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
        w: Int,
        h: Int,
        includeOwnPackage: Boolean
    ): Pair<List<AccessibilityNodeInfo>, String> {
        val roots = ArrayList<AccessibilityNodeInfo>()
        var detectedPkg = ""
        var systemPkg = ""
        val coveredFullScreen = Rect(0, 0, w, h)
        var opaqueTopAppFound = false

        if (!windows.isNullOrEmpty()) {
            val ordered = windows
                .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .sortedByDescending { it.layer }

            for (win in ordered) {
                val root = try { win.root } catch (_: Throwable) { null } ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (!includeOwnPackage && pkg == OWN_PACKAGE) continue

                val winRect = Rect()
                try { win.getBoundsInScreen(winRect) } catch (_: Throwable) {}

                if (opaqueTopAppFound && win.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    continue
                }

                if (pkg.isNotEmpty() && pkg != "com.android.systemui" && !win.isInPictureInPictureMode) {
                    // Samsung's edge panel handle lies above every app and belongs to the launcher: it is not the app in front.
                    if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        if (detectedPkg.isEmpty()) detectedPkg = pkg
                    } else if (systemPkg.isEmpty()) {
                        systemPkg = pkg
                    }
                }
                roots.add(root)

                val coversMost = winRect.width() >= (w * 0.92f) && winRect.height() >= (h * 0.85f)
                if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION && coversMost && winRect.intersect(coveredFullScreen)) {
                    opaqueTopAppFound = true
                }
            }
        }

        if (roots.isEmpty() && activeRoot != null) {
            val pkg = activeRoot.packageName?.toString().orEmpty()
            if (includeOwnPackage || pkg != OWN_PACKAGE) {
                if (detectedPkg.isEmpty()) detectedPkg = pkg
                roots.add(activeRoot)
            }
        }
        return roots to detectedPkg.ifEmpty { systemPkg }
    }

    private val otpHintRegex = Regex(
        """\b(otp|totp|2fa|code|pin|password|passcode|cvv|cvc|iban|card[\s_-]*(?:number|no|num)?|verification|authenticator|رمز|كود|التحقق|كلمة\s*المرور|كلمة\s*السر|رقم\s*البطاقة)\b""",
        RegexOption.IGNORE_CASE
    )
    private val otpDigitsRegex = Regex("""^\d{3}[\s-]?\d{3}$|^\d{4,8}$""")
    private val cardOrIbanRegex = Regex("""^(?:\d[\d\s-]{11,22}\d|[A-Z]{2}\d{2}[A-Z0-9\s]{8,30})$""", RegexOption.IGNORE_CASE)

    fun isPasswordInputType(nodeIsPassword: Boolean, inputType: Int): Boolean {
        if (nodeIsPassword) return true
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val inputVar = inputType and InputType.TYPE_MASK_VARIATION
        return (inputClass == InputType.TYPE_CLASS_TEXT &&
            (inputVar == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                inputVar == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                inputVar == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
            (inputClass == InputType.TYPE_CLASS_NUMBER &&
                inputVar == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    fun isPasswordNode(node: AccessibilityNodeInfo): Boolean =
        isPasswordInputType(node.isPassword, node.inputType)

    fun isSensitiveNode(node: AccessibilityNodeInfo): Boolean {
        if (isPasswordNode(node)) return true
        val text = sanitizeUntrustedUiText(node.text?.toString().orEmpty())
        val desc = sanitizeUntrustedUiText(node.contentDescription?.toString().orEmpty())
        val hint = sanitizeUntrustedUiText(node.hintText?.toString().orEmpty())
        val viewId = node.viewIdResourceName.orEmpty()
        val meta = "$hint $desc $viewId"
        return (node.isEditable && otpHintRegex.containsMatchIn(meta)) ||
            ((otpDigitsRegex.matches(text) || cardOrIbanRegex.matches(text)) &&
                otpHintRegex.containsMatchIn(meta))
    }

    fun extract(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int,
        epoch: Long,
        includeOwnPackage: Boolean = false
    ): ScreenSnapshot {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val collected = ArrayList<UiElement>(MAX_ELEMENTS)
        val sensitiveRects = ArrayList<Rect>(8)
        val seenBounds = HashSet<String>()
        val (roots, detectedPkg) = collectVisibleRoots(windows, activeRoot, w, h, includeOwnPackage)

        val rawNodes = ArrayList<UiElement>(MAX_ELEMENTS * 2)
        val pages = ArrayList<AccessibilityNodeInfo>(2)
        for (root in roots) {
            traverse(root, w, h, rawNodes, sensitiveRects, seenBounds, depth = 0, frame = Rect(0, 0, w, h), pages = pages, hidden = emptySet())
        }
        val hidden = if (pages.size > 1) coveredAmong(pages) else emptySet()
        if (hidden.isNotEmpty()) {
            rawNodes.clear()
            seenBounds.clear()
            for (root in roots) traverse(root, w, h, rawNodes, sensitiveRects, seenBounds, depth = 0, frame = Rect(0, 0, w, h), pages = null, hidden = hidden)
        }
        covered = hidden // only the finished set: the live picture is read at the same time by another thread

        // Balanced zone-preserving selection so bottom buttons (Send / Nav Bar / FAB) NEVER get truncated!
        val selected = selectBalancedElements(rawNodes, MAX_ELEMENTS)
        selected.sortWith(compareBy<UiElement>({ it.boundsPx.top / 48 }, { it.boundsPx.left }))
        selected.forEachIndexed { idx, el ->
            collected.add(el.copy(id = idx + 1))
        }

        // Full structural hash covering ALL collected elements (not just top 30!)
        val hash = buildString {
            append(detectedPkg).append('#').append(collected.size)
            collected.forEach {
                append('|').append(it.primaryLabel().take(24))
                    .append('@').append(it.normCenterX).append(',').append(it.normCenterY)
                    .append(':').append(it.checked ?: "").append(if (it.selected) "s" else "").append(if (it.disabled) "d" else "")
            }
        }.hashCode()

        return ScreenSnapshot(
            epoch = epoch,
            packageName = detectedPkg.ifBlank { "unknown" },
            screenWidth = w,
            screenHeight = h,
            elements = collected,
            structuralHash = hash,
            sensitiveRectsPx = sensitiveRects
        )
    }

    /**
     * Reads ALL visible text across the screen without the 84-element UI cap,
     * ideal for summarizing articles, chats, PDFs, or long settings pages.
     */
    fun extractFullScreenText(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
        maxChars: Int = 12_000
    ): String {
        val sb = StringBuilder()
        val roots = ArrayList<AccessibilityNodeInfo>()

        if (!windows.isNullOrEmpty()) {
            windows
                .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .sortedByDescending { it.layer }
                .forEach { win ->
                    val r = try { win.root } catch (_: Throwable) { null } ?: return@forEach
                    if (r.packageName?.toString() != OWN_PACKAGE) roots.add(r)
                }
        }
        if (roots.isEmpty() && activeRoot != null && activeRoot.packageName?.toString() != OWN_PACKAGE) {
            roots.add(activeRoot)
        }

        activeRoot?.let(::renewCovered)
        // A row often repeats its children's words. Two rows with the same words are two rows, though: somebody may be counting them.
        fun walk(node: AccessibilityNodeInfo, depth: Int, above: String) {
            if (depth > 36 || sb.length >= maxChars) return
            if (!node.isVisibleToUser || isCovered(node)) return
            var words = above
            if (!isSensitiveNode(node)) {
                val t = sanitizeUntrustedUiText(node.text?.toString().orEmpty())
                val d = sanitizeUntrustedUiText(node.contentDescription?.toString().orEmpty())
                val piece = when {
                    t.isNotEmpty() -> t
                    d.isNotEmpty() -> d
                    else -> ""
                }
                if (piece.isNotEmpty() && !above.contains(piece)) {
                    sb.append(piece).append('\n')
                    words = piece
                }
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                walk(child, depth + 1, words)
            }
        }

        roots.forEach { walk(it, 0, "") }
        return sb.toString().trim().take(maxChars)
    }

    private fun selectBalancedElements(raw: List<UiElement>, cap: Int): MutableList<UiElement> {
        if (raw.size <= cap) return raw.toMutableList()
        val chosen = LinkedHashSet<UiElement>(cap)

        // 1. Always preserve focused/editable inputs and bottom action bar controls (y >= 780)
        raw.filter { it.focused || it.editable }.take(12).forEach { chosen.add(it) }
        raw.filter { it.normCenterY >= 780 && (it.clickable || it.editable || it.primaryLabel().isNotBlank()) }
            .sortedWith(compareBy<UiElement>({ it.boundsPx.top / 48 }, { it.boundsPx.left }))
            .take(24)
            .forEach { chosen.add(it) }

        // 2. Preserve top header / search / back controls (y <= 180)
        raw.filter { it.normCenterY <= 180 }
            .sortedWith(compareBy<UiElement>({ it.boundsPx.top / 48 }, { it.boundsPx.left }))
            .take(18)
            .forEach { chosen.add(it) }

        // 3. Fill remaining capacity with middle interactive then semantic items
        val remaining = raw.filter { it !in chosen }
            .sortedWith(
                compareByDescending<UiElement> { it.clickable || it.editable }
                    .thenBy { it.boundsPx.top / 48 }
                    .thenBy { it.boundsPx.left }
            )
        for (el in remaining) {
            if (chosen.size >= cap) break
            chosen.add(el)
        }
        return chosen.toMutableList()
    }

    /** The first two texts inside a clickable row, leaving out controls that can be pressed on their own. */
    private fun wordsInside(row: AccessibilityNodeInfo): String {
        val words = ArrayList<String>(2)
        fun look(node: AccessibilityNodeInfo, depth: Int) {
            for (i in 0 until node.childCount) {
                if (words.size == 2 || depth > 5) return
                val child = try { node.getChild(i) } catch (_: IllegalStateException) { null } ?: continue
                if (!child.isVisibleToUser || child.isClickable || child.isEditable || isSensitiveNode(child)) continue
                val word = sanitizeUntrustedUiText((child.text ?: child.contentDescription)?.toString().orEmpty())
                if (word.isNotEmpty() && word !in words) words.add(word.take(48))
                look(child, depth + 1)
            }
        }
        look(row, 0)
        return words.joinToString(", ")
    }

    /** Returns whether something in here is selected that cannot be pressed itself: then the button around it is. */
    private fun traverse(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        out: MutableList<UiElement>,
        sensitiveOut: MutableList<Rect>,
        seen: MutableSet<String>,
        depth: Int,
        frame: Rect,
        pages: MutableList<AccessibilityNodeInfo>?,
        hidden: Set<AccessibilityNodeInfo>
    ): Boolean {
        if (depth > 34 || !node.isVisibleToUser) return false
        if (node.className == WEB_PAGE) {
            if (node in hidden) return false
            pages?.add(node)
        }
        // Enough collected: from here on only for the other pages of a pile, because the last one is the one on top.
        val full = out.size >= MAX_ELEMENTS * 3
        if (full && pages == null) return false
        var place = -1

        val whole = Rect().also { node.getBoundsInScreen(it) }
        val rect = visiblePart(whole, frame)
        val inScreen = rect.width() > 4 && rect.height() > 4

        // A placeholder is not content: shown as text it was repeated in front of what the user wanted to write.
        val placeholder = node.isEditable && (node.isShowingHintText || TypedText.looksLikePlaceholder(node.text?.toString().orEmpty()))
        val text = if (placeholder) "" else sanitizeUntrustedUiText(node.text?.toString().orEmpty())
        // A list row usually has no words of its own, only its children do: without them the model sees "contact_row_container".
        val desc = sanitizeUntrustedUiText(node.contentDescription?.toString().orEmpty()).ifEmpty {
            if (text.isEmpty() && node.isClickable && !node.isEditable && rect.height() < screenH * 0.3f) wordsInside(node) else ""
        }
        val hint = sanitizeUntrustedUiText(node.hintText?.toString().orEmpty().ifEmpty { if (placeholder) node.text?.toString().orEmpty() else "" })
        val viewId = node.viewIdResourceName.orEmpty()
        val cls = node.className?.toString().orEmpty()
        val clickable = node.isClickable || node.isCheckable
        val editable = node.isEditable
        val scrollable = node.isScrollable
        val isSensitiveField = isSensitiveNode(node)

        // Blacked out as a whole, also when only an edge of it can be seen.
        if (isSensitiveField && whole.width() > 4 && whole.height() > 4 && Rect.intersects(whole, Rect(0, 0, screenW, screenH))) {
            sensitiveOut.add(Rect(whole))
        }

        val hasSemanticContent = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty()
        val shouldInclude = !full && inScreen && (
            clickable || editable || (hasSemanticContent && rect.width() < screenW * 0.98f)
        )

        if (shouldInclude) {
            val cx = ((rect.centerX().coerceIn(0, screenW) * 1000f) / screenW).toInt().coerceIn(0, 1000)
            val cy = ((rect.centerY().coerceIn(0, screenH) * 1000f) / screenH).toInt().coerceIn(0, 1000)
            val key = "${cx / 12}_${cy / 12}_${text.take(24)}_${desc.take(24)}_$editable"
            if (seen.add(key)) {
                val nL = ((rect.left.coerceIn(0, screenW) * 1000f) / screenW).toInt().coerceIn(0, 1000)
                val nT = ((rect.top.coerceIn(0, screenH) * 1000f) / screenH).toInt().coerceIn(0, 1000)
                val nR = ((rect.right.coerceIn(0, screenW) * 1000f) / screenW).toInt().coerceIn(0, 1000)
                val nB = ((rect.bottom.coerceIn(0, screenH) * 1000f) / screenH).toInt().coerceIn(0, 1000)

                out.add(
                    UiElement(
                        id = 0,
                        text = if (isSensitiveField) "••••" else text,
                        contentDesc = desc,
                        hint = hint,
                        className = cls,
                        viewId = viewId,
                        boundsPx = Rect(rect),
                        normCenterX = cx,
                        normCenterY = cy,
                        normLeft = nL,
                        normTop = nT,
                        normRight = nR,
                        normBottom = nB,
                        clickable = clickable,
                        editable = editable,
                        scrollable = scrollable,
                        checked = if (node.isCheckable) node.isChecked else null,
                        focused = node.isFocused,
                        isPassword = isSensitiveField,
                        windowId = node.windowId,
                        sliderPercent = sliderPercent(node),
                        selected = node.isSelected,
                        disabled = clickable && !node.isEnabled
                    )
                )
                place = out.lastIndex
            }
        }

        var chosenInside = false
        val inner = frameInside(node, whole, frame)
        val count = node.childCount
        for (i in 0 until count) {
            val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
            if (traverse(child, screenW, screenH, out, sensitiveOut, seen, depth + 1, inner, if (node.className == WEB_PAGE) null else pages, hidden)) chosenInside = true
        }
        if (chosenInside && clickable && place >= 0) out[place] = out[place].copy(selected = true)
        return !clickable && (chosenInside || node.isSelected)
    }
}
