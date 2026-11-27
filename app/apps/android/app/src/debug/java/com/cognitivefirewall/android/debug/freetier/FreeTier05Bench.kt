package com.cognitivefirewall.android.debug.freetier

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.freetier.runtime.Feed
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.ModelRunStats
import com.cognitivefirewall.android.freetier.runtime.SessionOptions
import com.cognitivefirewall.android.freetier.runtime.StudentRuntime
import com.cognitivefirewall.android.platform.models.AssetModelProvider
import com.cognitivefirewall.android.platform.models.ModelLayer
import com.cognitivefirewall.android.platform.ondevice.AndroidDeviceMemory
import com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime
import com.cognitivefirewall.android.platform.ondevice.OrtReflectSessionFactory
import com.cognitivefirewall.android.platform.ondevice.ProcessMemory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Debug builds only, shell-only through FreeTierBenchReceiver (DUMP permission): the STUDENT-05 two-layer chain on the device /
 * emulator. COUNTS ONLY in the result (stage timings, memory, layer mode; never text):
 *   cmd bench05  files/freetier05/{l1,l2}/ = manifest.json (final student-manifest-2), tokenizer.bin (compact), the model file(s)
 *                named in the manifest; law pack from assets. Runs invented posts (made-up sentences, en / zh, growing length)
 *                through StudentRuntime -> OnDeviceUnitAnalyzer (both layers, FWD-1); writes files/freetier05/bench05-<time>.json.
 *   cmd kitbench files/freetier05/kit/<model> (e.g. a kit's model.int8.onnx + .data): session load time, batch-1 latency on
 *                synthetic ids of the kit lengths (152 / 380 / 977 / 1250 tokens, a marker every 12), PSS before / after; for
 *                layer-2 runtime numbers (a single-claim graph, so no decoding).
 *   cmd bundle05 the model BUNDLED IN THE APK (assets/models/student-05, put there by tools/dev/android/drop-in-model.sh), exactly
 *                as the app runs it: [clear] deletes the private copies first so the first-launch copy (sha256 while copying) is
 *                timed per layer; the low-memory rule decides the layers (layer 2 neither copied nor loaded below 4.5 GiB);
 *                BundledStudentRuntime loads; invented posts run through its analyzer -> files/freetier05/bundle05-<time>.json.
 *                [allowFake]: the drop-in rehearsal bundle (FAKE students; results labelled fake).
 */
internal object FreeTier05Bench {
    fun bench05(app: Context, threads: Int, keepAliveMs: Long): String {
        val dir = File(app.filesDir, "freetier05")
        fun files(sub: String): StudentRuntime.LayerFiles? {
            val d = File(dir, sub); val m = File(d, "manifest.json"); val t = File(d, "tokenizer.bin")
            if (!m.isFile || !t.isFile) return null
            val text = m.readText()
            val model = Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(text.substringAfter("\"app\""))?.groupValues?.get(1) ?: return null
            val file = Regex("\"$model\"\\s*:\\s*\\{\\s*\"file\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: return null
            return StudentRuntime.LayerFiles(text, { t.inputStream() }, File(d, file))
        }
        val l1 = files("l1") ?: return "no layer 1 in ${dir.path}/l1"
        val l2 = files("l2")
        val stats = ModelRunStats(ProcessMemory)
        val pss0 = pssKb()
        val t0 = SystemClock.elapsedRealtimeNanos()
        val law = app.assets.open("freetier/law-pack-v3.33.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val rt = StudentRuntime.load(law, l1, l2, OrtReflectSessionFactory(), AndroidDeviceMemory(app), options = SessionOptions(threads = threads), stats = stats, keepAliveMs = keepAliveMs)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
        val pss1 = pssKb()
        val out = buildJsonObject {
            put("what", "STUDENT-05 two-layer bench (counts only)"); put("l1", rt.layer1.model.id); put("l1_fake", rt.layer1.model.fake)
            put("mode", rt.status.mode.name); put("mode_reason", rt.status.reason.name); put("layer2_problem", rt.layer2Problem ?: "none")
            put("total_mem", rt.status.totalBytes ?: -1); put("memory_class_mb", rt.status.memoryClassMb ?: -1); put("threads", threads)
            put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk ${android.os.Build.VERSION.SDK_INT}")
            put("load_ms", loadMs); put("pss_kb_before_load", pss0); put("pss_kb_after_l1_load", pss1)
            val analyzer = rt.analyzer()
            val per = LinkedHashMap<String, JsonObject>()
            for (lang in listOf("en", "zh")) for (n in listOf(1, 3, 10, 30)) {
                val text = invented(lang, n)
                val unit = ReadingUnit(null, "bench", null, text, if (lang == "zh") TextLanguage.ZH else TextLanguage.EN, emptyList(), false, false, true)
                val ms = (0 until 4).map { val s = SystemClock.elapsedRealtimeNanos(); val j = analyzer.analyze(unit); ((SystemClock.elapsedRealtimeNanos() - s) / 1_000_000) to j }
                per["$lang-$n"] = buildJsonObject {
                    put("ms", JsonPrimitive(ms.map { it.first }.sorted().let { it[it.size / 2] }))
                    put("model_calls", ms.last().second.modelCalls); put("verdict", ms.last().second.postVerdict ?: "null"); put("fake", ms.last().second.fake)
                }
            }
            put("runs", JsonObject(per))
            put("stats", JsonObject(stats.snapshot().mapValues { JsonPrimitive(it.value) }))
            put("pss_kb_after", pssKb()); put("native_heap_kb", Debug.getNativeHeapAllocatedSize() / 1024)
        }
        rt.close()
        val f = File(dir, "bench05-${System.currentTimeMillis()}.json"); f.writeText(out.toString())
        return "done ${f.name} load_ms=$loadMs mode=${out["mode"]}"
    }

    fun bundle05(app: Context, threads: Int, clear: Boolean, allowFake: Boolean): String {
        val dir = File(app.filesDir, "freetier05").apply { mkdirs() }
        val provider = AssetModelProvider.create(app)
        val b = provider.bundle() ?: return "no model bundle in this APK"
        if (b.placeholder) return "the APK carries the placeholder bundle (no model)"
        val pss0 = pssKb()
        val t00 = SystemClock.elapsedRealtimeNanos()
        if (clear) provider.clear()
        val clearMs = (SystemClock.elapsedRealtimeNanos() - t00) / 1_000_000
        val memory = AndroidDeviceMemory(app)
        val device = BundledStudentRuntime.editionPolicy().deviceStatus(memory.read(), layer2Installed = b.layer(ModelLayer.L2) != null)
        val copy = LinkedHashMap<String, JsonObject>()
        for (layer in listOf(ModelLayer.L1) + (if (device.mode == LayerMode.TWO_LAYERS) listOf(ModelLayer.L2) else emptyList())) {
            val was = provider.isPrepared(layer)
            val t = SystemClock.elapsedRealtimeNanos()
            val r = provider.prepare(layer)
            copy[layer.key] = buildJsonObject {
                put("already_copied", was); put("ms", (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000)
                put("bytes", b.layer(layer)!!.files.sumOf { it.bytes }); put("result", r.javaClass.simpleName)
            }
        }
        val stats = ModelRunStats(ProcessMemory)
        val rt = BundledStudentRuntime.create(app, allowFakeStudent = allowFake, stats = stats, options = SessionOptions(threads = threads))
        val t0 = SystemClock.elapsedRealtimeNanos()
        val parts = rt.open()
        val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
        val pss1 = pssKb()
        val loaded = rt.runtime
        val out = buildJsonObject {
            put("what", "bundled STUDENT-05 chain as the app runs it (counts only)"); put("bundle_version", b.version)
            put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk ${android.os.Build.VERSION.SDK_INT}")
            put("total_mem", device.totalBytes ?: -1); put("planned_mode", device.mode.name); put("planned_reason", device.reason.name)
            put("clear_ms", clearMs); put("copy", JsonObject(copy)); put("l2_copied_after", provider.isPrepared(ModelLayer.L2))
            put("status", rt.status().toString()); put("failure", rt.failureDetail ?: "none")
            put("load_ms", loadMs); put("threads", threads); put("pss_kb_before", pss0); put("pss_kb_after_load", pss1)
            if (parts != null && loaded != null) {
                put("model", parts.modelId); put("fake", parts.fake); put("mode", loaded.status.mode.name); put("mode_reason", loaded.status.reason.name)
                put("layer2_problem", loaded.layer2Problem ?: "none")
                val per = LinkedHashMap<String, JsonObject>()
                for (lang in listOf("en", "zh")) for (n in listOf(1, 3, 10, 30)) {
                    val text = invented(lang, n)
                    val unit = ReadingUnit(null, "bench", null, text, if (lang == "zh") TextLanguage.ZH else TextLanguage.EN, emptyList(), false, false, true)
                    val ms = (0 until 4).map { val s = SystemClock.elapsedRealtimeNanos(); val j = parts.analyzer.analyze(unit); ((SystemClock.elapsedRealtimeNanos() - s) / 1_000_000) to j }
                    per["$lang-$n"] = buildJsonObject {
                        put("first_ms", ms.first().first); put("ms", JsonPrimitive(ms.drop(1).map { it.first }.sorted().let { it[it.size / 2] }))
                        put("model_calls", ms.last().second.modelCalls); put("verdict", ms.last().second.postVerdict ?: "null"); put("failed", ms.last().second.failed)
                    }
                }
                put("runs", JsonObject(per))
                put("stats", JsonObject(stats.snapshot().mapValues { JsonPrimitive(it.value) }))
            }
            put("pss_kb_after", pssKb()); put("process_peak_bytes", ProcessMemory.peakBytes()); put("native_heap_kb", Debug.getNativeHeapAllocatedSize() / 1024)
        }
        loaded?.close()
        val f = File(dir, "bundle05-${System.currentTimeMillis()}.json"); f.writeText(out.toString())
        return "done ${f.name} load_ms=$loadMs mode=${out["mode"]} status=${out["status"]}"
    }

    fun kitbench(app: Context, model: String, threads: Int, int64Mask: Boolean, reps: Int): String {
        val f = File(File(app.filesDir, "freetier05/kit"), model)
        if (!f.isFile) return "no ${f.path}"
        val pss0 = pssKb(); val rss0 = ProcessMemory.residentBytes()
        val t0 = SystemClock.elapsedRealtimeNanos()
        val s = OrtReflectSessionFactory().open(f, SessionOptions(threads = threads))
        val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
        val pss1 = pssKb()
        val out = buildJsonObject {
            put("model", model); put("bytes", f.length() + File(f.parentFile, f.name + ".data").length()); put("threads", threads)
            put("load_ms", loadMs); put("pss_kb_before", pss0); put("pss_kb_after_load", pss1); put("rss_before", rss0)
            put("inputs", s.inputNames.joinToString(",")); put("outputs", s.outputNames.size)
            for (len in listOf(152, 380, 977, 1250)) {
                val ids = LongArray(len) { if (it == 0) 151644L else if (it == len - 1) 151643L else if (it % 12 == 0) 198L else 1000L + (it * 7919L) % 100000L }
                val shape = longArrayOf(1, len.toLong())
                val mask = BooleanArray(len) { ids[it] == 198L }
                val feeds = mapOf("input_ids" to Feed.Int64(ids, shape), "attention_mask" to Feed.Int64(LongArray(len) { 1L }, shape),
                    "start_mask" to (if (int64Mask) Feed.Int64(LongArray(len) { if (mask[it]) 1L else 0L }, shape) else Feed.Bool(mask, shape)))
                repeat(2) { s.run(feeds, s.outputNames) }
                val ms = (0 until reps).map { val a = SystemClock.elapsedRealtimeNanos(); s.run(feeds, s.outputNames); (SystemClock.elapsedRealtimeNanos() - a) / 1e6 }.sorted()
                put("ms_$len", JsonPrimitive(ms[ms.size / 2]))
            }
            put("pss_kb_after_runs", pssKb()); put("process_peak_bytes", ProcessMemory.peakBytes())
        }
        s.close()
        val o = File(File(app.filesDir, "freetier05"), "kitbench-${System.currentTimeMillis()}.json"); o.writeText(out.toString())
        return "done ${o.name} load_ms=$loadMs"
    }

    private fun pssKb(): Long = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong()

    /** Made-up sentences only (never real posts), repeated to a length. */
    private fun invented(lang: String, n: Int): String {
        val en = listOf("A new study claims that drinking cold water after meals doubles the risk of stomach illness.", "The author says the city council quietly approved the plan last week.",
            "Nobody has published the full report yet, according to the post.", "Readers are told to stop taking their usual medicine and switch to herbal tea instead.")
        val zh = listOf("帖子称，饭后喝冷水会让胃病风险翻倍。", "作者说市议会上周悄悄通过了这个方案。", "据帖子说，完整报告至今没有公布。", "文中让读者停掉常用药，改喝某种草药茶。")
        val src = if (lang == "zh") zh else en
        return (0 until n).joinToString("\n") { src[it % src.size] }
    }
}
