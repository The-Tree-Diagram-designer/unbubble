package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

/**
 * student-manifest-2 as the exporter writes it. The fixtures in src/test/resources/freetier/manifest2 were produced by the REAL
 * exporter function (s05_export_onnx.py manifest_draft, imported read-only with
 * synthetic temperatures / class weights and dummy model files), so the parser is checked against the export's field layout,
 * not against a hand copy of it. "final" = the draft + the app block.
 */
class StudentManifest2Test {
    private val dir = File("src/test/resources/freetier/manifest2")
    private fun read(name: String) = File(dir, name).readText()
    private val pack = LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText())
    private val law = LawProgram118(pack)

    @Test fun layer1DraftAsExported() {
        val m = StudentManifest2.parse(read("student-manifest-2.l1-base.draft.json"))
        assertTrue(m.draft); assertEquals(1, m.layer); assertEquals("student05-l1-base", m.student)
        assertEquals("facts-schema.v2.9.4", m.trainedFactsSchema); assertEquals("v3.33", m.trainedLaw); assertEquals("law-program-1.18", m.trainedLawProgram)
        assertEquals("law-pack-v3.33.json", m.lawPack); assertEquals("raw", m.reading)
        val e = m.encoding as StudentManifest2.Encoding.Layer1
        assertEquals(listOf(7, 2, 1, 0, 2048), listOf(e.markerId, e.clsId, e.sepId, e.padId, e.maxLen))
        assertEquals("bool", m.inputs.getValue("start_mask").dtype); assertEquals(listOf("B", "T"), m.inputs.getValue("input_ids").shape)
        assertEquals(listOf("logits_F1", "logits_F5", "logits_F2", "logits_F3", "logits_F6a", "logits_F7", "logits_F8", "logits_F9", "logits_F10", "ptr_logits", "count_logits"), m.outputNames)
        // per-head temperature of the chosen reading; raw reading = no biases
        assertEquals(1.0, m.postHeads[0].temperature, 1e-12) // F1 = facts index 0 -> 1.0 + 0.1 * 0
        assertTrue((m.postHeads + m.claimHeads).all { h -> h.bias.all { it == 0.0 } })
        assertEquals(1.9, m.countTemperature, 1e-9)
        // thresholds: "argmax" reads as null
        assertEquals(0.35, m.f6aThresholds.getValue("zh").tau4!!, 1e-12); assertNull(m.f6aThresholds.getValue("zh").tau5)
        assertNull(m.f6aThresholds.getValue("en").tau4); assertEquals(0.5, m.f6aThresholds.getValue("en").tau5!!, 1e-12)
        assertNull(m.app); assertNull(m.modelFile)
        assertThrows(IllegalArgumentException::class.java) { m.requireFinal() }
        m.requirePairsWith(pack)
        MultiClaimDecoder(m.spec(), law) // pairs: the export's option lists are the law pack's tables, item by item
    }

    @Test fun layer2DraftR0pCarriesBiases() {
        val m = StudentManifest2.parse(read("student-manifest-2.l2-merged.draft.json"))
        assertEquals(2, m.layer); assertEquals("r0p", m.reading)
        val e = m.encoding as StudentManifest2.Encoding.Layer2
        assertEquals(listOf(151644, 151643, 198, 2048), listOf(e.imStart, e.eot, e.nlMarker, e.maxLen))
        for (h in m.claimHeads) assertEquals(h.fact, h.fact in StudentManifest2.R0P_FACTS, h.bias.any { it != 0.0 })
        // bias = -log w / T exactly as written
        val f2 = m.claimHeads.first { it.fact == "F2" }
        assertEquals(-kotlin.math.ln(0.5) / f2.temperature, f2.bias[0], 1e-5)
        assertTrue(m.f6aThresholds.isEmpty())
        assertEquals(setOf("int8dyn", "int8wo"), m.files.keys); assertTrue(m.files.getValue("int8dyn").externalData)
    }

    /** MODEL-LINE MISMATCH: s05_export_onnx.py reads the decision as `(d.scores or d).chosen`, but s05-score.mjs writes
     *  `candidates[name].readings[reading].chosen`: re-running 959a with --decision decision-student05-l?.json silently writes
     *  `f6a_thresholds: {}` (the phone then decodes F6a by argmax). The app reads whatever the file says; the freeze step must
     *  check the thresholds are there (FREEZE checklist). */
    @Test fun theRealDecisionLayoutYieldsNoThresholds() {
        val m = StudentManifest2.parse(read("student-manifest-2.l1-base.realdecision.draft.json"))
        assertTrue(m.f6aThresholds.isEmpty())
    }

    @Test fun finalManifestsCarryTheAppBlock() {
        val l1 = StudentManifest2.parse(read("student-manifest-2.l1-base.final.json"))
        val a1 = l1.requireFinal()
        assertEquals("int8wo", a1.modelKey); assertEquals("student05-l1-base.int8wo.onnx", l1.modelFile!!.file); assertNull(a1.dataSha256)
        assertEquals("mmbert-tokenizer.bin", a1.tokenizerFile); assertEquals(0.4, a1.forward!!.tau!!, 1e-12); assertEquals(0.15, a1.forward!!.shareTarget!!, 1e-12)
        assertEquals(0.65, l1.spec().doubt!!.choiceTopMax, 1e-12) // default doubt rule when the app block names none
        val l2 = StudentManifest2.parse(read("student-manifest-2.l2-merged.final.json"))
        val a2 = l2.requireFinal()
        assertEquals("int8dyn", a2.modelKey); assertTrue(l2.modelFile!!.externalData); assertEquals(64, a2.dataSha256!!.length)
        assertEquals(1_500_000_000L, a2.peakBytesEstimate)
    }

    @Test fun refusals() {
        val base = Json.parseToJsonElement(read("student-manifest-2.l2-merged.final.json")).jsonObject
        fun bad(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
            val m = base.toMutableMap()
            edit(m)
            assertThrows(IllegalArgumentException::class.java) { StudentManifest2.parse(JsonObject(m).toString()) }
        }
        bad { it["manifest"] = JsonPrimitive("student-manifest-1") }
        bad { it["input_normalization"] = JsonPrimitive("none") }
        bad { it["layer"] = JsonPrimitive(3) }
        bad { it["max_claims"] = JsonPrimitive(2) }
        // r0p without the F6a bias block
        bad { m ->
            val ch = (m["claim_heads"] as JsonObject).toMutableMap()
            ch["F6a"] = JsonObject((ch["F6a"] as JsonObject).filterKeys { it != "bias" })
            m["claim_heads"] = JsonObject(ch)
        }
        // claim heads out of order
        bad { m -> val ch = (m["claim_heads"] as JsonObject); m["claim_heads"] = JsonObject(ch.entries.reversed().associate { it.key to it.value }) }
        // external data without its sha256
        bad { m -> m["app"] = JsonObject((m["app"] as JsonObject).filterKeys { it != "data_sha256" }) }
        // a model key that is not a file
        bad { m -> m["app"] = JsonObject((m["app"] as JsonObject) + ("model" to JsonPrimitive("fp32"))) }
        // a forward rule in the layer-2 manifest
        bad { m -> m["app"] = JsonObject((m["app"] as JsonObject) + ("forward" to Json.parseToJsonElement("""{"rule":"fwd-1","tau":0.3}"""))) }
        // a start_mask of float
        bad { m ->
            val onnx = (m["onnx"] as JsonObject).toMutableMap(); val ins = (onnx["inputs"] as JsonObject).toMutableMap()
            ins["start_mask"] = JsonPrimitive("float [B,T]"); onnx["inputs"] = JsonObject(ins); m["onnx"] = JsonObject(onnx)
        }
    }

    @Test fun pairingRefusesAnotherLawOrAChangedTable() {
        val m = StudentManifest2.parse(read("student-manifest-2.l1-base.final.json"))
        val v321 = LawPack.parse(File("src/main/assets/freetier/law-pack-v3.21.json").readText())
        assertThrows(IllegalArgumentException::class.java) { m.requirePairsWith(v321) }
        val o = Json.parseToJsonElement(read("student-manifest-2.l1-base.final.json")).jsonObject.toMutableMap()
        val ch = (o["claim_heads"] as JsonObject).toMutableMap()
        val f8 = (ch["F8"] as JsonObject).toMutableMap()
        f8["classes"] = Json.parseToJsonElement((f8["classes"]!!.jsonArray.reversed()).toString()); ch["F8"] = JsonObject(f8); o["claim_heads"] = JsonObject(ch)
        val swapped = StudentManifest2.parse(JsonObject(o).toString())
        assertThrows(IllegalArgumentException::class.java) { swapped.requirePairsWith(pack) }
    }

    @Test fun theSpecAppliesTemperatureAndBias() {
        val m = StudentManifest2.parse(read("student-manifest-2.l2-merged.final.json"))
        val d = MultiClaimDecoder(m.spec(), law)
        val h = m.claimHeads.first { it.fact == "F8" }
        val z = FloatArray(h.classes.size) { it * 0.37f - 0.5f }
        val p = d.probabilities(h, z)
        val raw = DoubleArray(z.size) { z[it] / h.temperature + h.bias[it] }
        val mx = raw.max(); val e = raw.map { exp(it - mx) }; val s = e.sum()
        for (i in p.indices) assertTrue(abs(p[i] - e[i] / s) < 1e-12)
    }

    /** The phone's F6a threshold rule == ft05-score.mjs f6aWithThresholds on 500 synthetic cases (generated by the JS function
     *  itself, law-program-1.18 v3.33 levels): every t4 / t5 combination of the GRID including "argmax". */
    @Test fun f6aThresholdRuleMatchesTheReference() {
        val g = Json.parseToJsonElement(File("src/test/resources/freetier/f6a-threshold-golden.json").readText()).jsonObject
        val values = g["values"]!!.jsonArray.map { it.jsonPrimitive.content }
        val d = MultiClaimDecoder(MultiClaimSpec.fromLawPack(pack), law)
        val h = d.spec.claimHeads.first { it.fact == "F6a" }
        assertEquals(values, h.classes)
        var n = 0
        for (c in g["cases"]!!.jsonArray) {
            val o = c.jsonObject
            val p = o["p"]!!.jsonArray.map { it.jsonPrimitive.int / 10000.0 }.toDoubleArray()
            fun t(k: String): Double? = o[k]!!.jsonPrimitive.let { if (it.isString) null else it.content.toDouble() }
            val got = h.classes[d.f6aWithThresholds(h, p, MultiClaimSpec.F6aThresholds(t("t4"), t("t5")))]
            assertEquals("case $n (t4 ${o["t4"]}, t5 ${o["t5"]})", o["want"]!!.jsonPrimitive.content, got)
            n++
        }
        assertEquals(500, n)
    }

    /** trace-1: the optional app.trace_threshold block as s05_export_onnx.py trace_from_decision writes it. */
    @Test fun traceThresholdIsOptional() {
        val o = Json.parseToJsonElement(read("student-manifest-2.l2-merged.final.json")).jsonObject
        val old = StudentManifest2.parse(o.toString())
        assertNull("kits without the block decode as before", old.app!!.trace); assertNull(old.spec().trace)
        val block = Json.parseToJsonElement("""{"rule": "trace-1", "tau": {"zh": 0.6, "en": null},
            "triggers": {"level_4": {"F2": ["unsourced_news", "reports_named_report"], "F7": ["S", "P"], "F8": ["named_primary_source", "named_weak_source", "public_record_expected", "attribution_doubt"]},
                         "level_5": {"F2": ["unsourced_news"], "F7": ["S", "P"], "F8": ["named_primary_source", "public_record_expected", "attribution_doubt"]}},
            "order": "after f6a_thresholds, before the doubt rule", "meaning": "...", "prereg": "plans/STUDENT-05-trace-threshold.json"}""").jsonObject
        fun with(b: JsonObject) = JsonObject(o + ("app" to JsonObject((o["app"] as JsonObject) + ("trace_threshold" to b)))).toString()
        val m = StudentManifest2.parse(with(block))
        val t = m.spec().trace!!
        assertEquals(mapOf("zh" to 0.6, "en" to null), t.tau); assertEquals(setOf("S", "P"), t.at(5)!!["F7"])
        MultiClaimDecoder(m.spec(), law)
        fun bad(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
            val b = block.toMutableMap(); edit(b)
            assertThrows(IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonObject(b))).spec() }
        }
        bad { it["rule"] = JsonPrimitive("trace-2") }
        bad { it["tau"] = Json.parseToJsonElement("""{"zh": 1.0, "en": null}""") }
        bad { it["tau"] = Json.parseToJsonElement("""{"zh": "off", "en": null}""") }
        bad { it["triggers"] = Json.parseToJsonElement("""{"level_3": {"F8": ["named_primary_source"]}}""") }
        bad { it["triggers"] = Json.parseToJsonElement("""{"level_4": {"F8": ["not_an_option"]}, "level_5": {"F8": ["named_primary_source"]}}""") }
    }

    /** doubt-cut-1: app.doubt.choice_top_max_by_lang as s05_export_onnx.py doubt_block writes it; null = off. */
    @Test fun doubtCutoffPerLanguage() {
        val o = Json.parseToJsonElement(read("student-manifest-2.l2-merged.final.json")).jsonObject
        val old = StudentManifest2.parse(o.toString()).spec().doubt!!
        assertEquals("older kits: 0.65 for every language", 0.65, old.cutoff("zh")!!, 1e-12); assertEquals(0.65, old.cutoff("en")!!, 1e-12)
        val block = Json.parseToJsonElement("""{"choice_top_max": 0.65, "unsure_needs_verdict_change": true, "never_unsure": ["F5"], "rule": "doubt-cut-1",
            "choice_top_max_by_lang": {"zh": null, "en": 0.55}, "meaning": "...", "prereg": "plans/STUDENT-05-doubt-cutoff.json"}""").jsonObject
        fun with(b: JsonObject) = JsonObject(o + ("app" to JsonObject((o["app"] as JsonObject) + ("doubt" to b)))).toString()
        val d = StudentManifest2.parse(with(block)).spec().doubt!!
        assertNull("zh off", d.cutoff("zh")); assertEquals(0.55, d.cutoff("en")!!, 1e-12); assertEquals(0.65, d.choiceTopMax, 1e-12)
        assertEquals(listOf("F5"), d.neverUnsure)
        val partial = StudentManifest2.parse(with(JsonObject(block + ("choice_top_max_by_lang" to Json.parseToJsonElement("""{"zh": 0.7}"""))))).spec().doubt!!
        assertEquals(0.7, partial.cutoff("zh")!!, 1e-12); assertEquals("a language not in the map: choice_top_max", 0.65, partial.cutoff("en")!!, 1e-12)
        fun bad(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
            val b = block.toMutableMap(); edit(b)
            assertThrows(IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonObject(b))).spec() }
        }
        bad { it["rule"] = JsonPrimitive("doubt-cut-2") }
        bad { it.remove("rule") }
        bad { it["choice_top_max_by_lang"] = Json.parseToJsonElement("""{"zh": 1.0, "en": null}""") }
        bad { it["choice_top_max_by_lang"] = Json.parseToJsonElement("""{"zh": "off", "en": null}""") }
        bad { it["choice_top_max_by_lang"] = JsonPrimitive(0.5) }
    }

    /** seg-1: app.segmentation as the segmentation rule's "app" block gives it; absent / null = whole units only. */
    @Test fun segmentationIsOptional() {
        val o = Json.parseToJsonElement(read("student-manifest-2.l1-base.final.json")).jsonObject
        val old = StudentManifest2.parse(o.toString())
        assertNull("kits without the block read whole units", old.app!!.segmentation); assertNull(old.spec().segmentation)
        val block = Json.parseToJsonElement("""{"rule": "seg-1", "prereg": "FT05-SEG-01", "merge": "any-nudge-highest-level-whole-first",
            "by_lang": {"zh": {"min_chars": 2000, "window_chars": 400, "overlap_sentences": 2, "slots": "all3", "max_windows": 24}, "en": null}}""").jsonObject
        fun with(b: kotlinx.serialization.json.JsonElement) = JsonObject(o + ("app" to JsonObject((o["app"] as JsonObject) + ("segmentation" to b)))).toString()
        assertNull("null = absent", StudentManifest2.parse(with(kotlinx.serialization.json.JsonNull)).spec().segmentation)
        val s = StudentManifest2.parse(with(block)).spec().segmentation!!
        val zh = s.forLang("zh")!!
        assertEquals(listOf(2000, 400, 2, 24), listOf(zh.minChars, zh.windowChars, zh.overlapSentences, zh.maxWindows)); assertEquals("all3", zh.slots)
        assertNull("en null = off", s.forLang("en")); assertNull("a missing language = off", s.forLang("ja")); assertEquals("FT05-SEG-01", s.prereg)
        MultiClaimDecoder(StudentManifest2.parse(with(block)).spec(), law)
        fun bad(why: String, edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
            val b = block.toMutableMap(); edit(b)
            assertThrows(why, IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonObject(b))) }
        }
        fun badZh(why: String, k: String, v: kotlinx.serialization.json.JsonElement?) = bad(why) { b ->
            val zhb = (b["by_lang"] as JsonObject)["zh"] as JsonObject
            val z = zhb.toMutableMap(); if (v == null) z.remove(k) else z[k] = v
            b["by_lang"] = JsonObject((b["by_lang"] as JsonObject) + ("zh" to JsonObject(z)))
        }
        bad("another rule") { it["rule"] = JsonPrimitive("seg-2") }
        bad("no rule") { it.remove("rule") }
        bad("another merge") { it["merge"] = JsonPrimitive("first-window") }
        bad("no prereg") { it.remove("prereg") }
        bad("by_lang not an object") { it["by_lang"] = JsonPrimitive(2000) }
        bad("a language entry neither null nor an object") { it["by_lang"] = Json.parseToJsonElement("""{"zh": 2000, "en": null}""") }
        badZh("another slots", "slots", JsonPrimitive("count"))
        badZh("no slots", "slots", null)
        badZh("zero min_chars", "min_chars", JsonPrimitive(0))
        badZh("negative window_chars", "window_chars", JsonPrimitive(-400))
        badZh("zero overlap", "overlap_sentences", JsonPrimitive(0))
        badZh("non-integer window_chars", "window_chars", JsonPrimitive(400.5))
        badZh("a string number", "min_chars", JsonPrimitive("2000"))
        badZh("missing max_windows", "max_windows", null)
        badZh("window_chars >= min_chars", "window_chars", JsonPrimitive(2000))
        badZh("max_windows 0", "max_windows", JsonPrimitive(0))
        badZh("max_windows 33", "max_windows", JsonPrimitive(33))
        assertThrows("app.segmentation not an object", IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonPrimitive("seg-1"))) }
        // the edges that pass
        badZhOk(block, "max_windows", 32, ::with); badZhOk(block, "max_windows", 1, ::with); badZhOk(block, "window_chars", 1999, ::with)
    }

    /** seg-guard-266: app.segmentation.window_nudge_min_level; absent / null = the old merge, else an integer 4 or 5. */
    @Test fun segmentationWindowGuardIsOptional() {
        val o = Json.parseToJsonElement(read("student-manifest-2.l1-base.final.json")).jsonObject
        val block = Json.parseToJsonElement("""{"rule": "seg-1", "prereg": "FT05-SEG-01", "merge": "any-nudge-highest-level-whole-first",
            "by_lang": {"zh": {"min_chars": 2000, "window_chars": 400, "overlap_sentences": 2, "slots": "all3", "max_windows": 24}, "en": null}}""").jsonObject
        fun with(v: kotlinx.serialization.json.JsonElement?): String {
            val b = if (v == null) block else JsonObject(block + ("window_nudge_min_level" to v))
            return JsonObject(o + ("app" to JsonObject((o["app"] as JsonObject) + ("segmentation" to b)))).toString()
        }
        assertNull("absent = the old merge", StudentManifest2.parse(with(null)).spec().segmentation!!.windowNudgeMinLevel)
        assertNull("null = absent", StudentManifest2.parse(with(kotlinx.serialization.json.JsonNull)).spec().segmentation!!.windowNudgeMinLevel)
        assertEquals(5, StudentManifest2.parse(with(JsonPrimitive(5))).spec().segmentation!!.windowNudgeMinLevel)
        assertEquals(4, StudentManifest2.parse(with(JsonPrimitive(4))).spec().segmentation!!.windowNudgeMinLevel)
        for (bad in listOf(JsonPrimitive(3), JsonPrimitive(6), JsonPrimitive(0), JsonPrimitive(4.5), JsonPrimitive("5"), JsonPrimitive(true), JsonObject(emptyMap())))
            assertThrows("window_nudge_min_level $bad", IllegalArgumentException::class.java) { StudentManifest2.parse(with(bad)) }
        assertThrows(IllegalArgumentException::class.java) { Segmentation(emptyMap(), "x", 3) }
    }

    /** f6a-class-1: the optional app.f6a_class_thresholds block as the precision rule's "app" block gives it. */
    @Test fun f6aClassThresholdsAreOptional() {
        val o = Json.parseToJsonElement(read("student-manifest-2.l2-merged.final.json")).jsonObject
        val old = StudentManifest2.parse(o.toString())
        assertNull("kits without the block decode as before", old.app!!.f6aClass); assertNull(old.spec().f6aClass)
        val block = Json.parseToJsonElement("""{"rule": "f6a-class-1", "prereg": "plans/STUDENT-05-precision-266.json",
            "t4_class": {"zh": {"hostility": 0.85, "own_money": 0.7}, "en": {"hostility": 0.9}}, "order": "after f6a_thresholds, before trace-1"}""").jsonObject
        fun with(b: kotlinx.serialization.json.JsonElement) = JsonObject(o + ("app" to JsonObject((o["app"] as JsonObject) + ("f6a_class_thresholds" to b)))).toString()
        assertNull("null = absent", StudentManifest2.parse(with(kotlinx.serialization.json.JsonNull)).spec().f6aClass)
        val m = StudentManifest2.parse(with(block))
        val c = m.spec().f6aClass!!
        assertEquals(0.85, c.tau("zh", "hostility")!!, 1e-12); assertEquals(0.7, c.tau("zh", "own_money")!!, 1e-12); assertEquals(0.9, c.tau("en", "hostility")!!, 1e-12)
        assertNull("a value missing = none", c.tau("en", "own_money")); assertNull("a language missing = none", c.tau("ja", "hostility"))
        MultiClaimDecoder(m.spec(), law)
        val zhOnly = StudentManifest2.parse(with(JsonObject(block + ("t4_class" to Json.parseToJsonElement("""{"zh": {"hostility": 0.85}, "en": null}"""))))).spec().f6aClass!!
        assertNull("en null = none", zhOnly.tau("en", "hostility")); assertEquals(0.85, zhOnly.tau("zh", "hostility")!!, 1e-12)
        val empty = StudentManifest2.parse(with(JsonObject(block + ("t4_class" to JsonObject(emptyMap()))))).spec().f6aClass!!
        assertNull(empty.tau("zh", "hostility"))
        fun bad(why: String, edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
            val b = block.toMutableMap(); edit(b)
            assertThrows(why, IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonObject(b))).spec() }
        }
        fun t4(json: String): (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit = { it["t4_class"] = Json.parseToJsonElement(json) }
        bad("another rule") { it["rule"] = JsonPrimitive("f6a-class-2") }
        bad("no rule") { it.remove("rule") }
        bad("no t4_class", { it.remove("t4_class") })
        bad("t4_class not an object", t4("0.8"))
        bad("a language entry neither null nor an object", t4("""{"zh": 0.8}"""))
        bad("tau 1", t4("""{"zh": {"hostility": 1.0}}"""))
        bad("tau 0", t4("""{"zh": {"hostility": 0}}"""))
        bad("tau negative", t4("""{"zh": {"hostility": -0.2}}"""))
        bad("tau a string", t4("""{"zh": {"hostility": "0.8"}}"""))
        bad("tau null", t4("""{"zh": {"hostility": null}}"""))
        bad("tau not a number", t4("""{"zh": {"hostility": "argmax"}}"""))
        bad("not an F6a option", t4("""{"zh": {"not_an_option": 0.8}}"""))
        bad("an option of another head", t4("""{"en": {"named_weak_source": 0.8}}"""))
        assertThrows("app.f6a_class_thresholds not an object", IllegalArgumentException::class.java) { StudentManifest2.parse(with(JsonPrimitive("f6a-class-1"))) }
        assertThrows("NaN", IllegalArgumentException::class.java) { MultiClaimSpec.F6aClassRule(mapOf("zh" to mapOf("hostility" to Double.NaN))) }
        // a value below level 4 parses (it is an F6a option) but the decoder refuses it against the law
        val low = StudentManifest2.parse(with(JsonObject(block + ("t4_class" to Json.parseToJsonElement("""{"zh": {"ordinary_choice": 0.8}}"""))))).spec()
        assertThrows("a class below level 4", IllegalArgumentException::class.java) { MultiClaimDecoder(low, law) }
    }

    private fun badZhOk(block: JsonObject, k: String, v: Int, with: (kotlinx.serialization.json.JsonElement) -> String) {
        val z = ((block["by_lang"] as JsonObject)["zh"] as JsonObject) + (k to JsonPrimitive(v))
        val b = JsonObject(block + ("by_lang" to JsonObject((block["by_lang"] as JsonObject) + ("zh" to JsonObject(z)))))
        StudentManifest2.parse(with(b)).spec().segmentation!!.forLang("zh")!!
    }

    @Test fun labelRowRounding() {
        val p = doubleArrayOf(0.123456, 0.00004, 0.876504)
        val q = MultiClaimDecoder.labelRowProbs(p, 2)
        assertEquals(0.1235, q[0], 1e-12); assertEquals(0.0, q[1], 0.0); assertEquals(0.8765, q[2], 1e-12)
        assertEquals("python round(4e-5, 4) of the argmax", 0.0, MultiClaimDecoder.labelRowProbs(doubleArrayOf(0.00004), 0)[0], 0.0)
    }
}
