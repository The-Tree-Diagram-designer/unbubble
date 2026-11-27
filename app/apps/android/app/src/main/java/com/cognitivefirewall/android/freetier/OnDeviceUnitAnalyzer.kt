package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.reading.UnitJudgment
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.freetier.law.CompilationSplitter
import com.cognitivefirewall.android.freetier.model.ClaimVerdicts
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.Segments
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.runtime.ForwardRule
import com.cognitivefirewall.android.freetier.runtime.Layer2Source
import com.cognitivefirewall.android.freetier.runtime.LayerStatus
import com.cognitivefirewall.android.freetier.runtime.ModelRunStats
import com.cognitivefirewall.android.freetier.runtime.ModelRunStats.K
import com.cognitivefirewall.android.freetier.runtime.StudentLayer
import com.cognitivefirewall.android.freetier.text.MappedText
import com.cognitivefirewall.android.freetier.text.ModelInput
import com.cognitivefirewall.android.freetier.text.Post
import com.cognitivefirewall.android.freetier.text.Presplit
import com.cognitivefirewall.android.freetier.text.Sentences

/**
 * The reading flow's analyzer on the phone (multi-claim student, law v3.33): a [ReadingUnit] -> cf-model-input-1
 * ([ModelInput.prepare]: the training's placeholders, the fullwidth terminators back, a map to the screen text) -> the labeling
 * line's units (the G2.1 compilation splitter, else the presplit-md60 pieces, as FreeTierAnalyzer.analyzeG21 / the labeling
 * line's unitsOfPost) -> for each piece: the student's sentence list (headline slot + body), each sentence [ModelInput.normalizeSentence]
 * -> [SentenceEncoder] -> [StudentModel] -> [MultiClaimDecoder] (decode + law decide / decideUnsure) -> [ClaimVerdicts] with each
 * claim's sentence placed back in the unit (title or body offsets of the SCREEN text, through the model-input map).
 * TWO LAYERS: every piece runs layer 1; when [ForwardRule] (FWD-1) asks for it and [layer2] can
 * be had (memory rule, model present), the same model sentences run layer 2 and ITS judgment replaces layer 1's; layer 2 is
 * acquired at most once per unit and released when the unit is done. [stats]: stage timings / memory, counts only.
 * Pieces combine as the labeling line combines a split digest: every piece's claim verdicts are kept (a sentence nudged in two
 * pieces once), one POST scam entry (a warning beats a verification prompt), the post verdict = the strongest piece verdict.
 * SEGMENTED JUDGING (seg-1, layer 1's [MultiClaimSpec.segmentation]): a piece whose language has a setting and whose
 * student sentence list is longer than min_chars ([Segments.plan]) is judged whole AND in windows (headline slot + consecutive body
 * sentences): every one of these units, the whole one too, is decoded with slots "all3" and goes through the unchanged per-unit
 * judgment (thresholds, trace-1, doubt rule, law; FWD-1 on that unit's own judgment and layer 2 for a forwarded unit); the piece's
 * answer is [Segments.merge]'s pick, with a window's sentences moved onto the piece ([Segments.onUnit]). Windows run one after
 * the other on the loaded sessions, at most max_windows; before each window [windowGate] (the memory gate) may stop the rest:
 * a window not judged never adds a nudge, the units judged so far still merge. Every other piece reads exactly as before.
 * Nothing leaves the phone; no text is kept after [analyze] returns. Pure Kotlin.
 */
class OnDeviceUnitAnalyzer(
    private val layer1: StudentLayer,
    private val layer2: Layer2Source? = null,
    private val forward: ForwardRule = ForwardRule(),
    private val nanoClock: () -> Long = System::nanoTime,
    private val stats: ModelRunStats? = null,
    /** Asked before each segmented window (seg-1): false = memory is short now, the remaining windows of the piece are skipped. */
    private val windowGate: () -> Boolean = { true },
) : UnitAnalyzer {
    /** One layer only (the FAKE student, tests, a phone without layer 2 installed). */
    constructor(decoder: MultiClaimDecoder, encoder: SentenceEncoder, model: StudentModel, nanoClock: () -> Long = System::nanoTime) :
        this(StudentLayer("l1", encoder, model, decoder), null, ForwardRule(), nanoClock, null)

    /** What the settings screen shows; null = no layer 2 configured. */
    val layerStatus: LayerStatus? get() = layer2?.status

    override fun analyze(unit: ReadingUnit): UnitJudgment {
        val tStart = nanoClock()
        stats?.add(K.UNITS)
        val lang = if (unit.lang == TextLanguage.ZH) "zh" else "en"
        val title = unit.title?.let { ModelInput.prepare(it) }
        val body = ModelInput.prepare(unit.text)
        val post = Post(id = "unit", lang = lang, headline = title?.text, text = body.text)
        val pieces = try {
            if (CompilationSplitter.appliesTo(layer1.decoder.law.mode)) {
                val g = CompilationSplitter.split(post.text, endConfirmed = null, headline0 = post.headline, lang0 = post.lang)
                if (g.split) CompilationSplitter.units(post, g) else Presplit.presplit(post).pieces
            } else Presplit.presplit(post).pieces
        } catch (e: RuntimeException) { stats?.add(K.RUN_FAILED); return UnitJudgment.failed(fake = layer1.model.fake) }
        stats?.time(K.NORMALIZE_NS, nanoClock() - tStart)
        val acc = Acc(fake = layer1.model.fake)
        var failures = 0
        val verdicts = ArrayList<ClaimVerdict>()
        val pieceVerdicts = ArrayList<String?>()
        val seg = layer1.decoder.spec.segmentation?.forLang(MultiClaimDecoder.langKey(lang))
        try {
            for (p in pieces) {
                stats?.add(K.PIECES)
                val ts = nanoClock()
                val sentences = Sentences.sentencesOf(p)
                val modelSentences = sentences.map(ModelInput::normalizeSentence)
                val plan = Segments.plan(modelSentences, seg)
                stats?.time(K.NORMALIZE_NS, nanoClock() - ts)
                val whole = judgeUnit(acc, modelSentences, lang, allSlots = plan != null)
                if (whole.judged == null) { failures++; if (whole.lawError) acc.flag("law_or_decode_error"); whole.flags?.forEach { acc.flag(it.name.lowercase()) }; continue }
                var judged: MultiClaimDecoder.Judged = whole.judged
                if (plan != null) judged = segmented(acc, plan, modelSentences, lang, judged)
                for (f in judged.decoded.flags) acc.flag(f.name.lowercase())
                pieceVerdicts.add(judged.verdict)
                val locator = Locator(unit, title, body, p, sentences)
                verdicts.addAll(ClaimVerdicts.of(judged, locator::locate))
            }
        } finally {
            if (acc.second != null) layer2?.release()
            stats?.time(K.ANALYZE_NS, nanoClock() - tStart, K.ANALYZE_NS_MAX)
        }
        if (pieceVerdicts.isEmpty()) { stats?.add(K.RUN_FAILED); return UnitJudgment(emptyList(), null, acc.calls, acc.nanos, true, acc.fake, acc.flags) }
        if (failures > 0) acc.flags["piece_failed"] = failures // the other pieces still count (a split post is judged piece by piece)
        return UnitJudgment(combine(verdicts), pieceVerdicts.maxByOrNull(::rankOf), acc.calls, acc.nanos, false, acc.fake, acc.flags)
    }

    /** What one [analyze] call accumulates over its pieces and units (model calls and time, flags, layer 2 held for the unit). */
    private class Acc(var fake: Boolean) {
        var nanos = 0L
        var calls = 0
        val flags = HashMap<String, Int>()
        var second: StudentLayer? = null
        var secondTried = false
        fun flag(name: String, n: Int = 1) { flags.merge(name, n, Int::plus) }
    }

    /** One judged unit (a whole piece or one window): layer 1's or, when forwarded and available, layer 2's judgment. */
    private class UnitRun(val judged: MultiClaimDecoder.Judged?, val lawError: Boolean = false, val flags: Set<MultiClaimDecoder.Flag>? = null)

    /** Layer 1 on [sentences], then FWD-1 on that judgment and layer 2 for a forwarded unit, as for every piece. */
    private fun judgeUnit(acc: Acc, sentences: List<String>, lang: String, allSlots: Boolean): UnitRun {
        val r1 = runLayer(layer1, sentences, lang, first = true, allSlots = allSlots)
        acc.calls += r1.calls; acc.nanos += r1.modelNanos
        var judged = r1.judged ?: return UnitRun(null, r1.lawError, r1.flags)
        if (layer2 != null && forward.wants(judged, layer1.decoder)) {
            stats?.add(K.L2_FORWARDED); acc.flag("l2_forwarded")
            if (!acc.secondTried) { acc.secondTried = true; acc.second = layer2.acquire() }
            val l2 = acc.second
            if (l2 == null) acc.flag("l2_unavailable") else {
                val r2 = runLayer(l2, sentences, lang, first = false, allSlots = allSlots)
                acc.calls += r2.calls; acc.nanos += r2.modelNanos
                if (r2.judged != null) { judged = r2.judged; acc.fake = acc.fake || l2.model.fake; stats?.add(K.L2_USED); acc.flag("l2_used") }
                else { stats?.add(K.L2_FAILED); acc.flag("l2_failed") }
            }
        }
        return UnitRun(judged)
    }

    /**
     * seg-1 on one piece: [whole] (already judged with all3) + each window of [plan] in order (stopped by [windowGate]), merged by
     * [Segments.merge]; the pick's sentences are on the piece's sentence list. A failed or skipped window is left out, and so is a
     * window nudging below the manifest's window_nudge_min_level (seg-guard-266; the whole piece counts at any level).
     */
    private fun segmented(acc: Acc, plan: Segments.Plan, sentences: List<String>, lang: String, whole: MultiClaimDecoder.Judged): MultiClaimDecoder.Judged {
        stats?.add(K.SEG_PIECES); acc.flag("seg_pieces")
        val capped = plan.made - plan.windows.size
        if (capped > 0) { stats?.add(K.SEG_WINDOWS_CAPPED, capped.toLong()); acc.flag("seg_windows_capped", capped) }
        val parts = ArrayList<Segments.Part<MultiClaimDecoder.Judged>>(plan.windows.size + 1)
        parts.add(Segments.Part(0, true, whole.verdict, Segments.nudgeLevelOf(whole), whole))
        for ((k, w) in plan.windows.withIndex()) {
            if (!windowGate()) {
                val rest = plan.windows.size - k
                stats?.add(K.SEG_WINDOWS_SKIPPED, rest.toLong()); acc.flag("seg_windows_skipped", rest)
                break
            }
            stats?.add(K.SEG_WINDOWS); acc.flag("seg_windows")
            val r = judgeUnit(acc, Segments.windowInput(sentences, w), lang, allSlots = true)
            val j = r.judged
            if (j == null) { stats?.add(K.SEG_WINDOW_FAILED); acc.flag("seg_window_failed"); continue }
            parts.add(Segments.Part(w.start, true, j.verdict, Segments.nudgeLevelOf(j), j))
        }
        val minLevel = layer1.decoder.spec.segmentation?.windowNudgeMinLevel  // seg-guard-266; null = the old merge
        val guarded = parts.count { Segments.guarded(it, minLevel) }
        if (guarded > 0) { stats?.add(K.SEG_WINDOW_GUARDED, guarded.toLong()); acc.flag("seg_window_guarded", guarded) }
        val pick = Segments.merge(parts, minLevel)
        if (pick.start == 0) return pick.value
        stats?.add(K.SEG_FROM_WINDOW); acc.flag("seg_from_window")
        return Segments.onUnit(pick.value, pick.start)
    }

    /** One layer on one piece: encode -> model -> decode -> law, with stage timings. [judged] null = a quiet failure. */
    private class LayerRun(val judged: MultiClaimDecoder.Judged?, val calls: Int, val modelNanos: Long, val lawError: Boolean = false, val flags: Set<MultiClaimDecoder.Flag>? = null)

    private fun runLayer(layer: StudentLayer, sentences: List<String>, lang: String, first: Boolean, allSlots: Boolean = false): LayerRun {
        val t0 = nanoClock()
        val enc = try { layer.encoder.encode(sentences) } catch (e: RuntimeException) { return LayerRun(null, 0, 0) }
        stats?.time(if (first) K.TOKENIZE_L1_NS else K.TOKENIZE_L2_NS, nanoClock() - t0)
        stats?.add(if (first) K.TOKENS_L1 else K.TOKENS_L2, enc.ids.size.toLong()); stats?.max(K.TOKENS_MAX, enc.ids.size.toLong())
        val t1 = nanoClock()
        val out = try { layer.model.run(enc) } catch (e: RuntimeException) { null }
        val mn = nanoClock() - t1
        stats?.time(if (first) K.MODEL_L1_NS else K.MODEL_L2_NS, mn, if (first) K.MODEL_L1_NS_MAX else K.MODEL_L2_NS_MAX)
        stats?.add(if (first) K.L1_RUNS else K.L2_RUNS); stats?.sampleMemory()
        if (out == null) return LayerRun(null, 1, mn)
        val t2 = nanoClock()
        val d = layer.decoder.decode(out, enc, lang, allSlots)
        val t3 = nanoClock()
        stats?.time(K.DECODE_NS, t3 - t2)
        val j = layer.decoder.judge(d)
        stats?.time(K.LAW_NS, nanoClock() - t3)
        return if (j.error != null) LayerRun(null, 1, mn, lawError = true, flags = d.flags) else LayerRun(j, 1, mn)
    }

    /** One scam entry (warning over prompt), then the claim verdicts with a sentence verdict of the same kind kept once. */
    private fun combine(all: List<ClaimVerdict>): List<ClaimVerdict> {
        val scam = all.firstOrNull { it.kind == ClaimVerdictKind.SCAM_WARNING } ?: all.firstOrNull { it.kind == ClaimVerdictKind.SCAM_VERIFY }
        val seen = HashSet<String>()
        val claims = all.filter { !it.postLevel }.filter { v ->
            val s = v.sentence
            s == null || !s.located || seen.add("${v.kind}:${s.inHeadline}:${s.start}")
        }
        return listOfNotNull(scam) + claims
    }

    private fun rankOf(v: String?): Int = when (v) { "scam_warning" -> 5; "nudge" -> 4; "scam_verify" -> 3; "needs_trace" -> 2; "no_nudge" -> 1; else -> 0 }

    /**
     * Places sentence j of a piece's sentence list (model-input writing) in the unit's SCREEN text: j = 0 (headline slot) is the
     * unit title only when the piece's headline IS the (prepared) title; body sentences are found in the prepared body in order
     * and mapped back through [MappedText.originalRange] (a placeholder maps to the whole span it replaced); a sentence the
     * splitter synthesised (e.g. a collection background) is not found and stays unlocated.
     */
    private class Locator(private val unit: ReadingUnit, title: MappedText?, private val body: MappedText, private val piece: Post, sentences: List<String>) {
        private val positions: List<ClaimVerdicts.Located?>

        init {
            val out = ArrayList<ClaimVerdicts.Located?>(sentences.size)
            val screenTitle = unit.title
            out.add(
                if (screenTitle != null && title != null && piece.headline == title.text) ClaimVerdicts.Located(SentencePosition(0, MultiClaimDecoder.keyOf(0), 0, screenTitle.length, true), screenTitle)
                else ClaimVerdicts.Located(SentencePosition(0, MultiClaimDecoder.keyOf(0), -1, -1, true), null)
            )
            var cursor = 0
            for (j in 1 until sentences.size) {
                val s = sentences[j]
                var at = body.text.indexOf(s, cursor)
                if (at < 0) at = body.text.indexOf(s)
                val range = if (at >= 0) body.originalRange(at, at + s.length) else null
                if (range != null) {
                    // The quote is the whole screen sentence the located span sits in (the model's splitter cuts at
                    // line breaks), with full-width punctuation in Chinese; the position stays the model sentence's span.
                    out.add(ClaimVerdicts.Located(SentencePosition(j, MultiClaimDecoder.keyOf(j), range.first, range.last + 1, false), com.cognitivefirewall.android.core.text.QuoteDisplay.of(unit.text, range.first, range.last + 1)))
                    cursor = at + s.length
                } else out.add(ClaimVerdicts.Located(SentencePosition(j, MultiClaimDecoder.keyOf(j), -1, -1, false), null))
            }
            positions = out
        }

        fun locate(j: Int): ClaimVerdicts.Located? = positions.getOrNull(j)
    }
}
