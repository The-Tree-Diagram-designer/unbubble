package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.IncidentalSentence
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.reading.ReadingReminder
import com.cognitivefirewall.android.core.reading.ReminderSink

/*
 * The reading flow's verdicts -> the reminder screens' posts.
 *
 * The reading flow (core/reading ReadingPipeline) hands over ONE ClaimVerdict per claim (core/contracts ClaimVerdict), each as
 * a ReadingReminder at the moment it may be shown (a body sentence is held until it was on a settled screen). The
 * screens want ONE post with up to three items (ReminderPostUi). This layer groups the reminders of one analysed read that
 * became showable together into one post: ClaimVerdict -> ClaimJudgment / PayCheckJudgment (the UI's mirror of the law
 * program's per-claim record, ReminderMapper.kt) -> PostJudgment -> LawReminderMapper (the UI's own wording rules). Items of
 * the same read released later (the user scrolled to them) become a further post of the same session (same notification group).
 *
 * What ClaimVerdict does not carry, and what the UI then does:
 *  - clue text and record body / date: the model extracts no spans, so look-up items use the clue-free rows (T1n, T3,
 *    T5, T6) and their search terms come from the sentence alone.
 *  - the scam verification prompt's sentence, the organisation's name and "contact only" (POST scope, no pointer): the UI marks
 *    a sentence for every item, so a SCAM_VERIFY verdict is not shown yet (counted: pay_check_no_sentence).
 *  - the incidental level-5 sentence: shown like any reminder when the student's F10 sentence pointer placed it (a level-5
 *    nudge: consequence C6 / fact line R7, LawReminderMapper; the pointer's threshold is set for precision); not placed
 *    (below the threshold, a kit without the pointer) and any other sentence that was not located: not shown (counted:
 *    no_sentence; the UI's SP5 rule). [ReadingPost.incidentalNotLocated] counts the incidental items the pointer looked at
 *    but did not place (ClaimVerdict.incidentalSentence NOT_LOCATED), for the unlocated fallback wording.
 *  - "who is right?" posts: the law program has no structured sides, so whoRight = false and authorOwnSide = false
 *    (ClaimVerdict.authorOwnSide is the broader F2 reading; passed through it would print the SP3 line on ordinary posts).
 *  - compilation items (SP4): not given, false.
 * SCAM_WARNING is NOT a reminder item: it is reported as [ReadingPost.scamWarning] for the scam alert channel, and (as the law
 * says) that post carries no fact items.
 *
 * FAKE results (a stand-in model: ReadingReminder.fake) become sample = true posts, which every screen labels as debug data.
 * PRIVACY: the sentence goes on to the reminder record only; nothing here logs, and [ReadingPost.toString] has no text.
 */

/** One post built from the reading flow. [post] is null when nothing of it can be shown. [dropped]: counts by reason, no text. */
class ReadingPost(
    val post: ReminderPostUi?,
    val appId: String,
    val sessionId: String?,
    val scamWarning: Boolean,
    val fake: Boolean,
    val dropped: Map<String, Int>,
    /** Verdicts whose incidental level-5 sentence the F10 pointer did not place (IncidentalSentence.NOT_LOCATED); counts only. */
    val incidentalNotLocated: Int = 0,
) {
    override fun toString(): String =
        "ReadingPost(items=${post?.claims?.size ?: 0}, session=${sessionId != null}, scamWarning=$scamWarning, fake=$fake, dropped=$dropped)"
}

object ReadingReminderAdapter {
    /** Counter names of [ReadingPost.dropped] (closed set). */
    const val NO_SENTENCE = "no_sentence"
    const val PAY_CHECK_NO_SENTENCE = "pay_check_no_sentence"
    const val UNDER_SCAM_WARNING = "fact_item_under_scam_warning"
    const val OVER_MAX_ITEMS = "over_max_items"

    /** A nudge or needs-trace verdict as the UI's per-claim record; null for the POST-level scam verdicts. */
    fun claimJudgment(v: ClaimVerdict): ClaimJudgment? {
        val verdict = when (v.kind) {
            ClaimVerdictKind.NUDGE -> "nudge"
            ClaimVerdictKind.NEEDS_TRACE -> "needs_trace"
            ClaimVerdictKind.SCAM_VERIFY, ClaimVerdictKind.SCAM_WARNING -> return null
        }
        val s = v.sentence
        val text = v.sentenceText
        // In ReadingUnit.title when inHeadline, else in ReadingUnit.text (ClaimVerdict.SentencePosition). The UI only needs to
        // know that the sentence was found in what was read (SP5); it does not re-mark it on screen.
        val span = if (s != null && s.located && !text.isNullOrBlank()) TextSpan(s.start, s.end) else null
        return ClaimJudgment(
            verdict = verdict,
            sentence = if (span != null) text.orEmpty() else "",
            sentenceInPost = span,
            // Claims are in the order they appear in the post (F4 rule).
            orderInPost = v.claimIndex ?: 0,
            level = v.level,
            impact = v.impact,
            f2 = v.f2,
            f7 = v.f7,
            f8 = v.f8,
            f9 = v.f9,
            incidental = v.scope == ClaimScope.INCIDENTAL_SENTENCE,
            clueIsReport = v.searchLead == SearchLead.NAMED_REPORT,
            quotesOriginal = v.searchLead == SearchLead.SHOWN_ORIGINAL,
        )
    }

    /**
     * The verdicts of ONE analysed read that are shown together -> one post. [postId] must be unique per post (the record keys
     * on it); [seenAtMs] is wall-clock time; [sessionId] groups the notifications of one reading session.
     */
    fun post(
        verdicts: List<ClaimVerdict>,
        postId: String,
        appId: String,
        appLabel: String?,
        seenAtMs: Long,
        sessionId: String?,
        fake: Boolean,
        mapper: ReminderMapper = LawReminderMapper,
    ): ReadingPost {
        val dropped = LinkedHashMap<String, Int>()
        fun drop(reason: String, n: Int = 1) { if (n > 0) dropped.merge(reason, n, Int::plus) }
        val scamWarning = verdicts.any { it.kind == ClaimVerdictKind.SCAM_WARNING }
        val claims = ArrayList<ClaimJudgment>()
        for (v in verdicts) {
            if (v.kind == ClaimVerdictKind.SCAM_VERIFY) { drop(PAY_CHECK_NO_SENTENCE); continue }
            val c = claimJudgment(v) ?: continue
            when {
                scamWarning -> drop(UNDER_SCAM_WARNING)
                c.sentenceInPost == null -> drop(NO_SENTENCE)
                else -> claims.add(c)
            }
        }
        val judgment = PostJudgment(
            postId = postId,
            appPackage = appId,
            appLabel = appLabel,
            seenAtMs = seenAtMs,
            claims = claims,
            payCheck = null,
            whoRight = false,
            sample = fake,
            sessionId = sessionId,
        )
        val post = if (claims.isEmpty()) null else mapper.map(judgment)
        if (post != null) drop(OVER_MAX_ITEMS, claims.size - post.claims.size)
        val incNotLocated = verdicts.count { it.incidentalSentence == IncidentalSentence.NOT_LOCATED }
        return ReadingPost(post, appId, sessionId, scamWarning, fake, dropped, incNotLocated)
    }
}

/**
 * The [ReminderSink] the reading flow delivers into. The host calls [drain] after each ReadingPipeline.onRead (on the same
 * reading thread) and hands every [ReadingPost.post] to AppGraph.deliverReminder, every [ReadingPost.scamWarning] to the scam
 * alert. Reminders are grouped by (app, session, the read that was analysed): one post per group per drain.
 *
 * [sessionPrefix] keeps session ids of different processes apart (the reading flow counts sessions from 1 in each process);
 * [appLabel] resolves the OS app name; [wallClock] stamps the post (ReadingReminder.at is monotonic).
 */
class ReadingReminderCollector(
    private val appLabel: (String) -> String? = { null },
    private val sessionPrefix: String = "",
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val mapper: ReminderMapper = LawReminderMapper,
) : ReminderSink {
    private data class Key(val appId: String, val sessionId: Long?, val at: Long)

    private val pending = ArrayList<ReadingReminder>()
    private var seq = 0L

    @Synchronized
    override fun deliver(reminder: ReadingReminder) {
        pending.add(reminder)
    }

    @Synchronized
    fun drain(): List<ReadingPost> {
        if (pending.isEmpty()) return emptyList()
        val groups = pending.groupBy { Key(it.appId, it.sessionId, it.at) }
        pending.clear()
        val now = wallClock()
        return groups.map { (k, rs) ->
            val session = k.sessionId?.let { "$sessionPrefix$it" }
            val label = try { appLabel(k.appId) } catch (_: RuntimeException) { null }
            ReadingReminderAdapter.post(
                verdicts = rs.map { it.verdict },
                postId = "rd_${session ?: "x"}_${k.at}_${seq++}",
                appId = k.appId,
                appLabel = label,
                seenAtMs = now,
                sessionId = session,
                fake = rs.any { it.fake },
                mapper = mapper,
            )
        }
    }
}
