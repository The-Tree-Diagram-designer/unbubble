package com.cognitivefirewall.android.core.contracts

/*
 * What the on-device law program decided about ONE main claim of a post (law v3.33, MULTI-1 = G2.1 第 4 追加款第三项:
 * each main claim is judged on its own and the reminder names its sentence), handed to the UI. Pipeline:
 *
 *   StudentModelOutput (freetier/model: up to 3 claim slots, claim count, fact heads, one F4 pointer per slot)
 *     -> MultiClaimDecoder (facts of the post + facts of each claim + where each claim's sentence is)
 *     -> LawProgram118.decideUnsure (claims form)                    -> List<ClaimVerdict> (this file)
 *
 * The UI maps it to its own reminder model (ReminderUi, in the ui package). Fact verdicts that present nothing (no_nudge, not_judged) are
 * not ClaimVerdicts. The reading layer (core/reading) decides WHEN a verdict may be shown (only the sentence that was on
 * screen while the user dwelled; scam entries at once); this class only says WHAT was decided. Results are PRELIMINARY: the
 * program follows the law, the facts come from a small on-device model; it is not a fact-check.
 *
 * PRIVACY: [sentenceText] is the flagged sentence itself, allowed only for the reminder detail page and the on-device reminder
 * history (app-private storage, never backed up off the phone, viewable and deletable). It must never reach logs,
 * telemetry, test snapshots or anything that can leave the phone; [toString] leaves it out. Every other field is text-free.
 */

/** The four kinds of verdict the UI may present. */
enum class ClaimVerdictKind {
    /** 提醒: the law nudges this claim (fact channel `nudge`; consequence level ≥ 4, G1.5). */
    NUDGE,
    /**
     * 待溯源: whether to nudge depends on a source the text names or a record it implies (G2.13 追加款第二项, mark V). The phone
     * has no tracing layer and no network: the law says no nudge until tracing exists, so today this can only be shown as a
     * "check it yourself" lead ([ClaimVerdict.searchLead]); whether to show it at all is a product decision.
     */
    NEEDS_TRACE,
    /**
     * 诈骗核实: F5 `check` = the reader's verification prompt (G2.12 第 4 追加款): check the named organisation / platform
     * through its public channel before paying or contacting. NOT a scam finding, not a nudge. POST-level (no claim, no sentence).
     */
    SCAM_VERIFY,
    /** 诈骗警示: F5 `strong` (G2.12): a separate warning; the post then carries no fact reminders. POST-level. */
    SCAM_WARNING,
}

/** Which sentence a verdict is about. */
enum class ClaimScope {
    /** The claim's own sentence (its F4 pointer). */
    MAIN_CLAIM,
    /**
     * The incidental level-5 sentence of F10 (G2.8 第十一项, constitution 5(4)): the claim itself is not nudged, another
     * sentence of the same claim context is. A student with the F10 sentence pointer (student-manifest-2 minor 1,
     * `f10_pointer`) places it when the pointer is at least as sure as the kit's preregistered threshold
     * ([ClaimVerdict.incidentalSentence] = LOCATED); otherwise [ClaimVerdict.sentence] is null (NOT_LOCATED / NO_POINTER).
     */
    INCIDENTAL_SENTENCE,
    /** The whole post (scam channel). */
    POST,
}

/**
 * Whether the incidental level-5 sentence (F10) was placed:
 * LOCATED = the student's F10 sentence pointer reached the kit's threshold (whose precision was fixed on held-out data before
 * training); NOT_LOCATED = the student has the pointer but it was below the threshold, disabled (threshold null), out of range, or
 * on the claim's own sentence (F10 is ANOTHER sentence); NO_POINTER = the student has no F10 pointer (older kits).
 * Only NOT_LOCATED / NO_POINTER items fall back to the unlocated wording.
 */
enum class IncidentalSentence { LOCATED, NOT_LOCATED, NO_POINTER }

/**
 * Where the reader could look (搜索线索), as a kind, never a query string (the product never searches). The UI turns
 * it into a short "check …" line; for SCAM_VERIFY it must never repeat a phone number or account (G2.12 第 4 追加款).
 */
enum class SearchLead {
    /** F8 named_primary_source: the source the text names (a study, a statement, a law article). */
    NAMED_SOURCE,
    /** F8 public_record_expected: a public record of a public matter (an official notice, a register). */
    PUBLIC_RECORD,
    /** F8 attribution_doubt: who really said / posted it. */
    ATTRIBUTION,
    /** F7 S / P shown: the original document the text shows or the third-party estimate it cites. */
    SHOWN_ORIGINAL,
    /** F2 reports_named_report (REPSRC-1): the named report / bulletin the text relays. */
    NAMED_REPORT,
    /** F10 yes_relayed_named: the named source of the incidental level-5 sentence. */
    RELAYED_NAMED_SOURCE,
    /** SCAM_VERIFY: the organisation's / platform's own public channel. */
    PUBLIC_CHANNEL,
}

/**
 * Where a sentence is in the analysed unit. [index] counts the student's sentence list (freetier Sentences.sentencesOf:
 * 0 = the headline slot, 1.. = body sentences in order); [key] is the F4 key the law record carries ("h00" for the headline,
 * "s" + two digits of [index] for body sentences). [start] / [end] (end exclusive) are UTF-16 offsets in the analysed text:
 * in the title when [inHeadline], else in the body text (ReadingUnit.text); -1 / -1 when the sentence could not be located
 * in it (then only [index] is known).
 */
data class SentencePosition(val index: Int, val key: String, val start: Int, val end: Int, val inHeadline: Boolean) {
    val located: Boolean get() = start >= 0 && end > start
}

/**
 * One verdict for the UI.
 *
 * @property kind what was decided ([ClaimVerdictKind]).
 * @property claimIndex 0-based main-claim slot (claims in the order they appear in the post, v2.9.4 F4 rule); null for POST.
 * @property claimCount main claims the model read in this post (1–3).
 * @property scope MAIN_CLAIM / INCIDENTAL_SENTENCE / POST.
 * @property sentence where the sentence is; null when unknown: POST scope, INCIDENTAL_SENTENCE not located ([incidentalSentence]), the model gave
 *   "no main claim sentence", or its pointer fell outside the sentences (decoder flag pointer_out_of_range).
 * @property sentenceText the sentence itself (reminder history only; see the file comment); null when [sentence] is null or not located.
 * @property level consequence level 0–5 of the claim (law v3.33 G2.10; nudges need ≥ 4); 5 for an incidental level-5
 *   sentence; null for POST or when the law resolved no level.
 * @property reasonKey stable key for the UI copy (no text): nudge.overgeneralization | nudge.rumor_or_hearsay |
 *   nudge.unverifiable_source | nudge.unsourced_claim | nudge.incidental_level5 | trace.named_source | trace.public_record |
 *   trace.attribution | trace.shown_original | trace.named_report | trace.relayed_named_source | trace.unsure |
 *   scam.warning | scam.verify.
 * @property searchLead where the reader could check (NEEDS_TRACE and SCAM_VERIFY; null otherwise).
 * @property authorOwnSide whether this claim is the AUTHOR'S OWN side: true when the law reads it as the author's assertion
 *   (claim F2 asserts_own / stance_by_selection: the law's "position" class), false when the author relays it without a stance,
 *   presents both sides, relays a named report or doubts it (reports_no_stance, both_sides, reports_named_report,
 *   doubting_forward), null when unclear (unclear, unsourced_news) or POST. law-program-1.18 has no structured output for the
 *   "我说甲、朋友说乙，谁对" sides of G2.2 第 7 追加款第三项 (only reason text): this F2 reading is the closest it gives.
 *   Never a political stance (the product never infers one).
 * @property deciding this claim decides the post's verdict in the law record (MULTI-1 deciding_claim).
 * @property alsoIncidentalLevel5 a MAIN_CLAIM nudge whose claim context also carries an incidental level-5 sentence the law
 *   reminds together with it (G2.8 第十一项: "一并提示"). When the F10 pointer LOCATED that sentence, a separate
 *   INCIDENTAL_SENTENCE nudge for it follows this verdict.
 * @property incidentalSentence for an INCIDENTAL_SENTENCE verdict and for a MAIN_CLAIM nudge with [alsoIncidentalLevel5]: whether
 *   the incidental level-5 sentence was placed ([IncidentalSentence]); null otherwise.
 * @property unsure the student was unsure about some of this claim's facts (G2.13 追加款第三项 applied).
 * @property impact the claim's F6a consequence value as the law read it (`med_drugs`, `hostility`, …: the law pack's own option
 *   string, no text); null for POST. The UI turns it into its consequence phrase (C1–C13); [level] stays the delivery level.
 * @property f2 / [f7] / [f8] / [f9] the claim's F2 (source / position), F7 (evidence), F8 (named source) and F9 (scope) options
 *   as the law read them (law pack option strings, no text); null for POST. The UI picks its fact line (R-row) and its
 *   look-up clue line (T-row) from them; [reasonKey] / [searchLead] are the coarser summaries of the same facts.
 *   The UI's ClaimJudgment needs them; text-free like every field but [sentenceText].
 */
data class ClaimVerdict(
    val kind: ClaimVerdictKind,
    val claimIndex: Int?,
    val claimCount: Int,
    val scope: ClaimScope,
    val sentence: SentencePosition?,
    val sentenceText: String?,
    val level: Int?,
    val reasonKey: String,
    val searchLead: SearchLead?,
    val authorOwnSide: Boolean?,
    val deciding: Boolean,
    val alsoIncidentalLevel5: Boolean = false,
    val unsure: Boolean = false,
    val impact: String? = null,
    val f2: String? = null,
    val f7: String? = null,
    val f8: String? = null,
    val f9: String? = null,
    val incidentalSentence: IncidentalSentence? = null,
) {
    /** POST-level verdicts (scam channel) are shown at once; sentence verdicts wait until their sentence was on screen. */
    val postLevel: Boolean get() = scope == ClaimScope.POST

    override fun toString(): String =
        "ClaimVerdict(kind=$kind, claim=$claimIndex/$claimCount, scope=$scope, sentence=${sentence?.index}, level=$level, reason=$reasonKey, " +
            "lead=$searchLead, ownSide=$authorOwnSide, deciding=$deciding, incidental5=$alsoIncidentalLevel5, unsure=$unsure, " +
            "impact=$impact, f2=$f2, f7=$f7, f8=$f8, f9=$f9, incidentalSentence=$incidentalSentence)"

    companion object {
        /** The reasonKey vocabulary (closed: nothing else is produced). */
        val REASON_KEYS: Set<String> = setOf(
            "nudge.overgeneralization", "nudge.rumor_or_hearsay", "nudge.unverifiable_source", "nudge.unsourced_claim", "nudge.incidental_level5",
            "trace.named_source", "trace.public_record", "trace.attribution", "trace.shown_original", "trace.named_report",
            "trace.relayed_named_source", "trace.unsure", "scam.warning", "scam.verify",
        )
    }
}
