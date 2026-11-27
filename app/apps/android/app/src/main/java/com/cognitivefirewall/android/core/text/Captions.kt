package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS

/*
 * Port of the TypeScript reference caption assembly. Caption assembly: merges
 * incremental subtitles/OCR readings into complete claims to avoid repeated analyses.
 *
 * Pending text lives in memory only and is UNREDACTED; callers redact each emitted claim before it
 * goes anywhere and call [CaptionAssembler.reset] on Stop/Pause/mode switch (CLEAR_FRAME_BUFFERS).
 */

class CaptionFragment(
    val text: String,
    /** Epoch ms when observed; defaults to the injected clock. Out-of-order times are clamped forward. */
    val at: Long? = null,
    /** Extraction quality 0..1 (OCR confidence); accessibility/subtitle text defaults to 1. */
    val quality: Double? = null,
) {
    override fun toString(): String = "CaptionFragment(length=${text.length}, at=$at, quality=$quality)"
}

enum class CaptionFinalizeReason(val wire: String) {
    PUNCTUATION("punctuation"),
    SILENCE_GAP("silence_gap"),
    MAX_LENGTH("max_length"),
    FLUSH("flush"),
}

/** One assembled claim. Captions without audio are partial by construction: coverage is always `subtitle_fragment`. */
data class AssembledCaptionClaim(
    val text: String,
    val startedAt: Long,
    val endedAt: Long,
    val fragmentCount: Int,
    /** Extraction quality (never truth confidence). */
    val qualitySignal: Double,
    val finalizedBy: CaptionFinalizeReason,
) {
    /** Wire value of `ContentCoverage` for every assembled claim. */
    val coverage: String get() = "subtitle_fragment"

    override fun toString(): String =
        "AssembledCaptionClaim(length=${text.length}, startedAt=$startedAt, endedAt=$endedAt, fragmentCount=$fragmentCount, " +
            "qualitySignal=$qualitySignal, finalizedBy=${finalizedBy.wire})"
}

enum class CaptionMergeKind(val wire: String) {
    DUPLICATE("duplicate"),
    EXTEND("extend"),
    CONTAINED("contained"),
    JITTER("jitter"),
    REWRITE("rewrite"),
    OVERLAP("overlap"),
    APPEND("append"),
}

data class CaptionMerge(val text: String, val kind: CaptionMergeKind)

const val DEFAULT_CAPTION_SILENCE_GAP_MS: Long = 2500
const val DEFAULT_CAPTION_MAX_CLAIM_CHARS: Int = 280
const val DEFAULT_CAPTION_JITTER_RATIO: Double = 0.2
private const val DEFAULT_RECENT_CLAIM_MEMORY = 64

/** Shorter fragments are never treated as "already contained" (too likely to be coincidental). */
private const val MIN_CONTAINED_CHARS = 4
private const val MIN_REWRITE_PREFIX = 4
private const val MIN_OVERLAP_LATIN = 4
private const val MIN_OVERLAP_CJK = 2

/** LEADING_JOINERS_RE class. */
private const val LEADING_JOINERS = " \n.,;:!?。，、；：！？…)]}\"'”’」』）】》-"

private const val END_PUNCT = ".!?。！？…\"'”’)]}」』）】》"

private fun isEndPunct(ch: Int): Boolean = ch >= 0 && END_PUNCT.indexOf(ch.toChar()) >= 0

private fun trimLeadingJoiners(s: String): String {
    var i = 0
    while (i < s.length && LEADING_JOINERS.indexOf(s[i]) >= 0) i++
    return s.substring(i).jsTrim()
}

/** Longest suffix of [a] equal to a prefix of [b] that leaves something new in [b]; word-aligned for Latin text. */
internal fun overlapLength(a: String, b: String): Int {
    var k = minOf(a.length, b.length - 1)
    while (k >= MIN_OVERLAP_CJK) {
        if (a.endsWith(b.substring(0, k))) {
            if (isCjkCodeUnit(b[0].code)) return k
            if (k >= MIN_OVERLAP_LATIN) {
                val before = a.codeAt(a.length - k - 1)
                val after = b.codeAt(k)
                if (!isAsciiAlnumCode(before) && !isAsciiAlnumCode(after)) return k
            }
        }
        k--
    }
    return 0
}

/**
 * Merges a new caption/OCR reading into the pending line. Order matters: exact and prefix
 * relations first, then jitter, rewrite of the line's tail, overlapping two-line caption boxes,
 * and finally plain continuation.
 */
fun mergeCaptionText(prev: String, next: String, jitterRatio: Double = DEFAULT_CAPTION_JITTER_RATIO): CaptionMerge {
    if (next == prev) return CaptionMerge(prev, CaptionMergeKind.DUPLICATE)
    if (next.startsWith(prev)) return CaptionMerge(next, CaptionMergeKind.EXTEND)
    if (prev.startsWith(next) || (next.length >= MIN_CONTAINED_CHARS && prev.contains(next))) return CaptionMerge(prev, CaptionMergeKind.CONTAINED)
    if (next.length >= prev.length && prefixEditDistance(prev, next).distance <= jitterLimit(prev.length, jitterRatio)) {
        return CaptionMerge(next, CaptionMergeKind.JITTER)
    }
    if (prev.length > next.length && prefixEditDistance(next, prev).distance <= jitterLimit(next.length, jitterRatio)) {
        return CaptionMerge(prev, CaptionMergeKind.JITTER)
    }
    var lcp = 0
    while (lcp < prev.length && lcp < next.length && prev[lcp] == next[lcp]) lcp++
    if (lcp >= MIN_REWRITE_PREFIX && lcp * 2 >= prev.length) return CaptionMerge(next, CaptionMergeKind.REWRITE)
    val k = overlapLength(prev, next)
    if (k > 0) return CaptionMerge(prev + next.substring(k), CaptionMergeKind.OVERLAP)
    return CaptionMerge(joinFragments(prev, next), CaptionMergeKind.APPEND)
}

private class PendingLine(
    var text: String,
    val startedAt: Long,
    var lastAt: Long,
    var fragmentCount: Int,
    var qualitySum: Double,
    var jitterMerges: Int,
    /** Quality of the reading that produced the current text; a same-length jittered reading must beat it. */
    var textQuality: Double,
)

private fun newPending(text: String, at: Long, quality: Double) = PendingLine(text, at, at, 1, quality, 0, quality)

private fun clamp01(x: Double): Double = if (x.isFinite()) minOf(1.0, maxOf(0.0, x)) else 0.0

private fun qualityOf(p: PendingLine, reason: CaptionFinalizeReason): Double {
    val mean = p.qualitySum / p.fragmentCount
    val stability = 1 - (0.5 * p.jitterMerges) / p.fragmentCount
    val completeness = if (reason == CaptionFinalizeReason.PUNCTUATION) 1.0 else 0.9
    // JS Math.round: nearest integer, ties toward +infinity (same as Java Math.round for these values).
    return Math.round(clamp01(mean * stability * completeness) * 1000).toDouble() / 1000
}

/**
 * Rolling/overlapping/jittered caption merge with an injected clock. Not thread-safe: drive it
 * from one thread (the capture pipeline's).
 */
class CaptionAssembler(
    private val clock: () -> Long,
    /** A pending line is finalized after this long without any fragment. */
    silenceGapMs: Long = DEFAULT_CAPTION_SILENCE_GAP_MS,
    /** A pending line is cut at a word boundary once it grows past this (UTF-16 units). */
    maxClaimChars: Int = DEFAULT_CAPTION_MAX_CLAIM_CHARS,
    /** Fraction of a line's length that may differ and still count as the same line (OCR jitter). */
    jitterRatio: Double = DEFAULT_CAPTION_JITTER_RATIO,
    /** How many finalized-claim digests are remembered to guarantee no re-emission. */
    recentClaimMemory: Int = DEFAULT_RECENT_CLAIM_MEMORY,
) {
    private val silenceGapMs: Long = silenceGapMs
    private val maxClaimChars: Int = minOf(maxClaimChars, MAX_ENVELOPE_TEXT_CHARS)
    private val jitterRatio: Double = jitterRatio
    private val recentLimit: Int = recentClaimMemory
    private var pending: PendingLine? = null
    private var lastEmitted: String? = null
    private var lastAt: Long = Long.MIN_VALUE
    private val recent = ArrayDeque<String>()
    private val recentSet = HashSet<String>()

    init {
        require(!(this.silenceGapMs <= 0 || this.maxClaimChars < 20 || this.jitterRatio < 0 || this.jitterRatio >= 1 || this.jitterRatio.isNaN())) {
            "invalid CaptionAssembler options"
        }
    }

    /** True while an unfinished line is buffered (in memory only). */
    val hasPending: Boolean get() = pending != null

    fun push(text: String): List<AssembledCaptionClaim> = push(CaptionFragment(text))

    /** Adds one subtitle/OCR reading; returns claims finalized by it (often none). */
    fun push(frag: CaptionFragment): List<AssembledCaptionClaim> {
        val at = maxOf(frag.at ?: clock(), lastAt)
        lastAt = at
        val quality = clamp01(frag.quality ?: 1.0)
        val out = ArrayList<AssembledCaptionClaim>()
        val current = pending
        if (current != null && at - current.lastAt > silenceGapMs) finalize(CaptionFinalizeReason.SILENCE_GAP, out)

        val text = stripAlreadyEmitted(normalizeText(frag.text))
        if (text.isEmpty()) return out
        val p = pending
        if (p == null) {
            pending = newPending(text, at, quality)
        } else {
            val merged = mergeCaptionText(p.text, text, jitterRatio)
            val sameLengthJitter = merged.kind == CaptionMergeKind.JITTER && merged.text == text && text.length <= p.text.length
            if (merged.text != p.text && !(sameLengthJitter && quality < p.textQuality)) {
                p.text = merged.text
                p.textQuality = if (merged.kind == CaptionMergeKind.APPEND || merged.kind == CaptionMergeKind.OVERLAP) minOf(p.textQuality, quality) else quality
            }
            p.lastAt = at
            p.fragmentCount++
            p.qualitySum += quality
            if (merged.kind == CaptionMergeKind.JITTER) p.jitterMerges++
        }
        drain(at, quality, out)
        return out
    }

    /** Finalizes the pending line if the silence gap has elapsed on the injected clock. */
    fun tick(): List<AssembledCaptionClaim> {
        val out = ArrayList<AssembledCaptionClaim>()
        val p = pending
        if (p != null && clock() - p.lastAt > silenceGapMs) finalize(CaptionFinalizeReason.SILENCE_GAP, out)
        return out
    }

    /** Finalizes whatever is pending (e.g. the caption region disappeared). */
    fun flush(): List<AssembledCaptionClaim> {
        val out = ArrayList<AssembledCaptionClaim>()
        finalize(CaptionFinalizeReason.FLUSH, out)
        return out
    }

    /** Discards all buffered text and memory without emitting (Stop/Pause/mode switch). */
    fun reset() {
        pending = null
        lastEmitted = null
        recent.clear()
        recentSet.clear()
    }

    private fun drain(at: Long, quality: Double, out: MutableList<AssembledCaptionClaim>) {
        while (true) {
            val p = pending ?: return
            val cut = lastSentenceEnd(p.text, tentativeDigitDot = true)
            if (cut > 0) {
                val rest = trimLeadingJoiners(p.text.substring(cut))
                emit(p, p.text.substring(0, cut).jsTrim(), CaptionFinalizeReason.PUNCTUATION, out)
                pending = if (rest.isNotEmpty()) newPending(rest, at, quality) else null
                continue
            }
            if (p.text.length > maxClaimChars) {
                val c = boundaryCut(p.text, maxClaimChars)
                val rest = trimLeadingJoiners(p.text.substring(c))
                emit(p, p.text.substring(0, c).jsTrim(), CaptionFinalizeReason.MAX_LENGTH, out)
                pending = if (rest.isNotEmpty()) newPending(rest, at, quality) else null
                continue
            }
            return
        }
    }

    private fun finalize(reason: CaptionFinalizeReason, out: MutableList<AssembledCaptionClaim>) {
        val p = pending ?: return
        pending = null
        emit(p, p.text.jsTrim(), reason, out)
    }

    private fun emit(p: PendingLine, text: String, reason: CaptionFinalizeReason, out: MutableList<AssembledCaptionClaim>) {
        if (!hasLetterOrNumber(text)) return
        lastEmitted = text
        var rest = text
        while (rest.isNotEmpty()) {
            val c = boundaryCut(rest, maxClaimChars)
            val chunk = rest.substring(0, c).jsTrim()
            rest = trimLeadingJoiners(rest.substring(c))
            if (!hasLetterOrNumber(chunk)) continue
            val key = dedupeKey(chunk)
            if (key in recentSet) continue
            remember(key)
            out += AssembledCaptionClaim(
                text = chunk,
                startedAt = p.startedAt,
                endedAt = p.lastAt,
                fragmentCount = p.fragmentCount,
                qualitySignal = qualityOf(p, reason),
                finalizedBy = reason,
            )
        }
    }

    private fun remember(key: String) {
        recent.addLast(key)
        recentSet += key
        while (recent.size > recentLimit) {
            recentSet -= recent.removeFirst()
        }
    }

    /** Removes text that re-displays (exactly, jittered, or as a two-line overlap) the last finalized claim. */
    private fun stripAlreadyEmitted(t: String): String {
        val last = lastEmitted
        if (last.isNullOrEmpty() || t.isEmpty()) return t
        if (t == last) return ""
        if (t.startsWith(last)) return trimLeadingJoiners(t.substring(last.length))
        if (t.length >= MIN_CONTAINED_CHARS && last.contains(t)) return ""
        val limit = jitterLimit(last.length, jitterRatio)
        if (editDistance(t, last, limit) <= limit) return ""
        val pm = prefixEditDistance(last, t)
        if (pm.distance <= limit && pm.length > 0 && isEndPunct(t.codeAt(pm.length - 1))) return trimLeadingJoiners(t.substring(pm.length))
        val k = overlapLength(last, t)
        return if (k > 0) trimLeadingJoiners(t.substring(k)) else t
    }
}
