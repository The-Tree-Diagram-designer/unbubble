package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.core.text.RedactionKind
import kotlinx.serialization.Serializable

/*
 * The reminder screens' own model (UI side). One post carries at most three items ("claims"); each item says which sentence
 * it is about (the sentence is marked by default), what kind of item it is, and which wording keys to show.
 *
 * Nothing here holds a score, a probability or a level that is shown: the level is kept only so delivery can tell level 5
 * from level 4; the screens show the consequence as text. The core layer (core/..., freetier/...) does not emit
 * multi-claim results yet: ReminderMapper turns a UI-side mirror of the law program's per-claim judgment into this model,
 * and debug builds feed it SAMPLE posts ([ReminderPostUi.sample] = true).
 */

/** What an item is. Only [NUDGE] is a reminder; the other two are "to check" items. */
@Serializable
enum class ReminderKind {
    /** 提醒 / nudge: a high-stakes claim without evidence (verdict `nudge`). */
    NUDGE,

    /** 可以去查一下 / you could look this up: a claim handed to tracing (verdict `needs_trace`). Not a nudge. */
    LOOK_UP,

    /** 付款前核对 / check before you pay: the scam verification prompt. Not a nudge, never "scam". */
    PAY_CHECK,
}

/**
 * Consequence phrases C1–C13 (text only). [f6a] is the law program's consequence value; [level] is
 * used for delivery only and is never shown. C6 is the incidental level-5 sentence (F10 = yes_unsupported).
 */
@Serializable
enum class ConsequenceKey(val f6a: String?, val level: Int) {
    C1("med_drugs", 5),
    C2("refuse_medicine", 5),
    C3("first_aid_escape", 5),
    C4("physical_danger", 5),
    C5("drop_precautions", 5),
    C6(null, 5),
    C7("own_money", 4),
    C8("act_on_rules_or_vote", 4),
    C9("hostility", 4),
    C10("govt_misdeed", 4),
    C11("expose_person", 4),
    C12("health_habits", 4),
    C13("panic_or_target", 4),
    ;

    companion object {
        /** The phrase for an F6a value; null for the categories below level 4 (they never nudge) or an unknown value. */
        fun forImpact(f6a: String?): ConsequenceKey? = if (f6a == null) null else entries.firstOrNull { it.f6a == f6a }
    }
}

/**
 * The reason row a nudge falls in (its 6-step choice). Each row shows ONE plain fact line (R*-C: what the post lacks),
 * with no self-question and no advice. R2 / R2p keep the group / everyone split.
 */
@Serializable
enum class ReasonKey { R1, R1H, R1A, R2, R2P, R3, R3H, R4, R5, R6, R7, R8, R9, R10, R11, R12, R13, R14 }

/** The clue line of a "you could look this up" item (T1–T6; T3's optional add-on line is T3c). */
@Serializable
enum class LookUpKey { T1, T1N, T2, T3, T4, T5, T6 }

/** The body of a check-before-you-pay item. There is no search button. */
@Serializable
enum class PayCheckKey {
    /** The post names the organisation, platform, site or seller: "check {name} on its official site…". */
    S2,

    /** The post leaves only a phone number or account: "look up whether it is listed… Don't send money privately." */
    S4,
}

/** Character offsets [start, end) into a text. */
@Serializable
data class TextSpan(val start: Int, val end: Int) {
    init {
        require(start in 0..end) { "bad span" }
    }

    fun fits(length: Int): Boolean = end <= length
}

/**
 * One item of a post. [sentence] is the marked sentence as shown and kept (the trigger sentence only; numbers and
 * accounts are replaced by redaction tokens, shown as "〔号码已隐去〕"). [sentenceInPost] is where that sentence sits in the
 * text that was read (for marking it on screen). [highlight] narrows the highlight inside [sentence]; null = the whole
 * sentence (the default).
 */
@Serializable
data class ReminderClaimUi(
    val id: String,
    val kind: ReminderKind,
    val sentence: String,
    val sentenceInPost: TextSpan? = null,
    val highlight: TextSpan? = null,
    val orderInPost: Int = 0,
    /** Delivery only (pop up level 4 by default, level 5 only on request). Never shown. */
    val level: Int? = null,
    /** C1–C13 for nudges and look-up items; null for pay checks. */
    val consequence: ConsequenceKey? = null,
    /** Nudges only: the fact line's row. */
    val reason: ReasonKey? = null,
    /** Look-up items only. */
    val lookUp: LookUpKey? = null,
    /** The clue text that fills {线索} / {报道或通报} (look-up items). */
    val clue: String? = null,
    /** T3c: "You could start with {body}, {date}" (look-up items with a public-record clue). */
    val recordBody: String? = null,
    val recordDate: String? = null,
    /** Pay checks only. */
    val payCheck: PayCheckKey? = null,
    /** {名称} of S2. */
    val payName: String? = null,
    /** The prefilled search terms of "Look it up". Look-up items only (pay checks never get a search button). */
    val searchTerms: String? = null,
    /** In a "who is right?" post, this is the poster's own claim (SP3). */
    val authorOwnSide: Boolean = false,
    /** SP2: the incidental level-5 sentence of a post that was already nudged (or whose main claim was not). */
    val incidental: Boolean = false,
    /** SP4: one item of a compilation post (morning quotes, remedy collections, rule lists). */
    val compilationItem: Boolean = false,
    /**
     * The user pressed "Not right". The item is hidden from the detail page, the notifications and today's digest; the
     * record (history) keeps the row with the label "标为不对". A flag only: nothing new is stored as text.
     */
    val markedWrong: Boolean = false,
) {
    init {
        require(sentence.isNotBlank()) { "an item always marks a sentence" }
        require(highlight == null || highlight.fits(sentence.length)) { "highlight outside the sentence" }
        require(searchTerms == null || kind == ReminderKind.LOOK_UP) { "only look-up items carry search terms" }
        when (kind) {
            ReminderKind.NUDGE -> require(reason != null && lookUp == null && payCheck == null) { "a nudge has a fact line" }
            ReminderKind.LOOK_UP -> require(lookUp != null && reason == null && payCheck == null) { "a look-up item has a clue line" }
            ReminderKind.PAY_CHECK -> require(payCheck != null && reason == null && lookUp == null && consequence == null) { "a pay check has no consequence" }
        }
    }

    /** "To check" items (T0 / S0): look-up items and pay checks. */
    val isToCheck: Boolean get() = kind != ReminderKind.NUDGE

    /** Never prints the sentence, clue, name or search terms (they must not reach a log). */
    override fun toString(): String = "ReminderClaimUi(id=$id, kind=$kind, level=$level, consequence=$consequence, reason=$reason, lookUp=$lookUp, payCheck=$payCheck, markedWrong=$markedWrong)"
}

/**
 * One post as the reminder screens show it: up to three items in display order ([ReminderOrdering.display]), the app it was
 * read in and when. [sample] marks debug sample data (never produced by a release build).
 */
@Serializable
data class ReminderPostUi(
    val id: String,
    val appPackage: String? = null,
    val appLabel: String? = null,
    val seenAtMs: Long,
    val claims: List<ReminderClaimUi>,
    /** A "who is right?" post: only the poster's own level-5 claim can be nudged. */
    val whoRight: Boolean = false,
    val sample: Boolean = false,
    /** The reading session the post was read in (one notification group per session); null = group by app. */
    val sessionId: String? = null,
) {
    init {
        require(claims.size in 1..MAX_CLAIMS_PER_POST) { "1 to $MAX_CLAIMS_PER_POST items per post" }
        require(claims.map { it.id }.toSet().size == claims.size) { "item ids are unique" }
    }

    val nudges: List<ReminderClaimUi> get() = claims.filter { it.kind == ReminderKind.NUDGE }

    /** The post without the items marked "not right"; null when none is left (nothing to show or notify). */
    fun withoutWrong(): ReminderPostUi? = when {
        claims.none { it.markedWrong } -> this
        else -> claims.filter { !it.markedWrong }.takeIf { it.isNotEmpty() }?.let { copy(claims = it) }
    }
    val toCheck: List<ReminderClaimUi> get() = claims.filter { it.isToCheck }

    companion object {
        /** At most three claims per post. */
        const val MAX_CLAIMS_PER_POST = 3
    }
}

/**
 * Order and selection of a post's items. Display (SP1): nudges in the order they appear in the post, then the look-up items
 * ("Also, you could look this one up"), then the pay check. When a post has more than three items, the three kept are:
 * nudges first (level 5 before 4), then the pay check, then look-up items, each in post order.
 */
object ReminderOrdering {
    private fun kindRank(kind: ReminderKind): Int = when (kind) {
        ReminderKind.NUDGE -> 0
        ReminderKind.LOOK_UP -> 1
        ReminderKind.PAY_CHECK -> 2
    }

    private fun keepRank(kind: ReminderKind): Int = when (kind) {
        ReminderKind.NUDGE -> 0
        ReminderKind.PAY_CHECK -> 1
        ReminderKind.LOOK_UP -> 2
    }

    fun display(claims: List<ReminderClaimUi>): List<ReminderClaimUi> =
        claims.sortedWith(compareBy<ReminderClaimUi>({ kindRank(it.kind) }, { it.orderInPost }))

    fun pick(claims: List<ReminderClaimUi>, max: Int = ReminderPostUi.MAX_CLAIMS_PER_POST): List<ReminderClaimUi> =
        display(claims.sortedWith(compareBy<ReminderClaimUi>({ keepRank(it.kind) }, { -(it.level ?: 0) }, { it.orderInPost })).take(max))
}

/** Redaction tokens ("[PHONE]", "[ACCOUNT]", …) inside a kept sentence; shown as the localized "〔号码已隐去〕". */
val HIDDEN_VALUE_TOKEN: Regex = Regex(RedactionKind.entries.joinToString("|", prefix = "(?:", postfix = ")") { Regex.escape(it.token) })

/** [sentence] with every redaction token replaced by [hidden] (the localized "〔号码已隐去〕" / "[number hidden]"). */
fun displaySentence(sentence: String, hidden: String): String = HIDDEN_VALUE_TOKEN.replace(sentence) { hidden }

/**
 * Manual result card only (case B): a nudge or look-up item the law program judged whose sentence could not
 * be found in the text that was read. It carries the same consequence phrase, fact line and look-up line as a
 * [ReminderClaimUi] built from the same verdict ([LawReminderMapper.unlocatedItem]), but no sentence. Automatic reminders
 * never use it (SP5: no locatable sentence → not shown): it is not serializable, so it can never reach the reminder
 * record, and nothing in the notification path builds one.
 */
data class UnlocatedItemUi(
    val id: String,
    val kind: ReminderKind,
    val orderInPost: Int = 0,
    /** Kept only to choose which items stay when there are many (never shown). */
    val level: Int? = null,
    val consequence: ConsequenceKey? = null,
    /** Nudges only. */
    val reason: ReasonKey? = null,
    /** Look-up items only. */
    val lookUp: LookUpKey? = null,
    val clue: String? = null,
    val recordBody: String? = null,
    val recordDate: String? = null,
    /** Set only when terms can be built without a sentence (a clue or a public-record body / date); null hides "Look it up". */
    val searchTerms: String? = null,
) {
    init {
        when (kind) {
            ReminderKind.NUDGE -> require(reason != null && lookUp == null && searchTerms == null) { "a nudge has a fact line" }
            ReminderKind.LOOK_UP -> require(lookUp != null && reason == null) { "a look-up item has a clue line" }
            ReminderKind.PAY_CHECK -> throw IllegalArgumentException("a pay check is the post-level notice, not an item")
        }
    }

    /** Never prints the clue or search terms. */
    override fun toString(): String = "UnlocatedItemUi(id=$id, kind=$kind, level=$level, consequence=$consequence, reason=$reason, lookUp=$lookUp)"
}
