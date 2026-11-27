package com.cognitivefirewall.android.debug.freetier

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.freetier.model.FactDecoder
import com.cognitivefirewall.android.freetier.text.EncodedPost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.exp

/**
 * Shell-only (DUMP permission) free-tier switch and benchmark, debug builds only. Never logs or stores post text.
 *   am broadcast -n app.unbubble/.debug.freetier.FreeTierBenchReceiver -a app.unbubble.debug.FREETIER_BENCH --es cmd tier --ez on true|false
 *   am broadcast -n app.unbubble/.debug.freetier.FreeTierBenchReceiver -a app.unbubble.debug.FREETIER_BENCH --es cmd bench [--ei threads 4] [--es ref ref-int8-dev200.jsonl]
 * The bench runs in a background thread: (1) model load timings, (2) the reference fixture (token ids + the Python int8 ORT
 * probabilities of 200 dev items; no text) for parity and per-item model latency, (3) the whole pipeline (pre-split, tokenizer,
 * student, law) on invented posts of growing length. Result: files/freetier/bench-<time>.json and one logcat line.
 * STUDENT-05 two-layer chain (FreeTier05Bench; counts only, never text):
 *   ... --es cmd bench05 [--ei threads 4] [--el keepalive 0]     files/freetier05/{l1,l2}/ -> files/freetier05/bench05-<time>.json
 *   ... --es cmd kitbench --es model model.int8.onnx [--ei threads 4] [--ez int64mask true] [--ei reps 10]  (files/freetier05/kit/)
 *   ... --es cmd bundle05 [--ez clear true] [--ei threads 4] [--ez fake false]   the model bundled in the APK as the app runs it
 *                                            (first-launch copy timed with clear) -> files/freetier05/bundle05-<time>.json
 */
class FreeTierBenchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BuildConfig.APPLICATION_ID + ".debug.FREETIER_BENCH") return
        val app = context.applicationContext
        when (intent.getStringExtra("cmd")) {
            "tier" -> { FreeTierAssets.setTier(app, intent.getBooleanExtra("on", false)); resultData = "freetier tier ${FreeTierAssets.tier(app)}" }
            "bench" -> {
                val ref = intent.getStringExtra("ref") ?: "ref-allint8-dev200.jsonl"
                val entries = (intent.getStringExtra("cfg") ?: "").split(',').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
                val ort = OrtConfig(threads = intent.getIntExtra("threads", 4), cpuArena = intent.getBooleanExtra("arena", false),
                    memoryPattern = intent.getBooleanExtra("mempattern", false), optLevel = intent.getStringExtra("opt") ?: "all", entries = entries)
                val model = intent.getStringExtra("model"); val cap = intent.getIntExtra("cap", 0).takeIf { it > 0 }
                val parity = intent.getBooleanExtra("parity", model == null)
                thread(name = "freetier-bench") { val r = runCatching { bench(app, ort, ref, model, cap, parity) }; Log.i(TAG, "FREETIER_BENCH ${r.getOrElse { "failed ${it.javaClass.simpleName}: ${it.message}" }}") }
                resultData = "freetier bench started"
            }
            "bench05" -> {
                val threads = intent.getIntExtra("threads", 4); val keep = intent.getLongExtra("keepalive", 0L)
                thread(name = "freetier-bench05") { val r = runCatching { FreeTier05Bench.bench05(app, threads, keep) }; Log.i(TAG, "FREETIER_BENCH05 ${r.getOrElse { "failed ${it.javaClass.simpleName}: ${it.message}" }}") }
                resultData = "freetier bench05 started"
            }
            "kitbench" -> {
                val model = intent.getStringExtra("model") ?: "model.int8.onnx"
                val threads = intent.getIntExtra("threads", 4); val int64 = intent.getBooleanExtra("int64mask", true); val reps = intent.getIntExtra("reps", 10)
                thread(name = "freetier-kitbench") { val r = runCatching { FreeTier05Bench.kitbench(app, model, threads, int64, reps) }; Log.i(TAG, "FREETIER_KITBENCH ${r.getOrElse { "failed ${it.javaClass.simpleName}: ${it.message}" }}") }
                resultData = "freetier kitbench started"
            }
            "bundle05" -> {
                val threads = intent.getIntExtra("threads", 4); val clear = intent.getBooleanExtra("clear", false); val fake = intent.getBooleanExtra("fake", false)
                thread(name = "freetier-bundle05") { val r = runCatching { FreeTier05Bench.bundle05(app, threads, clear, fake) }; Log.i(TAG, "FREETIER_BUNDLE05 ${r.getOrElse { "failed ${it.javaClass.simpleName}: ${it.message}" }}") }
                resultData = "freetier bundle05 started"
            }
            else -> resultData = "freetier: cmd tier|bench|bench05|kitbench|bundle05"
        }
    }

    private fun bench(app: Context, ort: OrtConfig, refName: String, modelOverride: String?, cap: Int?, parity: Boolean): String {
        val threads = ort.threads
        FreeTierAssets.unload()
        val dir = File(app.filesDir, "freetier")
        val rss0 = pssKb()
        val t0 = SystemClock.elapsedRealtimeNanos()
        val loaded = FreeTierAssets.load(app, ort, modelOverride = modelOverride, maxLen = cap) ?: return "no model in ${dir.path}"
        val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
        val m = loaded.manifest
        val out = buildJsonObject {
            put("student", m.student); put("model_file", modelOverride ?: m.modelFile); put("model_bytes", File(dir, modelOverride ?: m.modelFile).length()); put("threads", threads)
            put("ort", ort.toString()); put("cap", cap ?: m.maxLen); put("parity_checked", parity)
            put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk ${android.os.Build.VERSION.SDK_INT} ${android.os.Build.SUPPORTED_ABIS.joinToString("/")}")
            put("cores", Runtime.getRuntime().availableProcessors())
            put("load_ms", loadMs); for ((k, v) in loaded.timings) put(k, v)
            put("ort_inputs", JsonArray(loaded.runner.inputNames.map { JsonPrimitive(it) })); put("ort_outputs", loaded.runner.outputNames.size)
            put("pss_kb_before_load", rss0); put("pss_kb_after_load", pssKb())

            // (2) reference fixture: parity with the Python int8 run, model latency on real dev lengths
            val refFile = File(dir, refName)
            if (refFile.isFile) { // for another model file the diffs are that model vs the chosen one; latency is what counts
                val lat = mutableListOf<Double>(); val toks = mutableListOf<Int>(); var maxDiff = 0.0; var items = 0
                val agree = LinkedHashMap<String, Int>(); var f4Agree = 0
                val decoder = FactDecoder(m, loaded.law)
                refFile.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        val r = Json.parseToJsonElement(line).jsonObject
                        val ids = r["ids"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
                        val starts = r["starts"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
                        val enc = EncodedPost(ids, starts, false, ids.size, starts.size)
                        val s = SystemClock.elapsedRealtimeNanos(); val raw = loaded.runner.run(enc); val e = SystemClock.elapsedRealtimeNanos()
                        if (items >= 2) { lat.add((e - s) / 1e6); toks.add(ids.size) } // first two = warm-up
                        val v = decoder.decode(raw, starts)
                        val probs = r["probs"]!!.jsonObject
                        for ((h, rd) in m.heads.zip(v.readings)) {
                            val want = probs[h.fact]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() }
                            for (i in want.indices) maxDiff = maxOf(maxDiff, abs(want[i] - rd.probs[i]))
                            if (want.indices.maxBy { want[it] } == rd.probs.indices.maxBy { rd.probs[it] }) agree.merge(h.fact, 1, Int::plus)
                        }
                        val wantF4 = r["ptr_top5"]?.jsonArray?.get(0)?.jsonArray?.get(0)?.jsonPrimitive?.int
                        if (wantF4 == v.mainClaimSentence) f4Agree++
                        items++
                    }
                }
                put("pss_kb_after_ref", pssKb()); put("ref_items", items); put("ref_max_abs_prob_diff", maxDiff)
                put("ref_argmax_agree", buildJsonObject { for ((k, c) in agree) put(k, c) }); put("ref_f4_agree", f4Agree)
                put("ref_model_ms", stats(lat)); put("ref_tokens", stats(toks.map { it.toDouble() }))
            } else put("ref", "absent: ${refFile.name}")

            // (3) whole pipeline on invented posts of growing length (no real text)
            put("pipeline", buildJsonObject {
                for (lang in listOf("en", "zh")) for (n in listOf(1, 3, 10, 30, 80)) {
                    val text = invented(lang, n)
                    val runs = (0 until 6).map { loaded.analyzer.analyzePost(text, lang) }.drop(1)
                    put("$lang-$n", buildJsonObject {
                        put("tokens", runs[0].chosen.encoded.ids.size); put("pieces", runs[0].pieces.size)
                        put("total_ms", stats(runs.map { it.totalNanos / 1e6 })); put("model_ms", stats(runs.map { r -> r.pieces.sumOf { it.modelNanos } / 1e6 }))
                        put("verdict", runs[0].verdict ?: "null")
                    })
                }
            })
            put("pss_kb_after_bench", pssKb()); put("native_heap_kb", Debug.getNativeHeapAllocatedSize() / 1024)
        }
        val f = File(dir, "bench-${System.currentTimeMillis()}.json"); f.writeText(out.toString())
        return "done ${f.name} load_ms=$loadMs ${out["ref_model_ms"]}"
    }

    private fun pssKb(): Long = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong()

    private fun stats(xs: List<Double>) = buildJsonObject {
        if (xs.isEmpty()) return@buildJsonObject
        val s = xs.sorted()
        put("n", s.size); put("mean", s.average()); put("p50", s[s.size / 2]); put("p90", s[(s.size * 9 / 10).coerceAtMost(s.size - 1)]); put("max", s.last())
    }

    /** Invented sentences only (never real posts), repeated to a length. */
    private fun invented(lang: String, n: Int): String {
        val en = listOf("A new study claims that drinking cold water after meals doubles the risk of stomach illness.", "The author says the city council quietly approved the plan last week.", "Nobody has published the full report yet, according to the post.", "Readers are told to stop taking their usual medicine and switch to herbal tea instead.")
        val zh = listOf("帖子称，饭后喝冷水会让胃病风险翻倍。", "作者说市议会上周悄悄通过了这个方案。", "据帖子说，完整报告至今没有公布。", "文中让读者停掉常用药，改喝某种草药茶。")
        val src = if (lang == "zh") zh else en
        return (0 until n).joinToString(if (lang == "zh") "" else " ") { src[it % src.size] }
    }

    companion object { private const val TAG = "FreeTier" }
}
