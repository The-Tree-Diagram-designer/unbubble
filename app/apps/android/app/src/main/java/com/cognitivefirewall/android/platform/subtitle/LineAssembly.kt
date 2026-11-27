package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.core.text.isCjkCodeUnit

/*
 * Subtitle text assembly: finished lines (TextLineTracker) → garble-gate prototype →
 * segments. Pure, JVM-tested (LineAssemblyTest). No network or persistence.
 */

/** One finished line: the best reading (highest confidence, then longest) and when it was on screen. */
class FinalLine(
    val id: Int,
    val text: String,
    val confidence: Double,
    /** Capture time of the first and last reading (or unchanged frame) that showed it. */
    val firstSeen: Long,
    val lastSeen: Long,
    val readings: Int,
) {
    override fun toString(): String = "FinalLine($id, chars=${text.length}, $firstSeen..$lastSeen, readings=$readings)"
}

/**
 * Garbled-text gate prototype; independent of transport. Form only, identical for
 * every language and side: too little text, mostly symbols, low OCR confidence, broken Latin tokens, mixed-script noise.
 */
object GarbleGate {
    data class Verdict(val pass: Boolean, val reasons: List<String>)

    const val MIN_CONFIDENCE: Double = 0.35

    fun check(text: String, confidence: Double): Verdict {
        val reasons = ArrayList<String>()
        val key = SubtitleText.key(text)
        val han = key.count { isCjkCodeUnit(it.code) }
        val latin = key.count { it in 'a'..'z' }
        if (han < 2 && latin < 3 && key.length < 3) reasons += "too_short"
        if (SubtitleText.meaningfulShare(text) < 0.6) reasons += "symbols"
        if (!(confidence >= MIN_CONFIDENCE)) reasons += "low_confidence"
        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val latinTokens = tokens.filter { t -> t.any { it in 'a'..'z' || it in 'A'..'Z' } && t.none { isCjkCodeUnit(it.code) } }
        if (latinTokens.size >= 3) {
            val broken = latinTokens.count { t -> t.count { it.isLetter() } == 1 && t.lowercase().trim { !it.isLetter() } !in setOf("a", "i") }
            if (broken * 10 >= latinTokens.size * 4) reasons += "broken_tokens"
        }
        val mixed = tokens.count { t -> t.any { isCjkCodeUnit(it.code) } && t.any { it in 'a'..'z' || it in 'A'..'Z' } && Regex("[A-Za-z][\\u3400-\\u9FFF]|[\\u3400-\\u9FFF][A-Za-z]").containsMatchIn(t) }
        if (mixed >= 2) reasons += "mixed_script"
        return Verdict(reasons.isEmpty(), reasons)
    }
}

data class SegmentConfig(
    val maxSpanMs: Long = 25_000,
    val maxChars: Int = 600,
    val maxSentences: Int = 4,
    val pauseMs: Long = 6_000,
    val backgroundLines: Int = 2,
) {
    fun scaled(s: Int): SegmentConfig = if (s == 1) this else copy(maxSpanMs = maxSpanMs * s, pauseMs = pauseMs * s)
}

// A 6 s pause would exceed the entire 5 s reminder budget by itself.
// The long-pause threshold is a product choice: product capture reserves time for the analysis.
internal val VIDEO_PRODUCT_SEGMENT_CONFIG = SegmentConfig(pauseMs = 2_000)

/** One segment: finished lines, analysed once; [background] = the last lines of the previous segment (context only). */
class Segment(val index: Int, val start: Long, val end: Long, val lines: List<String>, val background: List<String>, val meanConfidence: Double) {
    val text: String get() = SubtitleText.joinLines(lines)

    override fun toString(): String = "Segment($index, lines=${lines.size}, $start..$end)"
}

/**
 * Segments: finished caption lines are collected into one segment (about 20–30 s, or 3–4 sentences /
 * about 600 characters, or until a longer pause); each segment once; the background carries the last one or two lines of
 * the previous segment. (The video title would go there too; the arm does not read titles.)
 */
class SegmentAssembler(private val c: SegmentConfig = SegmentConfig()) {
    private val lines = ArrayList<FinalLine>()
    private var previousTail: List<String> = emptyList()
    private var index = 0

    fun onLine(line: FinalLine): Segment? {
        val last = lines.lastOrNull()
        val out = if (last != null && line.firstSeen - last.lastSeen >= c.pauseMs) close() else null
        lines += line
        val first = lines.first()
        val chars = lines.sumOf { it.text.length }
        val sentences = lines.count { endsSentence(it.text) }
        val full = line.lastSeen - first.firstSeen >= c.maxSpanMs || chars >= c.maxChars || sentences >= c.maxSentences
        return out ?: if (full) close() else null
    }

    /** Called on every tick: a long pause closes the segment. */
    fun onTick(t: Long): Segment? {
        val last = lines.lastOrNull() ?: return null
        return if (t - last.lastSeen >= c.pauseMs) close() else null
    }

    fun touch(id: Int, at: Long) {
        val i = lines.indexOfFirst { it.id == id }
        if (i >= 0) {
            val old = lines[i]
            lines[i] = FinalLine(old.id, old.text, old.confidence, old.firstSeen, maxOf(old.lastSeen, at), old.readings)
        }
    }

    fun preview(): Segment? = if (lines.isEmpty()) null else Segment(index, lines.first().firstSeen, lines.last().lastSeen, lines.map { it.text }, previousTail, lines.map { it.confidence }.average())

    fun flush(): Segment? = if (lines.isEmpty()) null else close()

    /** Close only the judged prefix, retaining text that arrived before the asynchronous acknowledgment. */
    fun consume(expectedIndex: Int, prefix: List<String>): Segment? {
        if (index != expectedIndex || prefix.isEmpty() || lines.take(prefix.size).map { it.text } != prefix) return null
        previousTail = prefix.takeLast(c.backgroundLines)
        repeat(prefix.size) { lines.removeAt(0) }
        index++
        return preview()
    }

    fun reset() {
        lines.clear()
        previousTail = emptyList()
    }

    private fun close(): Segment? {
        if (lines.isEmpty()) return null
        val s = Segment(index++, lines.first().firstSeen, lines.last().lastSeen, lines.map { it.text }, previousTail, lines.map { it.confidence }.average())
        previousTail = lines.takeLast(c.backgroundLines).map { it.text }
        lines.clear()
        return s
    }

    private fun endsSentence(s: String): Boolean = s.trimEnd().lastOrNull()?.let { it in ".!?。！？…" } == true
}
