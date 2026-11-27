package com.cognitivefirewall.android.ui.manual

import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.reading.UnitJudgment
import com.cognitivefirewall.android.ui.reminder.LawReminderMapper
import com.cognitivefirewall.android.ui.reminder.ReadingReminderAdapter
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.UnlocatedItemUi

/*
 * The manual result card shows the law program's verdict the same way a reminder does: the
 * consequence phrase and one plain fact line per nudge (no self-question, no advice, no score), "Look it up" for a
 * needs-trace item, and for a scam warning only the scam text, never the fact items of the same post (the law).
 *
 * How the verdicts reach the card. Manual analysis keeps going through the scan coordinator (redaction on the device, the
 * manual consent check, one analysis at a time on its thread); its engine (platform/ondevice ReadingManualTransport) runs the
 * reading flow's analyzer on the redacted text as one unit with appId [MANUAL_UNIT_APP_ID] and returns only the result
 * contract (PreliminaryRisk), which has no per-claim verdicts. So AppGraph hands that engine the analyzer wrapped by
 * [ManualVerdictCapture.wrap], which keeps the LAST manual unit's verdicts in memory; the ViewModel takes them right after its
 * own analysis returned. [ManualVerdictCapture.take] answers only when exactly one manual unit ran since the ViewModel's
 * [ManualVerdictSource.mark], so two analyses at once (the Analyze tab and the Share sheet) never swap their results; then
 * the card says "not analyzed" instead of guessing.
 *
 * PRIVACY: the verdicts carry the (redacted) flagged sentences. They live in memory only, are taken once, are dropped by
 * "Delete all local data" and are never logged ([ManualJudgment.toString] has no text).
 */

/** The appId ReadingManualTransport gives the manual unit (ManualVerdictsTest checks that it still does). */
const val MANUAL_UNIT_APP_ID: String = "manual"

/** The law program's answer about the user's own text: the post verdict and its per-claim verdicts. */
class ManualJudgment(val postVerdict: String?, val verdicts: List<ClaimVerdict>) {
    override fun toString(): String = "ManualJudgment(post=$postVerdict, verdicts=${verdicts.size})"
}

/** The ViewModel's side of the capture. */
interface ManualVerdictSource {
    /** Call right before starting an analysis. */
    fun mark(): Long

    /** The judgment of the one manual unit analysed since [mark] (taken: a second call returns null); null otherwise. */
    fun take(mark: Long): ManualJudgment?
}

/** No capture (tests, or a graph without the reading flow): the card falls back to "not analyzed". */
object NoManualVerdicts : ManualVerdictSource {
    override fun mark(): Long = 0L

    override fun take(mark: Long): ManualJudgment? = null
}

class ManualVerdictCapture : ManualVerdictSource {
    private var seq = 0L
    private var last: ManualJudgment? = null
    private var lastSeq = -1L

    /** The analyzer as the manual engine should see it: same results, the manual unit's verdicts kept. */
    fun wrap(analyzer: UnitAnalyzer): UnitAnalyzer = UnitAnalyzer { unit ->
        val j = analyzer.analyze(unit)
        if (unit.appId == MANUAL_UNIT_APP_ID) record(j)
        j
    }

    @Synchronized
    fun record(j: UnitJudgment) {
        seq++
        // A failed or FAKE (debug stand-in) run is never shown as an analysis of what the user shared.
        last = if (j.failed || j.fake) null else ManualJudgment(j.postVerdict, j.verdicts)
        lastSeq = seq
    }

    @Synchronized
    override fun mark(): Long = seq

    @Synchronized
    override fun take(mark: Long): ManualJudgment? {
        val j = last
        if (j == null || seq != mark + 1 || lastSeq != seq) return null
        last = null
        return j
    }

    /** "Delete all local data". */
    @Synchronized
    fun clear() {
        last = null
    }
}

/** What the card shows for a judged text. */
enum class ManualVerdict {
    /**
     * Something to show: the located reminder items (nudges in post order, then look-up items, rendered by
     * the reminder page's own code), then (B) judged items whose sentence could not be located, then (C) the one line for an
     * incidental level-5 item without a sentence, then (A) the pay-check notice. Any of them can be present alone.
     */
    ITEMS,

    /** The law's scam warning: the scam text only; the same post's fact items and the pay-check notice are not shown. */
    SCAM_WARNING,

    /** Judged, nothing to nudge or look up. */
    NOTHING,

    /** The law did not judge it (cut off, no claim it can judge). */
    NOT_JUDGED,
}

/**
 * The card for a judged text. Uses the reminder screens' own mapping (ReadingReminderAdapter -> LawReminderMapper), so the
 * manual card and a reminder pick the same consequence phrase, fact line and look-up row for the same verdicts.
 *
 * What the automatic path drops for lack of a sentence is shown here in three separate ways instead
 * of one line: (A) a SCAM_VERIFY verdict (post-level, never has a sentence) → the pay-check notice; (B) a nudge / needs-trace
 * claim that is not incidental and whose sentence was not located → the same item without the sentence plus a note
 * ([LawReminderMapper.unlocatedItem]); (C) an incidental level-5 claim without a sentence → one line. B items follow the
 * located items' rules: nudges before look-up items in post order, at most [ReminderPostUi.MAX_CLAIMS_PER_POST] (nudges
 * first, level 5 before 4; an assumption of this line, as for located items).
 */
fun manualVerdictUiOf(judgment: ManualJudgment, limitations: List<Limitation>, nowMs: Long, postId: String = "manual"): ManualResultUi.Verdict {
    val scam = judgment.postVerdict == "scam_warning" || judgment.verdicts.any { it.kind == ClaimVerdictKind.SCAM_WARNING }
    // The law: a scam warning shows only the scam text (no fact items, no pay-check notice).
    if (scam) return ManualResultUi.Verdict(ManualVerdict.SCAM_WARNING, null, limitations)
    val built = ReadingReminderAdapter.post(
        verdicts = judgment.verdicts,
        postId = postId,
        appId = "",
        appLabel = null,
        seenAtMs = nowMs,
        sessionId = null,
        fake = false,
    )
    val unlocated = ArrayList<UnlocatedItemUi>()
    var incidentalUnlocated = false
    judgment.verdicts.forEachIndexed { i, v ->
        val c = ReadingReminderAdapter.claimJudgment(v) ?: return@forEachIndexed
        if (c.sentenceInPost != null) return@forEachIndexed
        if (c.incidental) incidentalUnlocated = true else LawReminderMapper.unlocatedItem(c, "manual_u$i")?.let(unlocated::add)
    }
    val payCheck = judgment.verdicts.any { it.kind == ClaimVerdictKind.SCAM_VERIFY }
    val shownUnlocated = pickUnlocated(unlocated)
    val verdict = when {
        built.post != null || shownUnlocated.isNotEmpty() || incidentalUnlocated || payCheck -> ManualVerdict.ITEMS
        judgment.postVerdict == null || judgment.postVerdict == "not_judged" -> ManualVerdict.NOT_JUDGED
        else -> ManualVerdict.NOTHING
    }
    return ManualResultUi.Verdict(verdict, built.post, limitations, shownUnlocated, incidentalUnlocated, payCheck)
}

private fun kindRank(kind: ReminderKind): Int = if (kind == ReminderKind.NUDGE) 0 else 1

/** Keep: nudges first, level 5 before 4, post order; show: nudges then look-up items, each in post order. */
private fun pickUnlocated(items: List<UnlocatedItemUi>): List<UnlocatedItemUi> =
    items.sortedWith(compareBy<UnlocatedItemUi>({ kindRank(it.kind) }, { -(it.level ?: 0) }, { it.orderInPost }))
        .take(ReminderPostUi.MAX_CLAIMS_PER_POST)
        .sortedWith(compareBy<UnlocatedItemUi>({ kindRank(it.kind) }, { it.orderInPost }))
