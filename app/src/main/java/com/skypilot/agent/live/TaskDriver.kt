package com.skypilot.agent.live

/**
 * Decides when a task goes on and when it is over. Two mistakes are equally bad and both happened: stopping after a step or
 * two while the user waits, and carrying on after everything was done, which even undid finished work.
 *
 * So the rules are few. An unfinished task is sent back to work a limited number of times. A finished one is confirmed once,
 * by an independent look at the screen when there is one, and then it is closed: until the user asks for something new, nothing
 * may touch the phone. No Android types, so every rule is unit-tested.
 */
class TaskDriver(private val now: () -> Long = System::currentTimeMillis) {
    sealed interface Reply {
        data object Accepted : Reply

        /** Not accepted; [instruction] goes back to the model with a fresh picture. */
        data class NotYet(val instruction: String) : Reply
    }

    /** What to do when the model ends its turn. */
    sealed interface Next {
        /** The turn may end: nothing to do, a question for the user, or enough attempts. */
        data object Stop : Next

        /** The model says something that sounds like an ending; look at the screen before deciding. */
        data object CheckScreen : Next

        data class GoOn(val message: String) : Next
    }

    /** A check has already sent reported work back once. That was its last word. */
    val wasReopened: Boolean
        @Synchronized get() = openedAgain >= 1

    private var request = ""
    private var context = ""
    private var lastRequest = ""
    private var actions = 0
    private var closed = true
    private var finishedAtMs = 0L

    private var selfChecked = false
    private var blockers = 0
    private var otherWays = 0
    private var actionsAtRefusal = -1
    private var emptyReports = 0
    private var stalls = 0
    private var reads = 0
    private var looks = 0
    private var askedForItems = false
    private var toldToReport = false
    private var askedToSearch = false
    private var searchedAt = -1
    private var objectionOpen = false

    /** Once a report has said that everything is done, nothing may go out a second time without a look. */
    var claimedDone = false
        private set

    /** A check has opened the task again. What is on the screen may be finished work, so it is looked at before anything is touched. */
    var reopened = false
        private set
    private var looked = true
    private var advices = 0
    private var checkedAt = -1
    private var recounts = 0
    private var overruled = 0
    private var openedAgain = 0
    private var countedAt = -1
    private var agreedCount: Pair<Double, String>? = null
    private var lastClaim: List<Double> = emptyList()
    private var claimDoubted = false
    private var lastMissing = ""
    private var nudges = 0
    private var silentTurns = 0
    private var promises = 0
    private var startedAtMs = 0L
    private var hintedAt = 0
    private var declined = false
    private var refusals = 0
    private val history = ArrayDeque<String>()

    /** The last steps, for the judge and after a lost connection. */
    val lastSteps: String
        @Synchronized get() = history.toList().takeLast(16).joinToString(", ")

    /** Everything done in this task, for the advisor. */
    val allSteps: String
        @Synchronized get() = history.joinToString(", ")

    /** When the current task was accepted as finished; 0 while it is open. */
    val endedAt: Long
        @Synchronized get() = finishedAtMs

    val unfinished: Boolean
        @Synchronized get() = !closed && actions > 0

    /** The words that started the task, for the history. */
    val title: String
        @Synchronized get() = request

    /** What the judge has to know: the latest words decide, earlier ones only explain them. */
    val forJudge: String
        @Synchronized get() = if (context.isEmpty()) request else "$request\" (said after: \"$context"

    val wasRealTask: Boolean
        @Synchronized get() = actions > 1

    /**
     * New words from the user. The latest words are the task; "continue" and "you did not do it" bring the previous one back.
     * Returns true when they bring the previous task back.
     */
    @Synchronized
    fun onRequest(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val running = unfinishedNow()
        val continues = lastRequest.isNotEmpty() && meansUnfinished(clean)
        if (continues) {
            context = clean
            request = lastRequest
            actions = 1
        } else {
            context = if (running) request.takeLast(300) else ""
            request = clean.takeLast(700)
            actions = 0
        }
        lastRequest = request
        closed = false
        finishedAtMs = 0L
        selfChecked = false
        blockers = 0
        otherWays = 0
        actionsAtRefusal = -1
        emptyReports = 0
        stalls = 0
        if (!continues) { reads = 0; looks = 0 }
        askedForItems = false
        toldToReport = false
        askedToSearch = false
        searchedAt = -1
        objectionOpen = false
        claimedDone = false
        reopened = false
        looked = true
        advices = 0
        checkedAt = -1
        recounts = 0
        overruled = 0
        openedAgain = 0
        countedAt = -1
        agreedCount = null
        lastClaim = emptyList()
        claimDoubted = false
        lastMissing = ""
        nudges = 0
        silentTurns = 0
        promises = 0
        startedAtMs = now()
        hintedAt = 0
        declined = false
        refusals = 0
        if (!continues) history.clear()
        return continues
    }

    private fun unfinishedNow() = !closed && actions > 0

    @Synchronized
    fun onAction(tool: String, changedScreen: Boolean, what: String = "") {
        if (tool in READING_TOOLS) {
            reads++
            looked = true
            history.addLast(tool + if (what.isEmpty()) "" else "(${what.take(60)})")
        }
        if (tool in LOOKING_TOOLS && tool != "report_result" && tool != "update_plan") looked = true
        if (tool == "see_screen" || tool == "zoom") looks++
        if (tool !in TOUCHING_TOOLS) return
        actions++
        objectionOpen = false
        if (changedScreen) silentTurns = 0
        history.addLast("$tool${if (what.isEmpty()) "" else "(${what.take(60)})"}${if (changedScreen) "" else " (screen did not change)"}")
        while (history.size > 45) history.removeFirst()
    }

    /** The owner said no, or did not answer. From now on nothing may push the model to try the same thing another way. */
    @Synchronized
    fun onDeclined() {
        declined = true
    }

    /** The user stopped the task or took the phone over. */
    @Synchronized
    fun drop() {
        closed = true
        actions = 0
        request = ""
        lastRequest = ""
        context = ""
        finishedAtMs = 0L
    }

    @Synchronized
    fun finish() {
        closed = true
        finishedAtMs = now()
    }

    /**
     * Why [tool] may not run now, or null. After the end only looking is allowed until there is a new request: a timer here once
     * let the model start again after twelve seconds. [userSpokeAtMs] covers words that are not transcribed yet, but only for a
     * moment, because a television next to the phone counts as a voice too. A task that never ends runs into its budget.
     */
    @Synchronized
    fun refusal(tool: String, userSpokeAtMs: Long): String? {
        if (tool in LOOKING_TOOLS) return null
        if (reopened && !looked && !closed && tool !in GOING_TOOLS) {
            looked = true // said once; from now on the screen has been seen, because every answer carries it
            return "Nothing was touched. The task was reported as done before, so look first: compare the screen with the request (see_screen, scroll, read_screen_text). If it is all there, report again. Then do only what is missing, one touch at a time."
        }
        if (finishedAtMs > 0L) {
            val justSpoke = userSpokeAtMs > finishedAtMs - SPOKE_JUST_BEFORE_MS && now() - userSpokeAtMs < NOT_TRANSCRIBED_YET_MS
            return if (justSpoke) null else "The task is finished and accepted. Do not touch the phone again until the user asks for something new."
        }
        if (!closed && (actions >= MAX_ACTIONS || now() - startedAtMs > MAX_DURATION_MS)) {
            return "This task has used up its steps. Do nothing more on the phone. Call report_result now: completed=true only if the screen " +
                "proves it, otherwise completed=false with what is done and what is missing. The user can say 'continue'."
        }
        return null
    }

    /** Nothing came back after a result: a live session can fall silent in the middle of a task. At most twice per task. */
    @Synchronized
    fun afterSilence(): String? {
        if (closed || declined || actions == 0 || stalls >= MAX_STALLS) return null
        stalls++
        return "You have done and said nothing since the last result. The task is still open: \"$request\". Take the next step now, or call report_result."
    }

    /** The user's words again, every few steps: in a long task they slip out of what the model still remembers. */
    @Synchronized
    fun reminder(): String? = request.takeIf { !closed && actions > 0 && actions % REMIND_EVERY == 0 }

    /** Counts the times the advisor is asked, so that a hopeless task does not use up its daily allowance. */
    @Synchronized
    fun mayAskAdvice(): Boolean = !closed && !declined && actions > 0 && advices++ < MAX_ADVICES

    /** A long task gets a look from outside at these points, whether it seems stuck or not. */
    @Synchronized
    fun isCheckUp(): Boolean = !closed && actions in CHECK_UPS && actions != checkedAt.also { checkedAt = actions }

    /** Told to the model once at half and once near the end of the budget, so that it finishes instead of being cut off. */
    @Synchronized
    fun budgetHint(): String? {
        if (closed || actions == hintedAt || (actions != MAX_ACTIONS / 2 && actions != MAX_ACTIONS * 3 / 4)) return null
        hintedAt = actions
        return "$actions of at most $MAX_ACTIONS steps used. The task is only: \"$request\". Take the shortest way, and report as soon as it is done."
    }

    /**
     * [hasJudge]: an independent model will look at the final screen, so the working model does not have to doubt itself.
     * [atLogin]: the screen asks for a password. Only the user can go on there, so there is one other place to look, not a search.
     */
    @Synchronized
    fun onReport(completed: Boolean, blocker: String? = null, hasJudge: Boolean = false, nothingFound: Boolean = false, items: String = "", atLogin: Boolean = false): Reply =
        judgeReport(completed, blocker, hasJudge, nothingFound, items, atLogin).also { objectionOpen = it is Reply.NotYet }

    private fun judgeReport(completed: Boolean, blocker: String?, hasJudge: Boolean, nothingFound: Boolean, items: String, atLogin: Boolean): Reply {
        if (closed || actions + reads == 0) return accept()
        if (!completed) {
            if (declined) return accept()
            if (!atLogin && actions == actionsAtRefusal && emptyReports++ < MAX_EMPTY_REPORTS) {
                return Reply.NotYet("You reported again without trying anything. First do something on the phone that you have not done in this task yet, then report.")
            }
            if (otherWays++ >= (if (atLogin) 1 else MAX_OTHER_WAYS)) return accept()
            actionsAtRefusal = actions
            return Reply.NotYet(
                if (atLogin) "This page needs a login that only the user has, so do not search on here. One last look: can the same thing be done inside the app itself, where the user is signed in? " +
                    "If so, do it there. If not, report completed=false again and say that you need the login."
                else anotherWay()
            )
        }
        if (blocker != null && blockers++ < MAX_BLOCKERS) return Reply.NotYet("Not finished: $blocker Do only that, then report again.")
        claimedDone = true
        if (nothingFound && !conditional.containsMatchIn(request) && (!askedToSearch || actions == searchedAt && emptyReports++ < MAX_EMPTY_REPORTS)) {
            askedToSearch = true
            searchedAt = actions
            return Reply.NotYet(
                "\"Nothing found\" needs a second look. Open the best result row even if its counter says 0, go to the end of the list, or try one other place or spelling. " +
                    "Do one of these now, and then report."
            )
        }
        if (everyOne.containsMatchIn(request) && !askedForItems && !allDone(items)) {
            askedForItems = true
            return Reply.NotYet(
                "The request is about all of them. First only look: go to the end of the list and count how many there are and how many are done. Do not undo or repeat anything. " +
                    "If some are left, do those. Then report again with items, for example \"3 of 3: Anna, Ben, Carl\"."
            )
        }
        if (!hasJudge && actions > 1 && !selfChecked) {
            selfChecked = true
            return Reply.NotYet(
                "Look at this fresh screen once more and compare it with: \"$request\". If it is done, call report_result again now and touch nothing. " +
                    "Only if a part is clearly missing, do just that part first."
            )
        }
        return accept()
    }

    /** A question about numbers whose answer has not been sent back too often yet. */
    @Synchronized
    fun isFirstCount(): Boolean = recounts == 0

    @Synchronized
    fun mayRecount(): Boolean = !closed && actions + reads > 0 && recounts < MAX_RECOUNTS && AnswerChecker.isAboutNumbers(request)

    /** A second count has objected to [claim]. [agreed]: the number two counters found independently, and how. */
    @Synchronized
    fun recounted(claim: String = "", agreed: Pair<Double, String>? = null) {
        recounts++
        countedAt = actions + reads + looks
        lastClaim = AnswerChecker.numbersIn(claim)
        agreedCount = agreed ?: agreedCount
        claimDoubted = false
    }

    /** What two counts have agreed on stays known, also when nobody can or may count again. Objects once. */
    @Synchronized
    fun contradictsCount(claim: String): String? {
        if (closed || recounts == 0 || claimDoubted) return null
        val said = AnswerChecker.numbersIn(claim)
        if (said.isEmpty()) return null
        agreedCount?.let { (value, how) ->
            if (said.any { AnswerChecker.same(it, value) }) return null
            claimDoubted = true
            return "Two counts agreed on ${AnswerChecker.plain(value)}: $how. You now say something else. Work it out once more, item by item, in working, and report the right number."
        }
        if (recounts < MAX_RECOUNTS || said != lastClaim || actions + reads + looks != countedAt) return null
        claimDoubted = true
        return "You reported the same number again without looking at anything. First look at what was missing (open the entries, scroll on), then work it out again and report it."
    }

    /** "3 of 3", "5/5" or a list without numbers: the report has thought about it. "2 of 5" has not finished. */
    private fun allDone(items: String): Boolean {
        val (done, all) = Regex("(\\d+)\\s*(?:of|/|out of|von|sur|de|من)\\s*(\\d+)").find(items)?.destructured ?: return items.isNotBlank()
        return done.toInt() >= all.toInt()
    }

    private fun anotherWay() = "Do not give up yet. The user asked: \"$request\". Look at this fresh screen and take a route you have not tried: tap the result row, scroll to the end, " +
        "open the menus (also a title with a small arrow), the app's own search with fewer words, tapping by coordinates from the picture, " +
        "or the service's website in the browser if the app lacks the setting. If that fails too, report completed=false and say exactly what blocks it."

    private fun accept(): Reply {
        closed = true
        finishedAtMs = now()
        return Reply.Accepted
    }

    /**
     * The judge sees something missing. Null when it has to give way: it has objected often enough, or repeats itself after a correction.
     * A task that merely stopped is often unfinished, so two objections count. One reported as done ([afterReport]) is opened again only
     * once: most of the time the work was finished, and the second round sent, posted or ticked things twice.
     */
    @Synchronized
    fun overrule(missing: String, afterReport: Boolean = false): String? {
        val same = missing.trim().equals(lastMissing, ignoreCase = true)
        if (same || openedAgain >= 1 || overruled >= MAX_OVERRULES) return null
        if (afterReport) openedAgain++ else overruled++
        reopened = true
        looked = false
        lastMissing = missing.trim()
        closed = false
        finishedAtMs = 0L
        return "Not finished yet. The user asked: \"$request\". On the screen this is still missing: \"$missing\". " +
            "First only look: it may be there already, then report again at once. Otherwise do only what is missing, then call report_result. " +
            "Never undo, repeat or send again anything that has been done." +
            history.filter { it.substringBefore('(') in LASTING_TOOLS && listOf("failed", "not saved yet", "not sent yet").none(it::contains) }
                .let { if (it.isEmpty()) "" else " Already done, whatever this screen shows: ${it.takeLast(6).joinToString("; ")}." }
    }

    @Synchronized
    fun onIdle(lastReply: String): Next {
        if (closed || declined) return Next.Stop
        val reply = lastReply.trim()
        if (actions == 0) {
            // A file was read and the answer only spoken: nobody has counted it a second time.
            if (reads > 0 && reply.isNotEmpty() && !isQuestion(reply) && AnswerChecker.isAboutNumbers(request) && !toldToReport) return inWordsOnly()
            // "Sure, I will open it" and then nothing: one reminder to really do it.
            if (!isPromise(reply) || promises++ > 0) return Next.Stop
            return Next.GoOn("[Automatic check, not the user] You said you would do it, but nothing has happened on the phone yet: \"$request\". Do it now with your tools.")
        }
        if (isQuestion(reply) && !asksPermissionToContinue(reply)) return Next.Stop
        // A report was just sent back, and instead of acting on it the model talks: that does not make it done.
        if (objectionOpen) return goOn()
        // Said in passing instead of reported: nobody would have counted it again, or asked for another way.
        if (reply.isNotEmpty() && AnswerChecker.isAboutNumbers(request) && !toldToReport) return inWordsOnly()
        // A canned sentence of the model, not an answer: it comes when a long text is to be repeated word for word.
        if (cannedRefusal.containsMatchIn(reply) && refusals++ < MAX_REFUSALS) {
            return Next.GoOn(
                "[Automatic check, not the user] That was an automatic sentence, not a result; the task is allowed and still open: \"$request\". Look at the screen and take the next small step. " +
                    "If a long text has to be written, do it in parts: one or two sentences for each type_text call, with clear_first=false after the first part, until the whole text is there."
            )
        }
        if (givesUp.containsMatchIn(reply) && otherWays < MAX_OTHER_WAYS) {
            otherWays++
            actionsAtRefusal = actions
            return Next.GoOn("[Automatic check, not the user] " + anotherWay())
        }
        if (reply.isNotEmpty() && !isPromise(reply) && !isQuestion(reply)) return Next.CheckScreen
        return goOn()
    }

    private fun inWordsOnly(): Next {
        toldToReport = true
        return Next.GoOn("[Automatic check, not the user] You gave your answer in words only. Call report_result now, with every counted item in working and just the answer in result.")
    }

    /** One more push, as long as pushing still helps. */
    @Synchronized
    fun goOn(): Next {
        if (silentTurns >= MAX_SILENT_TURNS || nudges >= MAX_NUDGES) return Next.Stop
        silentTurns++
        nudges++
        return Next.GoOn(
            "[Automatic check, not the user] Your turn ended before the task was reported as finished: \"$request\". Look at the current screen. " +
                "If it is already done, call report_result and touch nothing. If a part is missing, do the next step now without talking."
        )
    }

    /** The connection came back in the middle of a task. */
    @Synchronized
    fun onReconnected(): String? = if (!unfinishedNow()) null else
        "[Automatic message, not the user] The connection was interrupted during: \"$request\". Steps done so far: $lastSteps. Look at the screen. If it is done, call report_result; if not, finish what is missing."

    companion object {
        private const val MAX_OTHER_WAYS = 2
        private const val MAX_BLOCKERS = 2
        private const val MAX_RECOUNTS = 2
        private const val MAX_EMPTY_REPORTS = 2
        private const val MAX_STALLS = 2
        private const val MAX_REFUSALS = 2
        private val cannedRefusal = Regex("\\bI(?:['’]m| am)\\b[^.]{0,20}\\blanguage model\\b|(?:^|[.!?]\\s+)as an? (?:ai |large )*language model,? I\\b|(?:أنا|انا|لأنني|بصفتي)[^.]{0,20}نموذج\\S* لغوي|je (?:ne )?suis[^.]{0,20}modèle de langage", RegexOption.IGNORE_CASE)

        /** What these did stays done, although the next screen rarely shows it. */
        private val LASTING_TOOLS = setOf("send_sms", "whatsapp_send", "reply_notification", "calendar_add")
        private val givesUp = Regex(
            "\\b(?:unable to|can(?:no|')t|could(?: not|n't)|not able to|failed to|impossible|no way to|je ne peux pas|je n'ai pas pu|impossible de|no puedo|no pude)\\b|" +
                "لا أستطيع|لم أستطع|لا يمكنني|لم أتمكن|ماقدرتش|ما قدرتش|مقدرتش|تعذر|无法|不能",
            RegexOption.IGNORE_CASE
        )
        private val READING_TOOLS = setOf("read_file", "read_document", "read_screen_text")

        /** Getting to a place undoes nothing. */
        private val GOING_TOOLS = setOf("scroll", "open_app", "press_key", "open_url", "swipe", "open_settings_page")

        /** "Every day at seven" is a time, not a list. */
        private val everyOne = Regex(
            "\\b(?:all|every|each)\\b(?!\\s+(?:day|days|night|morning|evening|week|month|year|hour|hours|time|the time|monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekday|weekdays|right|good))|" +
                "\\b(?:tous|toutes|chaque)\\b(?!\\s+(?:les )?(?:jours?|matins?|soirs?|semaines?|mois|heures?))|\\b(?:todos|todas|cada)\\b(?!\\s+(?:los |las )?(?:d[ií]as?|semanas?|meses|noches?))|" +
                "(?:جميع|كل(?!\\s*(?:يوم|نهار|صباح|ليلة|أسبوع|شهر|ساعة|مرة)))(?=\\s)|所有|全部",
            RegexOption.IGNORE_CASE
        )
        private val conditional = Regex("\\b(?:if|whether|falls|ob|si)\\b|إذا|إلا كان|واش|هل|如果|是否", RegexOption.IGNORE_CASE)
        private const val MAX_ADVICES = 5
        private val CHECK_UPS = setOf(14, 26, 38)
        private const val REMIND_EVERY = 8
        private const val MAX_OVERRULES = 2
        private const val MAX_SILENT_TURNS = 2
        private const val MAX_NUDGES = 8
        private const val MAX_ACTIONS = 60
        private const val MAX_DURATION_MS = 12 * 60_000L
        private const val NOT_TRANSCRIBED_YET_MS = 6_000L

        /** Words spoken this shortly before the end are probably the next request. */
        private const val SPOKE_JUST_BEFORE_MS = 3_000L

        val TOUCHING_TOOLS = setOf(
            "tap", "tap_element", "tap_text", "tap_sequence", "double_tap", "long_press", "swipe", "set_slider", "scroll", "type_text", "press_key",
            "open_app", "open_url", "open_settings_page", "navigate_to", "play_media", "toggle_setting", "whatsapp_send",
            "send_sms", "reply_notification", "calendar_add", "share_screenshot"
        )

        /** The only tools that stay allowed when nothing may be done any more. */
        private val LOOKING_TOOLS = setOf(
            "zoom", "see_screen", "read_screen_text", "update_plan", "report_result", "show_me", "list_automations", "resolve_contact", "search_contacts",
            "list_apps", "use_skill", "device_status", "read_notifications", "recall_notes", "wait_seconds"
        )

        private val unfinishedWords = Regex(
            "^(كمل|كمّل|أكمل|اكمل|كملها|كمل المهمة|واصل|تابع|زيد كمل|continue|go on|keep going|carry on|finish( it)?|resume|termine|continuez|vas-y|poursuis)([ .!،].*)?$|" +
                "(ما ?درتيش|مادرتيش|باقي ما|مازال ما|ما ?كملتيش|لم تكمل|لم تنته|لم تفعل|not (done|finished)|you (didn'?t|did not)|pas (fini|terminé|fait))",
            RegexOption.IGNORE_CASE
        )

        /** "Continue", "you did not do it", in the languages people use with SkyPilot, Moroccan Arabic included. */
        fun meansUnfinished(text: String): Boolean = unfinishedWords.containsMatchIn(text.trim().trimStart('.', '،', ' '))

        private val promiseWords = Regex(
            "\\b(i'?ll|i will|i'?m going to|let me|opening|starting|sending|right away|je vais|j'ouvre|tout de suite)\\b|(^|\\s)(سأ\\S+|سوف|غادي|دابا|حالاً|حالا)",
            RegexOption.IGNORE_CASE
        )

        fun isPromise(reply: String): Boolean = !isQuestion(reply) && promiseWords.containsMatchIn(reply)

        private val permissionWords = Regex(
            "(shall|should) i (continue|go on|proceed|finish)|(want|like) me to (continue|go on|proceed|finish)|هل (أكمل|أواصل|أتابع|تريد أن أكمل)|(نكمل|نزيد)\\s*؟|(dois-je|voulez-vous que je) (continue|poursuiv)",
            RegexOption.IGNORE_CASE
        )

        /** Asking whether to go on is not a reason to stop; asking which Sara is. */
        fun asksPermissionToContinue(reply: String): Boolean = permissionWords.containsMatchIn(reply)

        /** A question at the end of a reply means the user has to answer before anything else can happen. */
        fun isQuestion(reply: String): Boolean = reply.trim().trimEnd('"', '”', '»', ')', ' ').lastOrNull() in setOf('?', '؟')
    }
}
