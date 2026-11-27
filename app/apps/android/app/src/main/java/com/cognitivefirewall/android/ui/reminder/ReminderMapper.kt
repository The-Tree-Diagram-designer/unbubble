package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.core.text.redactSensitive

/*
 * From the core layer's result to the reminder screens' model.
 *
 * The law program already decides each claim of a post separately (LawProgram118: verdict, F6a consequence value and
 * level, F7 evidence option, F2 / F8 / F9 / F10, nudge and trace scope), but the pipeline does not hand those per-claim
 * values to the UI yet (core/..., freetier/... belong to the reading flow). [PostJudgment] is the UI-side mirror of what
 * that hand-over has to carry; whoever connects the core fills it from the law program's per-claim records and calls
 * [ReminderMapper.map]. Until then debug builds build [PostJudgment]s by hand (SAMPLE data, debug/reminder).
 *
 * Every value string is the law pack's own (facts-schema / LawProgram118.HANDLED), never a translation.
 */

/** One claim's judgment, as the law program gives it. */
data class ClaimJudgment(
    /** `nudge`, `needs_trace`, `no_nudge`, `not_judged` (the post-level `scam_*` verdicts go to [PayCheckJudgment] / the scam alert). */
    val verdict: String,
    /** The marked sentence. Blank = nothing to mark (SP5: no reminder, no to-check item). */
    val sentence: String,
    /** Where [sentence] sits in the text that was read; null = the App could not find it on screen (SP5). */
    val sentenceInPost: TextSpan?,
    val orderInPost: Int,
    /** F6a level (0..5). */
    val level: Int? = null,
    /** F6a value (`med_drugs`, `hostility`, …). */
    val impact: String? = null,
    val f2: String? = null,
    val f7: String? = null,
    val f8: String? = null,
    val f9: String? = null,
    /** The attached level-5 sentence (F10 = `yes_unsupported`, nudge scope "incidental sentence"). */
    val incidental: Boolean = false,
    /** Part of [sentence] to highlight; null = the whole sentence. */
    val highlight: TextSpan? = null,
    /** The visible clue: document or report name, case number, body + date… */
    val clue: String? = null,
    /** REPSRC: the news is attributed to a named report or notice (T2). */
    val clueIsReport: Boolean = false,
    /** T3c parts: the public body and the date to start from. */
    val recordBody: String? = null,
    val recordDate: String? = null,
    /** The post quotes from a document (F7 = S or P at level 4+; T6). */
    val quotesOriginal: Boolean = false,
    /** The poster's own side of a "who is right?" post. */
    val authorOwnSide: Boolean = false,
    /** SP4: one item of a compilation post. */
    val compilationItem: Boolean = false,
) {
    /** Never prints the sentence or clue. */
    override fun toString(): String = "ClaimJudgment(verdict=$verdict, level=$level, impact=$impact, f7=$f7, f8=$f8, f9=$f9, f2=$f2)"
}

/** The post-level scam verification prompt (F5 = `check`, verdict `scam_verify`). */
data class PayCheckJudgment(
    val sentence: String,
    val sentenceInPost: TextSpan?,
    val orderInPost: Int,
    /** The organisation, platform, site or seller the post names; null when it names none. */
    val name: String? = null,
    /** The post leaves only a phone number, QQ / WeChat id, e-mail, personal wallet or personal payment code. */
    val contactOnly: Boolean = false,
) {
    override fun toString(): String = "PayCheckJudgment(contactOnly=$contactOnly, named=${name != null})"
}

data class PostJudgment(
    val postId: String,
    val appPackage: String?,
    val appLabel: String?,
    val seenAtMs: Long,
    val claims: List<ClaimJudgment>,
    val payCheck: PayCheckJudgment? = null,
    val whoRight: Boolean = false,
    /** Debug sample data, never real reading. */
    val sample: Boolean = false,
    /** The reading session (stitched) this post belongs to; groups its notifications. */
    val sessionId: String? = null,
)

/** Core result → reminder screens. Null when nothing in the post is shown (no nudge, no to-check item, or SP5). */
fun interface ReminderMapper {
    fun map(post: PostJudgment): ReminderPostUi?
}

/** The law-program mapping: consequence, reason line (its 6-step choice), clue and pay check. */
object LawReminderMapper : ReminderMapper {
    private val HEALTH = setOf("med_drugs", "refuse_medicine", "health_habits")
    private val DO_IT = setOf("first_aid_escape", "physical_danger")
    private val SPECIFIC_L = mapOf(
        "L_scope_exceeded" to ReasonKey.R3,
        "L_hearsay" to ReasonKey.R4,
        "L_speaker_only" to ReasonKey.R5,
        "L_unseen_media" to ReasonKey.R6,
        "L_media_relay" to ReasonKey.R8,
        "L_vague_study" to ReasonKey.R9,
        "L_self_serving" to ReasonKey.R10,
        "L_self_citation" to ReasonKey.R11,
    )
    private val ID = Regex("[^A-Za-z0-9_-]")

    /** The reason row: the first rule that applies. */
    fun reasonFor(c: ClaimJudgment): ReasonKey {
        val health = c.impact in HEALTH
        return when {
            c.incidental -> ReasonKey.R7
            c.f9 == "generalised" -> if (c.impact == "hostility") ReasonKey.R2 else ReasonKey.R2P
            c.f7 in SPECIFIC_L -> SPECIFIC_L.getValue(c.f7!!).let { if (it == ReasonKey.R3 && health) ReasonKey.R3H else it }
            c.f7 == "L_none" && c.f8 == "named_weak_source" -> ReasonKey.R14
            c.f7 == "L_none" && c.f2 == "unsourced_news" -> ReasonKey.R12
            c.f7 == "L_none" && c.f2 == "doubting_forward" -> ReasonKey.R13
            health -> ReasonKey.R1H
            c.impact in DO_IT -> ReasonKey.R1A
            else -> ReasonKey.R1
        }
    }

    /**
     * The clue line. Order (most specific first): a quoted document (T6), an
     * unseen video or link with a clue (T4), doubt about who published it (T5), a named report (T2), a named source (T1 /
     * T1n), a public record (T3); anything else says it names a specific source (T1n).
     */
    fun lookUpFor(c: ClaimJudgment): LookUpKey {
        val clue = c.clue?.takeIf { it.isNotBlank() }
        return when {
            c.quotesOriginal -> LookUpKey.T6
            c.f7 == "L_unseen_media" && clue != null -> LookUpKey.T4
            c.f8 == "attribution_doubt" -> LookUpKey.T5
            c.clueIsReport -> if (clue != null) LookUpKey.T2 else LookUpKey.T1N
            c.f8 == "named_primary_source" -> if (clue != null) LookUpKey.T1 else LookUpKey.T1N
            c.f8 == "public_record_expected" -> LookUpKey.T3
            else -> LookUpKey.T1N
        }
    }

    override fun map(post: PostJudgment): ReminderPostUi? {
        val base = ID.replace(post.postId, "_").take(48).ifEmpty { "post" }
        val items = ArrayList<ReminderClaimUi>()
        post.claims.forEachIndexed { i, c -> toItem(c, "${base}_c$i")?.let(items::add) }
        post.payCheck?.let { p -> toPayCheck(p, "${base}_p")?.let(items::add) }
        if (items.isEmpty()) return null
        return ReminderPostUi(
            id = base,
            appPackage = post.appPackage,
            appLabel = post.appLabel,
            seenAtMs = post.seenAtMs,
            claims = ReminderOrdering.pick(items),
            whoRight = post.whoRight,
            sample = post.sample,
            sessionId = post.sessionId?.let { ID.replace(it, "_").take(48) },
        )
    }

    private fun toItem(c: ClaimJudgment, id: String): ReminderClaimUi? {
        val kind = when (c.verdict) {
            "nudge" -> ReminderKind.NUDGE
            "needs_trace" -> ReminderKind.LOOK_UP
            else -> return null
        }
        // SP5: no markable sentence, or not found in what was read → nothing is shown (counted elsewhere).
        if (c.sentence.isBlank() || c.sentenceInPost == null) return null
        val (sentence, highlight) = kept(c.sentence, c.highlight)
        val consequence = if (c.incidental) ConsequenceKey.C6 else ConsequenceKey.forImpact(c.impact)
        val level = if (c.incidental) 5 else c.level ?: consequence?.level
        return when (kind) {
            ReminderKind.NUDGE -> ReminderClaimUi(
                id = id, kind = kind, sentence = sentence, sentenceInPost = c.sentenceInPost, highlight = highlight,
                orderInPost = c.orderInPost, level = level, consequence = consequence, reason = reasonFor(c),
                authorOwnSide = c.authorOwnSide, incidental = c.incidental, compilationItem = c.compilationItem,
            )
            else -> {
                val lookUp = lookUpFor(c)
                ReminderClaimUi(
                    id = id, kind = kind, sentence = sentence, sentenceInPost = c.sentenceInPost, highlight = highlight,
                    orderInPost = c.orderInPost, level = level, consequence = consequence, lookUp = lookUp,
                    clue = c.clue?.trim()?.takeIf { it.isNotEmpty() && lookUp in CLUE_KEYS },
                    recordBody = c.recordBody?.trim()?.takeIf { it.isNotEmpty() && lookUp == LookUpKey.T3 },
                    recordDate = c.recordDate?.trim()?.takeIf { it.isNotEmpty() && lookUp == LookUpKey.T3 },
                    searchTerms = SearchTerms.build(sentence, c.clue, c.recordBody, c.recordDate),
                    authorOwnSide = c.authorOwnSide, compilationItem = c.compilationItem,
                )
            }
        }
    }

    /**
     * Manual result card only (case B): a nudge or needs-trace claim whose sentence was not located, as an
     * item without a sentence. Same consequence phrase ([ConsequenceKey.forImpact]), fact line ([reasonFor]) and look-up line
     * ([lookUpFor]) as [map] would give the located claim. Null for anything else: a located claim (it goes through [map]), an
     * incidental level-5 claim (the card's own one-line case C), or a verdict that is neither nudge nor needs-trace. [map]
     * itself still drops every unlocated claim, so automatic reminders are unchanged.
     *
     * "Look it up": the search terms normally come from the marked sentence; without one they are built only from a clue or a
     * public-record body / date. The reading flow's ClaimVerdict carries none of these today, so in practice no button.
     */
    fun unlocatedItem(c: ClaimJudgment, id: String): UnlocatedItemUi? {
        val kind = when (c.verdict) {
            "nudge" -> ReminderKind.NUDGE
            "needs_trace" -> ReminderKind.LOOK_UP
            else -> return null
        }
        if (c.incidental || (c.sentence.isNotBlank() && c.sentenceInPost != null)) return null
        val consequence = ConsequenceKey.forImpact(c.impact)
        val level = c.level ?: consequence?.level
        if (kind == ReminderKind.NUDGE) {
            return UnlocatedItemUi(id = id, kind = kind, orderInPost = c.orderInPost, level = level, consequence = consequence, reason = reasonFor(c))
        }
        val lookUp = lookUpFor(c)
        val clue = c.clue?.trim()?.takeIf { it.isNotEmpty() && lookUp in CLUE_KEYS }
        val body = c.recordBody?.trim()?.takeIf { it.isNotEmpty() && lookUp == LookUpKey.T3 }
        val date = c.recordDate?.trim()?.takeIf { it.isNotEmpty() && lookUp == LookUpKey.T3 }
        val anyLead = listOf(c.clue, c.recordBody, c.recordDate).any { !it.isNullOrBlank() }
        return UnlocatedItemUi(
            id = id, kind = kind, orderInPost = c.orderInPost, level = level, consequence = consequence, lookUp = lookUp,
            clue = clue, recordBody = body, recordDate = date,
            searchTerms = if (anyLead) SearchTerms.build("", c.clue, c.recordBody, c.recordDate) else null,
        )
    }

    private fun toPayCheck(p: PayCheckJudgment, id: String): ReminderClaimUi? {
        if (p.sentence.isBlank() || p.sentenceInPost == null) return null
        val (sentence, _) = kept(p.sentence, null)
        // S2 fills {名称}; without a name (or with only a contact left) S4 applies. Numbers and accounts are never repeated.
        val name = p.name?.let { redactSensitive(it, normalize = false).text.trim() }?.takeIf { it.isNotEmpty() && !HIDDEN_VALUE_TOKEN.containsMatchIn(it) }
        val key = if (!p.contactOnly && name != null) PayCheckKey.S2 else PayCheckKey.S4
        return ReminderClaimUi(
            id = id, kind = ReminderKind.PAY_CHECK, sentence = sentence, sentenceInPost = p.sentenceInPost,
            orderInPost = p.orderInPost, payCheck = key, payName = if (key == PayCheckKey.S2) name else null,
        )
    }

    /**
     * The sentence as kept and shown: best-effort on-device redaction (numbers, accounts, e-mail, wallet addresses →
     * tokens shown as "〔号码已隐去〕"). When redaction changed the text, a narrower highlight no longer lines up and
     * falls back to the whole sentence.
     */
    private fun kept(sentence: String, highlight: TextSpan?): Pair<String, TextSpan?> {
        val redacted = redactSensitive(sentence.trim(), normalize = false).text.trim()
        val span = if (redacted == sentence && highlight != null && highlight.fits(redacted.length) && highlight.end > highlight.start) highlight else null
        return redacted to span
    }

    private val CLUE_KEYS = setOf(LookUpKey.T1, LookUpKey.T2)
}
