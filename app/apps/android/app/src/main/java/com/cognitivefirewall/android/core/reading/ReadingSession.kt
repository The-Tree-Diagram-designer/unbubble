package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.text.ClaimCue
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.core.text.claimLikeness
import com.cognitivefirewall.android.core.text.detectLanguage
import com.cognitivefirewall.android.core.text.normalizeForKey
import com.cognitivefirewall.android.core.text.splitSentences

/*
 * Long posts: the reading session and its stitched buffer, on the phone model.
 * Pure Kotlin, memory only (nothing here is written anywhere), already-redacted text in, the selected unit out.
 *
 *  - SESSION = one app + one title (an "article session"). It opens on the read that passed the 1.5 s dwell
 *    ([DwellGate]); inside it every SETTLED read (no scroll for 600 ms) is stitched in at once, without a new 1.5 s.
 *    Chat threads and incognito tabs never form a session; a read without a title is judged on its own
 *    screen (feed items, untitled pages: today's per-screen rule).
 *  - It ENDS when the app changes, the title changes (or, while the title is off screen, the page container changes), after
 *    [StitchConfig.idleTimeoutMs] without a read of it, or when the host calls [ReadingSessionTracker.leave] (screen off, other
 *    window, Pause / Stop, consent gone: the buffer is dropped). A new session needs its own 1.5 s dwell.
 *  - The TITLE and the OPENING (the first [StitchConfig.openingSentences] sentences known, in reading order) always stay in the
 *    judged unit. A page readable in full at once (web views, one long text view: [ScreenRead.fullText]) is read once as the
 *    main body only (the accessibility layer already leaves out comments, recommendations and ads); later reads only mark what
 *    is on screen. Other pages grow by merging each settled screen into the buffer in reading order.
 *  - BUDGET [StitchConfig.budgetChars] = 4,000 code points (may go
 *    down after the energy measurement), title included, one newline per sentence. When the buffer is larger, sentences are
 *    taken in priority order — title; opening; the sentences on screen at this read (only the sentence on screen can be
 *    reminded, so it must be in the unit); each claim sentence (a positive claim cue) with its neighbours; each stance sentence
 *    with its neighbours; then every other sentence in reading order — and a sentence that does not fit is skipped whole (never
 *    cut: a cut sentence would read as a hard cut, F1 cut_off). The unit is written in reading order; nothing marks the gaps.
 *  - RE-JUDGE only when the unit gains a sentence (not in the last judged unit) that is a claim (not clearly a non-claim, the
 *    claim-likeness deny-list) or carries a stance; at most [StitchConfig.maxJudgmentsPerSession] judgments per session
 *    (initial per-article cap 5; to tune by measurement). Judging once at leave is not needed: every claim-bearing append is
 *    judged when it arrives, so leaving never finds unjudged claim text below the cap.
 *  - "Enough to judge?" is NOT decided here (the phone program and model decide it, F1 cut_off -> not_judged); fold
 *    markers (全文 / 展开 / Read more) stay in the text as completeness signals.
 */

data class StitchConfig(
    /** Code points per judged unit, title included. */
    val budgetChars: Int = MAX_ENVELOPE_TEXT_CHARS,
    /** Opening sentences that always stay ("title and opening"). */
    val openingSentences: Int = 2,
    /** A title longer than this is cut (only titles: body sentences are never cut). */
    val titleMaxChars: Int = 600,
    /** A session with no read for this long ends (the user has put the phone aside without a window change). */
    val idleTimeoutMs: Long = 10 * 60_000L,
    /** Judgments per session (initially 5, tuned by measurement). */
    val maxJudgmentsPerSession: Int = 5,
    /** Memory bound of the read-so-far buffer (code points). */
    val bufferCapChars: Int = 32_000,
) {
    init {
        require(budgetChars >= 200 && openingSentences >= 0 && titleMaxChars in 20..budgetChars)
        require(idleTimeoutMs > 0 && maxJudgmentsPerSession >= 1 && bufferCapChars >= budgetChars)
    }
}

/** One settled read of a permitted app's screen, REDACTED by the host. Memory only; [toString] never prints text. */
class ScreenRead(
    val appId: String,
    /** The page / article title; null when none is visible (feeds, untitled pages, or the title has scrolled off). */
    val title: String?,
    /** The on-screen main text (bounds within the window; Chromium's off-screen nodes excluded). */
    val visibleText: String,
    /** The whole main body when the page exposes it at once; null otherwise. */
    val fullText: String? = null,
    /** Opaque page identity (window id + content container) used while the title is off screen. */
    val container: String? = null,
    /** A chat thread (messengers: never a session). */
    val chat: Boolean = false,
    /** An incognito tab (never a session). */
    val incognito: Boolean = false,
    /** A browser's address-bar host or URL when it could be read (the literature block's URL layer); null otherwise. Memory only. */
    val host: String? = null,
    /** The board / bar / page name when it could be read (诗歌吧, 舞文弄墨: the literature block's venue cue); null otherwise. */
    val venue: String? = null,
    /** Monotonic ms of the read. */
    val at: Long,
) {
    override fun toString(): String = "ScreenRead(app=$appId, title=${title != null}, chars=${visibleText.length}, full=${fullText != null}, at=$at)"
}

enum class SessionEndReason { APP_CHANGED, TITLE_CHANGED, TIMEOUT, LEFT }

/** Why a read leads to no judgment (counters; never text). */
enum class StitchSkip { NOT_DWELLED, NOT_SETTLED, NO_CLAIM, NO_NEW_TEXT, NO_NEW_CLAIM, CAP,
    /** A judgment was due but the host paused analysis (power): nothing consumed, the next settled read may judge. */
    PAUSED }

/** One sentence of a judged unit: its key ([ReadingFingerprint.sentenceKey]), its UTF-16 range in [ReadingUnit.text]
 *  ([start] inclusive, [end] exclusive) and whether it has been on a settled screen in this session. */
class UnitSentence(val key: String, val start: Int, val end: Int, val onScreen: Boolean)

/**
 * What the analyzer judges: the headline slot ([title], null = "(no headline)") and the body [text] (selected sentences in
 * reading order, one per line). Memory only; [toString] never prints text.
 */
class ReadingUnit(
    val sessionId: Long?,
    val appId: String,
    val title: String?,
    val text: String,
    val lang: TextLanguage,
    val sentences: List<UnitSentence>,
    /** The budget left sentences out. */
    val truncated: Boolean,
    /** Read from a page readable in full at once. */
    val wholeText: Boolean,
    /** A single-screen unit (no session): every sentence was on screen at the dwell. */
    val single: Boolean,
) {
    /** The sentence whose range contains [offset] (an offset in [text]); null when it falls between sentences or outside. */
    fun sentenceAt(offset: Int): UnitSentence? = sentences.firstOrNull { offset >= it.start && offset < it.end }
    override fun toString(): String = "ReadingUnit(session=$sessionId, chars=${text.length}, sentences=${sentences.size}, truncated=$truncated, whole=$wholeText, single=$single)"
}

/** The outcome of one read. */
class StitchStep(
    /** A session ended at this read (before anything else happened). */
    val ended: SessionEndReason?,
    /** The session this read belongs to after the step (null: single-screen unit or nothing). */
    val sessionId: Long?,
    val opened: Boolean,
    /** The unit to judge now; null when [skip] says why not. */
    val unit: ReadingUnit?,
    val skip: StitchSkip?,
    /** Sentences newly added to the session buffer. */
    val appended: Int,
    /** Keys of the sentences on screen at this read (the host releases reminders held for them). */
    val onScreenKeys: Set<String>,
)

/** One buffered sentence (memory only). [claim]: not clearly a non-claim (deny-list); [ranked]: a positive claim cue;
 *  [stance]: a stance / argument marker. */
internal class Stitched(val text: String, val key: String, val chars: Int, val claim: Boolean, val ranked: Boolean, val stance: Boolean, val seq: Long) {
    var onScreen = false
    override fun toString(): String = "Stitched(chars=$chars, claim=$claim, stance=$stance)"
}

class ReadingSessionTracker(
    val config: StitchConfig = StitchConfig(),
    private val salt: String,
    /** Sentence splitter; the free tier passes the student's own splitter (freetier.text.Sentences.splitSentences). */
    private val splitter: (String) -> List<String> = ::defaultSplit,
) {
    /** The open session: identity, buffer, judgment count. Exposed read-only for counters and tests. */
    class Session internal constructor(val id: Long, val appId: String, internal val titleKey: String, internal val title: String, internal val container: String?, val openedAt: Long) {
        internal val items = ArrayList<Stitched>()
        internal var fullKey: String? = null
        internal var judgedKeys: Set<String> = emptySet()
        var lastAt: Long = openedAt; internal set
        var judgments: Int = 0; internal set
        var appends: Int = 0; internal set
        var wholeText: Boolean = false; internal set
        var overflowed: Boolean = false; internal set
        val sentenceCount: Int get() = items.size
        override fun toString(): String = "Session(id=$id, sentences=${items.size}, judgments=$judgments, whole=$wholeText)"
    }

    var active: Session? = null
        private set
    private var nextId = 1L
    private var seq = 0L

    /**
     * One read. [dwellQualified]: the dwell gate reported qualifiedNow for this read (opens a session or a single-screen unit);
     * [settled]: no scroll for 600 ms (in-session reads stitch only when settled). [canJudge] false (power saving): the read is
     * still stitched and tracked, but a due judgment is reported as [StitchSkip.PAUSED] without using up the session's cap.
     */
    fun onRead(read: ScreenRead, dwellQualified: Boolean, settled: Boolean, canJudge: Boolean = true): StitchStep {
        val ended = active?.let { endReason(it, read) }
        if (ended != null) drop()
        val s = active
        if (s != null) return inSession(s, read, settled, ended, canJudge)
        if (!dwellQualified) return StitchStep(ended, null, false, null, StitchSkip.NOT_DWELLED, 0, emptySet())
        val title = read.title?.trim()?.takeIf { it.isNotEmpty() }
        if (title == null || read.chat || read.incognito) return single(read, ended, canJudge)
        val opened = Session(nextId++, read.appId, normalizeForKey(title), cutTitle(title), read.container, read.at)
        active = opened
        val step = inSession(opened, read, settled = true, ended = ended, canJudge = canJudge)
        return StitchStep(ended, opened.id, true, step.unit, step.skip, step.appended, step.onScreenKeys)
    }

    /** The host leaves (screen off, other window, Pause / Stop, consent gone): the buffer is dropped. */
    fun leave(): SessionEndReason? = active?.let { drop(); SessionEndReason.LEFT }

    private fun drop() {
        active?.items?.clear()
        active = null
    }

    private fun endReason(s: Session, read: ScreenRead): SessionEndReason? {
        if (read.appId != s.appId) return SessionEndReason.APP_CHANGED
        val t = read.title?.trim()?.takeIf { it.isNotEmpty() }
        if (t != null && normalizeForKey(t) != s.titleKey) return SessionEndReason.TITLE_CHANGED
        if (t == null && read.container != null && s.container != null && read.container != s.container) return SessionEndReason.TITLE_CHANGED
        if (read.chat || read.incognito) return SessionEndReason.TITLE_CHANGED
        if (read.at - s.lastAt > config.idleTimeoutMs) return SessionEndReason.TIMEOUT
        return null
    }

    private fun inSession(s: Session, read: ScreenRead, settled: Boolean, ended: SessionEndReason?, canJudge: Boolean): StitchStep {
        s.lastAt = read.at
        if (!settled) return StitchStep(ended, s.id, false, null, StitchSkip.NOT_SETTLED, 0, emptySet())
        var appended = 0
        val full = read.fullText?.takeIf { it.isNotBlank() }
        if (full != null) {
            s.wholeText = true
            val fk = ReadingFingerprint.stabilityKey(full) + full.length
            if (fk != s.fullKey) { s.fullKey = fk; appended += merge(s, parse(full)) } // the same body again: nothing to re-read
        }
        val screen = parse(read.visibleText)
        if (full == null) appended += merge(s, screen)
        val onScreen = screen.mapTo(LinkedHashSet()) { it.second }
        for (x in s.items) if (x.key in onScreen) x.onScreen = true
        if (appended > 0) s.appends++
        bound(s, onScreen)
        val unit = build(s.id, s.appId, s.title, s.items, onScreen, single = false, whole = s.wholeText)
        val byKey = s.items.associateBy { it.key }
        val newKeys = unit.sentences.map { it.key }.filterNot { it in s.judgedKeys }
        val skip = when {
            s.judgments == 0 && s.items.none { it.claim || it.stance } -> StitchSkip.NO_CLAIM
            newKeys.isEmpty() -> StitchSkip.NO_NEW_TEXT
            newKeys.none { k -> byKey[k]?.let { it.claim || it.stance } == true } -> StitchSkip.NO_NEW_CLAIM
            s.judgments >= config.maxJudgmentsPerSession -> StitchSkip.CAP
            !canJudge -> StitchSkip.PAUSED
            else -> null
        }
        if (skip == null) { s.judgments++; s.judgedKeys = unit.sentences.mapTo(HashSet()) { it.key } }
        return StitchStep(ended, s.id, false, if (skip == null) unit else null, skip, appended, onScreen)
    }

    private fun single(read: ScreenRead, ended: SessionEndReason?, canJudge: Boolean): StitchStep {
        val seen = HashSet<String>()
        val items = parse(read.visibleText).filter { seen.add(it.second) }.map { make(it.first, it.second).apply { onScreen = true } }
        val keys = items.mapTo(LinkedHashSet()) { it.key }
        if (items.none { it.claim || it.stance }) return StitchStep(ended, null, false, null, StitchSkip.NO_CLAIM, 0, keys)
        if (!canJudge) return StitchStep(ended, null, false, null, StitchSkip.PAUSED, 0, keys)
        // a chat thread's title is a person's name: never sent as the headline
        val title = if (read.chat) null else read.title?.trim()?.takeIf { it.isNotEmpty() }?.let(::cutTitle)
        return StitchStep(ended, null, false, build(null, read.appId, title, items, keys, single = true, whole = false), null, 0, keys)
    }

    /** Merges a screen's sentences into the buffer in reading order: unknown sentences go right after the last known one
     *  seen before them on this screen (before the first known one when they lead the screen; at the end when none is known). */
    private fun merge(s: Session, screen: List<Pair<String, String>>): Int {
        val buf = s.items
        val index = HashMap<String, Int>(buf.size * 2)
        buf.forEachIndexed { i, x -> index[x.key] = i }
        var at = screen.firstNotNullOfOrNull { index[it.second] } ?: buf.size
        var added = 0
        for ((text, key) in screen) {
            val k = index[key]
            if (k != null) { at = k + 1; continue }
            buf.add(at, make(text, key)); added++
            if (at == buf.size - 1) index[key] = at else { index.clear(); buf.forEachIndexed { i, y -> index[y.key] = i } }
            at++
        }
        return added
    }

    /** Keeps the buffer under [StitchConfig.bufferCapChars]: drops the oldest plain sentences first, then claims; never the
     *  opening or what is on screen now. */
    private fun bound(s: Session, onScreen: Set<String>) {
        val buf = s.items
        var total = buf.sumOf { it.chars + 1 }
        if (total <= config.bufferCapChars) return
        s.overflowed = true
        val keep = buf.take(config.openingSentences).mapTo(HashSet()) { it.key } + onScreen
        val victims = buf.filter { it.key !in keep }.sortedWith(compareBy<Stitched>({ it.claim || it.stance }, { it.seq }))
        val gone = HashSet<Stitched>()
        for (v in victims) { if (total <= config.bufferCapChars) break; gone.add(v); total -= v.chars + 1 }
        buf.removeAll(gone)
    }

    private fun build(id: Long?, appId: String, title: String?, all: List<Stitched>, onScreen: Set<String>, single: Boolean, whole: Boolean): ReadingUnit {
        var left = config.budgetChars - (title?.let { cps(it) + 1 } ?: 0)
        val chosen = BooleanArray(all.size)
        fun take(i: Int) {
            if (i !in all.indices || chosen[i]) return
            val need = all[i].chars + 1
            if (need <= left) { chosen[i] = true; left -= need }
        }
        for (i in 0 until minOf(config.openingSentences, all.size)) take(i)
        all.indices.filter { all[it].key in onScreen }.forEach(::take)
        for (i in all.indices) if (all[i].ranked) { take(i); take(i - 1); take(i + 1) }
        for (i in all.indices) if (all[i].stance) { take(i); take(i - 1); take(i + 1) }
        for (i in all.indices) if (all[i].claim) take(i)
        for (i in all.indices) take(i)
        val sb = StringBuilder()
        val out = ArrayList<UnitSentence>()
        for (i in all.indices) {
            if (!chosen[i]) continue
            if (sb.isNotEmpty()) sb.append('\n')
            val start = sb.length
            sb.append(all[i].text)
            out.add(UnitSentence(all[i].key, start, sb.length, single || all[i].onScreen))
        }
        val text = sb.toString()
        return ReadingUnit(id, appId, title, text, detectLanguage((title ?: "") + "\n" + text), out,
            truncated = chosen.any { !it }, wholeText = whole, single = single)
    }

    /** (sentence, key) pairs of a text, empty sentences dropped. Cheap: claim tests run only for sentences that enter a buffer. */
    private fun parse(text: String): List<Pair<String, String>> = splitter(text).mapNotNull { raw ->
        raw.trim().takeIf { it.isNotEmpty() }?.let { it to ReadingFingerprint.sentenceKey(it, salt) }
    }

    private fun make(t: String, key: String): Stitched {
        val cl = claimLikeness(t)
        return Stitched(t, key, cps(t), cl.likelyClaim, cl.likelyClaim && cl.score > 0, ClaimCue.STANCE_MARKER in cl.cues || STANCE.containsMatchIn(t), seq++)
    }

    private fun cutTitle(t: String): String = if (cps(t) <= config.titleMaxChars) t else t.substring(0, t.offsetByCodePoints(0, config.titleMaxChars))

    companion object {
        /** Lines first, then core/text sentences (the free tier passes the student's splitter instead). */
        fun defaultSplit(text: String): List<String> = text.split('\n').flatMap { splitSentences(it.trim()) }

        private fun cps(s: String): Int = s.codePointCount(0, s.length)

        /** Stance / argument markers (the article buffer's list): the author's position and the evidence offered for it. */
        private val STANCE = Regex(
            "反对|赞同|支持|认为|说明|表明|因此|然而|但是|证据|数据|结论|不成立|没有依据|according|however|therefore|evidence|conclude|argue|support|reject|because",
            RegexOption.IGNORE_CASE,
        )
    }
}
