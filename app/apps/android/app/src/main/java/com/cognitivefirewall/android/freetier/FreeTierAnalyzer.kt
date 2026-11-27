package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.freetier.law.CompilationSplitter
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.model.FactDecoder
import com.cognitivefirewall.android.freetier.model.StudentManifest
import com.cognitivefirewall.android.freetier.text.EncodedPost
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.Post
import com.cognitivefirewall.android.freetier.text.Presplit
import com.cognitivefirewall.android.freetier.text.Sentences

/** Runs the student on one encoded item (ONNX Runtime on the phone; a fake in tests). */
fun interface StudentRunner {
    fun run(item: EncodedPost): FactDecoder.RawOutput
}

/**
 * The free tier end to end, nothing leaves the phone: post text -> pre-split (presplit-md60 v2) -> for each
 * piece: sentences (headline slot + body) -> mmBERT encoding -> student -> facts + doubt rule -> law program (the law pack the
 * manifest pairs with). A post's verdict combines its pieces the way the labeling line judges a split digest: each piece on
 * its own; the post shows a scam warning if any piece has one, else a nudge if any piece is nudged, else a verification
 * prompt (law v3.33) if any piece has one. Pure Kotlin (no Android types).
 *
 * Law v1.1 (= v3.22) and the launch law v3.33: the G2.1 compilation splitter ([CompilationSplitter], G2.1 第 2 追加款) runs first on the
 * whole post; when it splits, each item is one piece (headline slot = the post's headline + the collection's background,
 * text = the item) and is judged on its own, and the pre-split does not run; otherwise the pre-split runs as before. The
 * result keeps the splitter's record ([PostResult.g21]) and each piece's end_confirmed. In law v3.21 mode none of this runs:
 * the code path is the one above, unchanged.
 */
class FreeTierAnalyzer(
    private val manifest: StudentManifest,
    private val law: LawEngine,
    private val encoder: MmBertEncoder,
    private val runner: StudentRunner,
    private val clock: () -> Long = System::nanoTime,
) : OnDeviceAnalyzer {
    private val decoder = FactDecoder(manifest, law)

    /** [endConfirmed]: G2.1 items only (law v3.22 / v3.33) (an item followed by another was read to its end; the last one inherits the
     *  post's, unknown on the phone); null otherwise. */
    class PieceResult(val piece: Post, val sentences: List<String>, val encoded: EncodedPost, val verdict: FactDecoder.ItemVerdict, val modelNanos: Long, val endConfirmed: Boolean? = null)
    /** [g21]: the G2.1 splitter's result in law v3.22 / v3.33 mode (split or not, with its reason); null in law v3.21 mode. */
    class PostResult(val pieces: List<PieceResult>, val split: Boolean, val why: String, val chosen: PieceResult, val totalNanos: Long, val g21: CompilationSplitter.Result? = null) {
        val verdict: String? get() = chosen.verdict.verdict
    }

    fun analyzePost(text: String, language: String?, headline: String? = null, id: String = "post"): PostResult {
        val t0 = clock()
        val lang = if (language?.lowercase()?.startsWith("zh") == true) "zh" else "en"
        if (CompilationSplitter.appliesTo(law.mode)) return analyzeG21(Post(id = id, lang = lang, headline = headline, text = text), t0)
        val split = Presplit.presplit(Post(id = id, lang = lang, headline = headline, text = text))
        val pieces = split.pieces.map { p ->
            val sentences = Sentences.sentencesOf(p)
            val enc = encoder.encode(sentences)
            val m0 = clock(); val raw = runner.run(enc); val m1 = clock()
            PieceResult(p, sentences, enc, decoder.decode(raw, enc.starts), m1 - m0)
        }
        val rank = { v: String? -> rankOf(v) }
        val chosen = pieces.maxWith(compareBy<PieceResult> { rank(it.verdict.verdict) }.thenByDescending { pieces.indexOf(it) })
        return PostResult(pieces, split.split, split.why, chosen, clock() - t0)
    }

    /** Law v3.22 / v3.33: G2.1 items when the compilation splitter splits the post, else the pre-split pieces (as the
     *  reference compilation-split.mjs unitsOfPost); each unit runs through the student and the law program on its own. */
    private fun analyzeG21(post: Post, t0: Long): PostResult {
        val g = CompilationSplitter.split(post.text, endConfirmed = null, headline0 = post.headline, lang0 = post.lang)
        val pre = if (g.split) null else Presplit.presplit(post)
        val units = if (g.split) CompilationSplitter.units(post, g) else pre!!.pieces
        val pieces = units.mapIndexed { k, p ->
            val sentences = Sentences.sentencesOf(p)
            val enc = encoder.encode(sentences)
            val m0 = clock(); val raw = runner.run(enc); val m1 = clock()
            PieceResult(p, sentences, enc, decoder.decode(raw, enc.starts), m1 - m0, if (g.split) g.items[k].endConfirmed else null)
        }
        val rank = { v: String? -> rankOf(v) }
        val chosen = pieces.maxWith(compareBy<PieceResult> { rank(it.verdict.verdict) }.thenByDescending { pieces.indexOf(it) })
        return PostResult(pieces, g.split || pre!!.split, if (g.split) g.reason else pre!!.why, chosen, clock() - t0, g)
    }

    /** Which piece's verdict the post shows: a scam warning, else a nudge, else (law v3.33) a verification prompt, else a pending
     *  trace, else no nudge (combineChannels: a prompt beats every fact verdict but a nudge; the older order is unchanged). */
    private fun rankOf(v: String?): Int = when (v) { "scam_warning" -> 5; "nudge" -> 4; "scam_verify" -> 3; "needs_trace" -> 2; "no_nudge" -> 1; else -> 0 }

    override fun analyze(text: String, language: String?): OnDeviceResult {
        val r = analyzePost(text, language)
        return OnDeviceResult(r.verdict, r.chosen.verdict.facts, r.totalNanos / 1_000_000, modelId, rubricVersion)
    }

    /** e.g. "student02-small-int8" (fits the contract's model id pattern) and the law/program stamp. */
    val modelId: String get() = manifest.student.take(64)
    val rubricVersion: String get() = "${law.program}+law-${law.pack.lawVersion}".take(64)
}
