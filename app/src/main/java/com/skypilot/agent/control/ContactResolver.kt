package com.skypilot.agent.control

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.util.Locale

data class ResolvedContact(
    val name: String,
    val rawNumber: String,
    /** International format when known, otherwise the number as saved. */
    val number: String,
    val whatsappDigits: String,
    val score: Int,
    val source: String
)

/**
 * Arabic <-> Latin fuzzy contact matcher & phone number normalizer:
 * - Resolves encrypted memory aliases first (e.g. "ماما" -> saved number/name)
 * - Transliterates Arabic/Darija names to phonetic Latin skeletons ("محمد" <-> "Mohamed"/"Med", "فاطمة" <-> "Fatima", "عمر" <-> "Omar")
 * - Converts local numbers to international format using the country of the SIM
 */
object ContactResolver {

    private val commonAliases = mapOf(
        "ماما" to listOf("mama", "maman", "mom", "omi", "oum", "الوالدة", "امي", "أمي"),
        "أمي" to listOf("mama", "maman", "mom", "omi", "الوالدة", "ماما"),
        "امي" to listOf("mama", "maman", "mom", "omi", "الوالدة", "ماما"),
        "بابا" to listOf("baba", "papa", "dad", "abi", "الوالد", "ابي", "أبي"),
        "أبي" to listOf("baba", "papa", "dad", "abi", "الوالد", "بابا"),
        "محمد" to listOf("mohamed", "mohammed", "muhammad", "med", "mhd", "mohamad"),
        "فاطمة" to listOf("fatima", "fatema", "fati", "fatimazahra", "fz"),
        "عمر" to listOf("omar", "oumar", "umar"),
        "يوسف" to listOf("youssef", "yousef", "yusuf", "ysf"),
        "أحمد" to listOf("ahmed", "ahmad", "achmed"),
        "احمد" to listOf("ahmed", "ahmad"),
        "أمين" to listOf("amine", "amin"),
        "امين" to listOf("amine", "amin"),
        "سعيد" to listOf("said", "saeed"),
        "خالد" to listOf("khalid", "khaled"),
        "كريم" to listOf("karim", "kareem"),
        "مريم" to listOf("meryem", "maryam", "mariam", "meriem"),
        "سلمى" to listOf("salma", "selma"),
        "زينب" to listOf("zineb", "zainab", "zeinab"),
        "حمزة" to listOf("hamza"),
        "ياسين" to listOf("yassine", "yassin", "yacine"),
        "أنس" to listOf("anas", "anass"),
        "انس" to listOf("anas", "anass"),
        "رشيد" to listOf("rachid", "rashid"),
        "نبيل" to listOf("nabil"),
        "طارق" to listOf("tarik", "tariq"),
        "حسام" to listOf("hossam", "houssam")
    )

    /** ISO country used to read numbers written without a country code: SIM first, then network, then locale. */
    fun defaultCountry(context: Context): String {
        val tm = context.getSystemService(TelephonyManager::class.java)
        return listOf(tm?.simCountryIso, tm?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }.orEmpty().uppercase(Locale.ROOT)
    }

    /**
     * Returns the number to dial and the digits WhatsApp needs. A number that is not valid in [countryIso] (a short code,
     * a foreign local format) is kept exactly as written and gets no WhatsApp digits: guessing a prefix reaches a stranger.
     */
    fun normalizePhone(
        raw: String,
        countryIso: String,
        toE164: (String, String) -> String? = PhoneNumberUtils::formatNumberToE164
    ): Pair<String, String> {
        val cleaned = raw.trim().replace(Regex("""[^\d+*#]"""), "")
        val international = when {
            cleaned.startsWith("+") -> cleaned
            cleaned.startsWith("00") && cleaned.length > 8 -> "+" + cleaned.drop(2)
            else -> toE164(cleaned, countryIso)
        } ?: return cleaned to ""
        return international to international.filter { it.isDigit() }
    }

    /** True when a recipient is a number rather than a contact whose name contains a digit ("Ali 2"). */
    fun looksLikeNumber(text: String): Boolean = text.any { it.isDigit() } && text.none { it.isLetter() }

    /**
     * The one contact a message or call should go to. Null [ContactChoice.contact] with candidates means the match is
     * ambiguous and the owner has to choose.
     */
    data class ContactChoice(val contact: ResolvedContact?, val candidates: List<ResolvedContact>)

    fun choose(matches: List<ResolvedContact>): ContactChoice {
        val best = matches.firstOrNull() ?: return ContactChoice(null, emptyList())
        val rivals = matches.filter { best.score - it.score < AMBIGUITY_MARGIN }
        return ContactChoice(best.takeIf { rivals.size == 1 && best.score >= MIN_CONFIDENT_SCORE }, matches)
    }

    fun phoneticSkeleton(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase().trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[\\u064B-\\u065F\\u0670]"), "") // Arabic diacritics

        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            val mapped = when (ch) {
                'أ', 'إ', 'آ', 'ا', 'ى' -> "a"
                'ب' -> "b"
                'ت', 'ة', 'ط' -> "t"
                'ث', 'س', 'ص' -> "s"
                'ج' -> "j"
                'ح', 'ه' -> "h"
                'خ' -> "kh"
                'د', 'ض' -> "d"
                'ذ', 'ز', 'ظ' -> "z"
                'ر' -> "r"
                'ش' -> "ch"
                'ع' -> "a"
                'غ' -> "gh"
                'ف' -> "f"
                'ق', 'ك' -> "k"
                'ل' -> "l"
                'م' -> "m"
                'ن' -> "n"
                'و', 'ؤ' -> "o"
                'ي', 'ئ' -> "i"
                'q', 'c' -> "k"
                'y' -> "i"
                'u', 'w' -> "o"
                'e' -> "i"
                else -> if (ch.isLetterOrDigit()) ch.toString() else " "
            }
            sb.append(mapped)
        }
        // Collapse repeated adjacent letters ("mohammed" -> "mohamid", "yassine" -> "iasini")
        return sb.toString()
            .replace(Regex("""([a-z0-9])\1+"""), "$1")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun matchScore(query: String, candidateName: String, candidateNumber: String): Int {
        val q = query.trim().lowercase()
        val name = candidateName.trim().lowercase()
        if (q.isEmpty()) return 0

        val qDigits = q.filter { it.isDigit() }
        val cDigits = candidateNumber.filter { it.isDigit() }
        if (qDigits.length >= 4 && cDigits.contains(qDigits)) return 100

        if (name == q) return 100
        // Whole words only: "ali" must not match "Khalid".
        if (containsWords(name, q)) return 90

        // Check known Arabic/Darija aliases
        val expanded = commonAliases[q].orEmpty()
        for (alias in expanded) {
            if (name == alias) return 96
            if (containsWords(name, alias)) return 86
        }

        // Phonetic Arabic <-> Latin skeleton matching
        val qSkel = phoneticSkeleton(q)
        val cSkel = phoneticSkeleton(name)
        if (qSkel.isEmpty() || cSkel.isEmpty()) return 0
        if (cSkel == qSkel) return 92
        if (containsWords(cSkel, qSkel)) return 82

        // Token-level match
        val qTokens = qSkel.split(" ").filter { it.length >= 2 }
        val cTokens = cSkel.split(" ").filter { it.length >= 2 }
        if (qTokens.isNotEmpty() && cTokens.isNotEmpty()) {
            val hits = qTokens.count { qt -> cTokens.any { ct -> ct == qt || (minOf(qt.length, ct.length) >= 4 && levenshtein(qt, ct) <= 1) } }
            if (hits == qTokens.size) return 78
            if (hits > 0) return 60
        }

        val dist = levenshtein(qSkel, cSkel)
        val maxLen = maxOf(qSkel.length, cSkel.length).coerceAtLeast(1)
        val sim = ((1.0 - dist.toDouble() / maxLen) * 100).toInt()
        return if (sim >= 68) sim else 0
    }

    private fun containsWords(text: String, words: String): Boolean = " $text ".contains(" $words ")

    fun resolve(
        context: Context,
        query: String,
        memoryNotes: Map<String, String> = emptyMap(),
        limit: Int = 8
    ): List<ResolvedContact> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()

        val found = ArrayList<ResolvedContact>()
        val country = defaultCountry(context)

        // 1. Direct phone number input
        val rawDigits = q.filter { it.isDigit() }
        if (rawDigits.length >= 8 && q.none { it.isLetter() }) {
            val (norm, wa) = normalizePhone(q, country)
            found.add(ResolvedContact(q, q, norm, wa, 100, "direct_number"))
            return found
        }

        // 2. Check encrypted memory aliases first (e.g. key="ماما" value="+2126..." or "Fatima")
        val expandedQueries = LinkedHashSet<String>().apply { add(q) }
        for ((k, v) in memoryNotes) {
            val sc = matchScore(q, k, "")
            if (sc >= 75) {
                if (PHONE_NOTE.matches(v.trim())) {
                    val (norm, wa) = normalizePhone(v, country)
                    found.add(ResolvedContact(k, v, norm, wa, 99, "memory"))
                } else {
                    // Only a note that is nothing but a name can be an alias; "birthday 12/05" is not one.
                    if (v.none { it.isDigit() } && v.length <= 40) expandedQueries.add(v)
                }
            }
        }

        // 3. Query Android ContactsContract & score with fuzzy bilingual matcher
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val seenNumbers = HashSet<String>()
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0).orEmpty().trim()
                    val num = c.getString(1).orEmpty().trim()
                    if (num.isEmpty()) continue
                    var bestScore = 0
                    for (eq in expandedQueries) {
                        bestScore = maxOf(bestScore, matchScore(eq, name, num))
                    }
                    if (bestScore >= 60) {
                        val (norm, wa) = normalizePhone(num, country)
                        if (seenNumbers.add(wa.ifEmpty { num })) {
                            found.add(ResolvedContact(name, num, norm, wa, bestScore, "contacts"))
                        }
                    }
                }
            }
        }

        return found.sortedByDescending { it.score }.take(limit)
    }

    private const val AMBIGUITY_MARGIN = 5
    private const val MIN_CONFIDENT_SCORE = 75
    private val PHONE_NOTE = Regex("""\+?\d[\d\s().-]{6,}\d""")

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
