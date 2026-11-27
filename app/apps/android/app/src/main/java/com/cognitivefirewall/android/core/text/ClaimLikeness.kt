package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference claim-likeness module: the local claim prefilter (DENY-LIST).
 * Conformance: packages/contracts/vectors/claim-likeness.v1.json (ClaimLikenessVectorsTest, every case exact).
 *
 * A sentence goes on to analysis unless it is clearly not a claim: UI chrome and navigation / button labels, usernames /
 * handles, timestamps, dates and counts alone, numbers-only, emoji / punctuation / symbol-only text, greetings / thanks /
 * laughter, pure questions with no assertion, and very short fragments. Everything else is sent. The claim CUES no
 * longer decide on their own: they RANK sentences when an item has more sendable sentences than the per-item cap, and
 * they tell a question that carries an assertion ("Why do vaccines cause autism?") from a pure one ("What time is it?").
 *
 * This is a COST GUARD, not a classifier: it never decides truth, stance or scam risk, and every rule is surface form
 * only (neutrality). Run it on REDACTED text (after redactSensitive, like splitClaims). Nothing here logs
 * or stores text; results carry codes and numbers only.
 *
 * JS semantics: the lexicon regexes are non-`u` JS regexes, so they are matched on a surrogate-masked copy
 * ([JsRegex] / [Subject]: code-unit counting, see JsCompat.kt); `[\p{L}\p{N}]` (with `u`) is code-point based
 * ([hasLetterOrNumber]). Integer points keep the score exact across ports. The deny-list tables and scanners live in
 * ClaimLikenessDenyList.kt, the cue lexicons in ClaimLikenessPatterns.kt.
 */

/** Finite cue vocabulary, in canonical order (results list cues in this order): positive cues, then deny reasons. */
enum class ClaimCue(val wire: String) {
    NUMBER_OR_PERCENT("number_or_percent"),
    CAUSAL_CONNECTIVE("causal_connective"),
    ABSOLUTE_WORDING("absolute_wording"),
    ATTRIBUTION_OR_CITATION("attribution_or_citation"),
    RUMOR_MARKER("rumor_marker"),
    COMPARATIVE_OR_SUPERLATIVE("comparative_or_superlative"),
    HEALTH_OR_FINANCE_ASSERTION("health_or_finance_assertion"),
    IMPERATIVE_SHARE_REQUEST("imperative_share_request"),
    STANCE_MARKER("stance_marker"),
    EVALUATIVE_OR_NORMATIVE("evaluative_or_normative"),
    GENRE_LABEL("genre_label"),

    // deny reasons: why a text is not sent (it is not sent only when EVERY sentence is denied)
    QUESTION_ONLY("question_only"),
    UI_CHROME("ui_chrome"),
    TOO_SHORT("too_short"),
    GREETING_OR_THANKS("greeting_or_thanks"),
    HANDLE_OR_USERNAME("handle_or_username"),
    TIMESTAMP_OR_COUNT("timestamp_or_count"),
    NUMBERS_ONLY("numbers_only"),
    SYMBOLS_ONLY("symbols_only"),
}

/** Deny reasons in canonical order (the tail of [ClaimCue]). A denied result lists only these. */
val DENY_CLAIM_CUES: List<ClaimCue> = listOf(
    ClaimCue.QUESTION_ONLY,
    ClaimCue.UI_CHROME,
    ClaimCue.TOO_SHORT,
    ClaimCue.GREETING_OR_THANKS,
    ClaimCue.HANDLE_OR_USERNAME,
    ClaimCue.TIMESTAMP_OR_COUNT,
    ClaimCue.NUMBERS_ONLY,
    ClaimCue.SYMBOLS_ONLY,
)

/** Cues that add points, in canonical order. */
val POSITIVE_CLAIM_CUES: List<ClaimCue> = listOf(
    ClaimCue.NUMBER_OR_PERCENT,
    ClaimCue.CAUSAL_CONNECTIVE,
    ClaimCue.ABSOLUTE_WORDING,
    ClaimCue.ATTRIBUTION_OR_CITATION,
    ClaimCue.RUMOR_MARKER,
    ClaimCue.COMPARATIVE_OR_SUPERLATIVE,
    ClaimCue.HEALTH_OR_FINANCE_ASSERTION,
    ClaimCue.IMPERATIVE_SHARE_REQUEST,
    ClaimCue.STANCE_MARKER,
    ClaimCue.EVALUATIVE_OR_NORMATIVE,
    ClaimCue.GENRE_LABEL,
)

/**
 * Integer points per cue (a cue counts once however often it matches). Since the deny-list change the points only RANK
 * sendable sentences ([selectClaimSentences] over its cap) and decide whether a question carries an assertion
 * ([QUESTION_ASSERTION_POINTS]). Sourcing, hearsay and an explicit opinion / satire label are strong alone; every other
 * cue needs a second one. Opinion cues never score anything ("opinion is labeled").
 */
val CLAIM_CUE_POINTS: Map<ClaimCue, Int> = linkedMapOf(
    ClaimCue.NUMBER_OR_PERCENT to 25,
    ClaimCue.CAUSAL_CONNECTIVE to 25,
    ClaimCue.ABSOLUTE_WORDING to 25,
    ClaimCue.ATTRIBUTION_OR_CITATION to 40,
    ClaimCue.RUMOR_MARKER to 40,
    ClaimCue.COMPARATIVE_OR_SUPERLATIVE to 15,
    ClaimCue.HEALTH_OR_FINANCE_ASSERTION to 20,
    ClaimCue.IMPERATIVE_SHARE_REQUEST to 25,
    ClaimCue.STANCE_MARKER to 15,
    ClaimCue.EVALUATIVE_OR_NORMATIVE to 20,
    ClaimCue.GENRE_LABEL to 40,
)

/** Points removed from the (ranking) score when every sendable sentence is a question. */
const val QUESTION_ONLY_PENALTY: Int = 30

/**
 * A non-rhetorical question is DENIED (`question_only`, "pure question") when its own cue points are below this: it needs
 * one strong cue (sourcing, hearsay, a genre label) or two cues to count as carrying an assertion. Same value as the old
 * allow-list threshold, kept as [CLAIM_LIKENESS_THRESHOLD_POINTS].
 */
const val QUESTION_ASSERTION_POINTS: Int = 35

/** Legacy name of [QUESTION_ASSERTION_POINTS] (the former allow-list threshold); score scale 0.35. */
const val CLAIM_LIKENESS_THRESHOLD_POINTS: Int = QUESTION_ASSERTION_POINTS
const val CLAIM_LIKENESS_THRESHOLD: Double = CLAIM_LIKENESS_THRESHOLD_POINTS / 100.0

/**
 * Minimum NEGATION-NEUTRAL weight ([claimWeight]: Han characters + ASCII letter/digit runs after
 * CLAIM_WEIGHT_IGNORED_PATTERNS) of the sendable sentences, metadata included; below it the text is `too_short`. A claim
 * and its negation always get the same decision ("Masks work." / "Masks don't work.", 能治癌 / 不能治癌).
 */
fun claimLikenessMinWeight(lang: TextLanguage): Int = if (lang == TextLanguage.ZH) 3 else 2

/**
 * The pure-question clause rule keeps the first deny-list limits (on [claimWeight]): a clause before the question at
 * least this heavy, and not greeting-only, states something, while "Dinner tonight, are you coming?" stays a pure question.
 */
fun questionClauseMinWeight(lang: TextLanguage): Int = if (lang == TextLanguage.ZH) 4 else 3

/** Default cap of [selectClaimSentences]. */
const val DEFAULT_MAX_CLAIM_SENTENCES: Int = 5

/**
 * Deprecated since the deny-list change: every sendable neighbour is sent while there is room, so a
 * money/credential/act-now setup sentence no longer needs a context rule. Kept (and published) so the cue table and the
 * vector file keep their shape.
 */
val CONTEXT_CLAIM_CUES: List<ClaimCue> = listOf(ClaimCue.HEALTH_OR_FINANCE_ASSERTION, ClaimCue.IMPERATIVE_SHARE_REQUEST)

/** Never contains text: a form score for cost control, never a truth or risk probability. */
data class ClaimLikeness(
    /** Ranking score: clamp(points, 0, 100) / 100 over the sendable sentences (0 when nothing is sendable). */
    val score: Double,
    /** Deny-list decision: false only when every sentence is clearly not a claim. */
    val likelyClaim: Boolean,
    /**
     * Distinct cues in [ClaimCue] order. Sendable: the positive cues of the sendable (and hashtag-only) sentences, plus
     * QUESTION_ONLY when all of them are questions. Denied: score 0 and only the deny reasons found ([DENY_CLAIM_CUES]).
     */
    val cues: List<ClaimCue>,
)

// ------------------------------------------------------------------------------------- lexicon support

private const val LATIN_HEAD = "(?:^|[^A-Za-z])(?:"
private const val LATIN_TAIL = ")(?![A-Za-z])"

/** One published pattern (`source` + `flags` of the vector file) and its compiled form ([javaRegexSource]). */
internal class CuePattern(val source: String, val ignoreCase: Boolean, private val needsAsciiLetter: Boolean) {
    private val regex = JsRegex(javaRegexSource(source, foldAsciiCase = ignoreCase), asciiLowerSubject = ignoreCase)

    /** The compiled engine pattern, never with engine flags ([javaRegexSource]); for tests. */
    internal val compiled: java.util.regex.Pattern get() = regex.pattern

    val flags: String get() = if (ignoreCase) "i" else ""

    /** Skipping a Latin pattern on letter-free text is a pure speed-up (it cannot match there). */
    fun matches(subject: Subject, hasLatin: Boolean): Boolean = (hasLatin || !needsAsciiLetter) && regex.test(subject)
}

/** Latin keywords: bounded by non-letters on both sides, case-insensitive. Entries are regex fragments. */
internal fun latin(vararg entries: String): CuePattern = CuePattern(LATIN_HEAD + entries.joinToString("|") + LATIN_TAIL, true, true)

/** Han (and other case-sensitive) fragments: plain alternation. CJK characters need no boundary. */
internal fun plain(vararg entries: String): CuePattern = CuePattern("(?:" + entries.joinToString("|") + ")", false, false)

internal fun raw(source: String, ignoreCase: Boolean = false): CuePattern = CuePattern(source, ignoreCase, false)

private fun hasAsciiLetter(s: String): Boolean = s.any { isAsciiLetterCode(it.code) }

// ------------------------------------------------------------------------------------- evaluation

/**
 * ASCII letter/digit, Han (BMP, and planes 2-3 via their high surrogates D840-D8BF), kana or Hangul: what a
 * question mark must have nothing of after it. Emoji (high surrogates D83C-D83E) are not words.
 */
private fun isWordUnit(code: Int): Boolean =
    code in 0x30..0x39 ||
        code in 0x41..0x5A ||
        code in 0x61..0x7A ||
        code in 0x3040..0x30FF ||
        code in 0x3400..0x9FFF ||
        code in 0xAC00..0xD7AF ||
        code in 0xF900..0xFAFF ||
        code in 0xD840..0xD8BF

/**
 * A sentence is a question when its last '?' (NFKC folds '？') is followed by no word character, or when its
 * last word character is the zh question particle 吗 (OCR and chat often drop the '?').
 */
fun isQuestionSentence(sentence: String): Boolean {
    var last = sentence.length - 1
    while (last >= 0 && !isWordUnit(sentence[last].code)) last--
    if (last >= 0 && sentence[last] == '吗') return true
    val q = sentence.lastIndexOf('?')
    return q >= 0 && q > last
}

private fun isRhetorical(sentence: String): Boolean {
    val subject = Subject(sentence)
    val latinText = hasAsciiLetter(sentence)
    return RHETORICAL_QUESTION_PATTERNS.any { it.matches(subject, latinText) }
}

/** Same result as `parts.reduce(joinFragments, '')` without re-flattening a growing string (linear). */
private fun joinAll(parts: List<String>): String {
    val out = StringBuilder()
    var prevLast = -1
    var first = true
    for (p in parts) {
        if (p.isEmpty()) continue
        if (!first) out.append(if (isCjkCodeUnit(prevLast) && isCjkCodeUnit(p[0].code)) "" else " ")
        out.append(p)
        prevLast = p[p.length - 1].code
        first = false
    }
    return out.toString()
}

private fun sortCues(cues: Collection<ClaimCue>): List<ClaimCue> = ClaimCue.entries.filter { it in cues }

/** Positive cues found anywhere in [body] (canonical order) and their summed points. */
private class PositiveCues(val cues: MutableList<ClaimCue>, val points: Int)

private fun positiveCues(body: String): PositiveCues {
    val cues = ArrayList<ClaimCue>()
    var points = 0
    val subject = Subject(body)
    val latinText = hasAsciiLetter(body)
    for (cue in POSITIVE_CLAIM_CUES) {
        if (CLAIM_CUE_PATTERNS.getValue(cue).any { it.matches(subject, latinText) }) {
            cues += cue
            points += CLAIM_CUE_POINTS.getValue(cue)
        }
    }
    return PositiveCues(cues, points)
}

/** positiveCues(text).points >= min, stopping at the first cue that reaches it (same answer, less work). */
private fun cuePointsReach(text: String, min: Int): Boolean {
    val subject = Subject(text)
    val latinText = hasAsciiLetter(text)
    var points = 0
    for (cue in POSITIVE_CLAIM_CUES) {
        if (CLAIM_CUE_PATTERNS.getValue(cue).none { it.matches(subject, latinText) }) continue
        points += CLAIM_CUE_POINTS.getValue(cue)
        if (points >= min) return true
    }
    return false
}

/** Clause separators inside a sentence (NFKC folds the full-width forms to these); published as `clauseSeparatorPattern`. */
internal const val CLAUSE_SEPARATOR_SOURCE: String = "[,;:、]"
private const val CLAUSE_SEPARATORS: String = ",;:、"

/** JS `sentence.split(/[,;:、]/)` (empty pieces kept, including a trailing one). */
private fun splitClauses(sentence: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    for (i in sentence.indices) {
        if (CLAUSE_SEPARATORS.indexOf(sentence[i]) >= 0) {
            out += sentence.substring(start, i)
            start = i + 1
        }
    }
    out += sentence.substring(start)
    return out
}

/**
 * A pure question: a non-rhetorical question whose own cue points are below [QUESTION_ASSERTION_POINTS] and whose clauses
 * BEFORE the last one (split at , ; : 、) are each below [minWeight] ([claimWeight], so a clause and its negation weigh the
 * same) or greeting-only (after metadata stripping). "Hey, are you coming tonight?" is pure; a statement before a tag question is sent.
 */
private fun isPureQuestion(sentence: String, minWeight: Int): Boolean {
    if (!isQuestionSentence(sentence) || isRhetorical(sentence)) return false
    val clauses = splitClauses(sentence)
    for (k in 0 until clauses.size - 1) {
        val c = clauses[k]
        if (!(claimWeight(c) < minWeight || isGreetingOnly(stripClaimMetadata(c).core))) return false
    }
    return !cuePointsReach(sentence, QUESTION_ASSERTION_POINTS)
}

/** [denyReason] plus whether a denied sentence is hashtag context ([isHashtagContext], from the same stripped core). */
private class DenyDetail(val reason: ClaimCue?, val hashtagContext: Boolean)

private val SENDABLE = DenyDetail(null, false)

/** `knownNotChrome`: the caller already checked isUiChrome(sentence) (a pure speed-up when nothing was stripped). */
private fun denyDetail(sentence: String, lang: TextLanguage, knownNotChrome: Boolean): DenyDetail {
    val (core, kind) = stripClaimMetadata(sentence)
    var ui: UiOrHashtag? = null
    fun uiOf(): UiOrHashtag = ui ?: uiOrHashtagOnly(core).also { ui = it }
    fun deny(reason: ClaimCue): DenyDetail =
        DenyDetail(reason, kind != MetadataKind.HANDLE_OR_USERNAME && core.indexOf('#') >= 0 && uiOf().found && uiOf().only)
    if (!hasLetter(core)) return deny(kind?.cue ?: if (hasNumber(core)) ClaimCue.NUMBERS_ONLY else ClaimCue.SYMBOLS_ONLY)
    if (!(knownNotChrome && kind == null) && isUiChrome(core)) return deny(kind?.cue ?: ClaimCue.UI_CHROME)
    if (uiOf().only) return deny(kind?.cue ?: ClaimCue.UI_CHROME)
    if (isGreetingOnly(core)) return deny(ClaimCue.GREETING_OR_THANKS)
    if (isPureQuestion(sentence, questionClauseMinWeight(lang))) return deny(ClaimCue.QUESTION_ONLY)
    return SENDABLE
}

/**
 * Why one (normalized, content-bearing) sentence is clearly not a claim, or null when it is sendable. In order:
 * 1. strip CLAIM_METADATA_PATTERNS; no letter left: the strongest metadata kind removed, else NUMBERS_ONLY (or
 *    SYMBOLS_ONLY without a number);
 * 2. what is left is UI chrome ([isUiChrome]): the metadata kind, else UI_CHROME;
 * 3. what is left is only hashtags and / or UI labels ([stripHashtags], [isUiLabelOnly]): the metadata kind, else UI_CHROME;
 * 4. what is left is greetings / thanks / laughter only ([isGreetingOnly]): GREETING_OR_THANKS;
 * 5. a pure question (no assertion in its cues or in a clause before the question): QUESTION_ONLY.
 * Length is judged on the whole sendable remainder ([claimLikeness]), not per sentence.
 */
fun sentenceDenyReason(sentence: String, lang: TextLanguage = TextLanguage.UND): ClaimCue? = denyDetail(sentence, lang, false).reason

/** Content sentences of a text with chrome lines, chrome-only and symbol-only sentences removed (splitClaims rules). */
private class ContentSentences(val sentences: List<String>, val dropped: Set<ClaimCue>)

private fun contentSentences(text: String): ContentSentences {
    val dropped = HashSet<ClaimCue>()
    fun keep(s: String): Boolean = when {
        s.isEmpty() -> false
        !hasLetterOrNumber(s) -> {
            if (s.jsTrim().isNotEmpty()) dropped += ClaimCue.SYMBOLS_ONLY
            false
        }
        isUiChrome(s) -> {
            dropped += ClaimCue.UI_CHROME
            false
        }
        else -> true
    }
    val lines = normalizeText(text, keepLineBreaks = true).split('\n').filter(::keep)
    val sentences = splitSentences(joinAll(lines)).filter(::keep)
    return ContentSentences(sentences, dropped)
}

private val DENIED_TOO_SHORT = ClaimLikeness(0.0, false, listOf(ClaimCue.TOO_SHORT))

private fun denied(reasons: Collection<ClaimCue>): ClaimLikeness {
    val cues = sortCues(reasons)
    return if (cues.isEmpty()) DENIED_TOO_SHORT else ClaimLikeness(0.0, false, cues)
}

/**
 * Deny-list decision for [text] (one sentence or a whole message; raw or already redacted).
 *
 * 1. Normalize; drop lines and sentences that are only UI chrome (UI_CHROME) or have no letter or number (SYMBOLS_ONLY).
 * 2. Every remaining sentence gets its deny reason ([sentenceDenyReason]); the others are SENDABLE.
 * 3. No sendable sentence, or their length below [claimLikenessMinWeight] (TOO_SHORT): denied — score 0, likelyClaim
 *    false, cues = the deny reasons found (empty text: TOO_SHORT). Length = the sum of [claimWeight] over the sendable
 *    sentences (whole sentences: a date can be the point) plus the hashtag-context sentences ([isHashtagContext]: a tag
 *    names the subject of a short neighbour, "塌了！#洛川大桥"; alone it is never sent). Cues are found in the same sentences.
 * 4. Otherwise likelyClaim true; points = [CLAIM_CUE_POINTS] of the positive cues found in those sentences, minus
 *    [QUESTION_ONLY_PENALTY] (and cue QUESTION_ONLY) when all sendable sentences are questions;
 *    score = clamp(points, 0, 100) / 100 (ranking only).
 *
 * Both lexicons always apply (code-switched "100%保本", "VIP群"); [lang] only picks the length thresholds, and UND is
 * resolved with [detectLanguage].
 */
fun claimLikeness(text: String, lang: TextLanguage = TextLanguage.UND): ClaimLikeness {
    val content = contentSentences(text)
    if (content.sentences.isEmpty()) return denied(content.dropped)
    val effective = if (lang == TextLanguage.UND) detectLanguage(joinAll(content.sentences)) else lang
    val reasons = HashSet<ClaimCue>(content.dropped)
    val sendable = ArrayList<String>()
    // Hashtag-only sentences are never sent on their own, but they travel with a sendable neighbour (selection returns
    // whole claims): they name its subject or label it ("… #satire"), so they count for length and cues.
    val counted = ArrayList<String>()
    var weight = 0
    for (s in content.sentences) {
        val d = denyDetail(s, effective, true)
        if (d.reason == null) {
            sendable += s
        } else {
            reasons += d.reason
            if (!d.hashtagContext) continue
        }
        counted += s
        weight += claimWeight(s)
    }
    if (sendable.isEmpty()) return denied(reasons)
    if (weight < claimLikenessMinWeight(effective)) return denied(reasons + ClaimCue.TOO_SHORT)
    val body = joinAll(counted)

    val found = positiveCues(body)
    val cues = found.cues
    var points = found.points
    if (sendable.all { isQuestionSentence(it) && !isRhetorical(it) }) {
        cues += ClaimCue.QUESTION_ONLY
        points -= QUESTION_ONLY_PENALTY
    }
    return ClaimLikeness(score = points.coerceIn(0, 100) / 100.0, likelyClaim = true, cues = sortCues(cues))
}

private class ScoredClaim(val index: Int, val likeness: ClaimLikeness)

/** Score desc, then position asc (the TS `sort` comparator; Kotlin's sort is stable like JS's). */
private val BY_RANK: Comparator<ScoredClaim> = compareByDescending<ScoredClaim> { it.likeness.score }.thenBy { it.index }

/**
 * Segmentation-level selection (run on REDACTED text, like splitClaims; empty = analyse nothing).
 *
 * 1. claims = splitClaims(text, lang, maxChars) (chrome lines dropped, tiny fragments merged, length capped).
 * 2. Sendable claims: `claimLikeness(claim, lang).likelyClaim` (the deny-list above). None: empty.
 * 3. At most [max] of them: all when they fit, else ranked by score (desc), then position (asc).
 * 4. While there is room under [max], hashtag-context claims ([isHashtagContext]) travel with them, first ones first:
 *    a trailing "#业主群段子" or "#satire" is the label the analysis needs, and a tag alone is never analysed.
 * 5. Returned in original order (a subset of splitClaims).
 *
 * @throws IllegalArgumentException when [max] is negative (TS RangeError).
 */
fun selectClaimSentences(
    text: String,
    lang: TextLanguage = TextLanguage.UND,
    max: Int = DEFAULT_MAX_CLAIM_SENTENCES,
    maxChars: Int? = null,
): List<String> {
    require(max >= 0) { "max must be a non-negative integer" }
    if (max == 0) return emptyList()
    val effective = if (lang == TextLanguage.UND) detectLanguage(normalizeText(text)) else lang
    val claims = splitClaims(text, effective, maxChars)
    val scored = claims.mapIndexed { i, claim -> ScoredClaim(i, claimLikeness(claim, effective)) }
    val sendable = scored.filter { it.likeness.likelyClaim }
    if (sendable.isEmpty()) return emptyList()
    val picked = if (sendable.size <= max) sendable else sendable.sortedWith(BY_RANK).take(max)
    val context = scored.filter { !it.likeness.likelyClaim && isHashtagContext(claims[it.index]) }.take(max - picked.size)
    return (picked + context).map { it.index }.sorted().map { claims[it] }
}
