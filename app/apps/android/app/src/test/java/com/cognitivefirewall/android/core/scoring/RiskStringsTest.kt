package com.cognitivefirewall.android.core.scoring

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.pipeline.abstainedRisk
import com.cognitivefirewall.android.core.pipeline.labelV2Risk
import com.cognitivefirewall.android.core.pipeline.nudgeV2Risk
import com.cognitivefirewall.android.core.pipeline.scamRisk
import com.cognitivefirewall.android.core.pipeline.scamV2Risk
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Kotlin copy tables are byte-identical to packages/risk-core/src/scoring/strings.ts (parsed when the repository
 * checkout is available), and the format functions follow the TS reference.
 */
class RiskStringsTest {
    private fun tsSource(): String? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            File(dir, "packages/risk-core/src/scoring/strings.ts").takeIf { it.isFile }?.let { return it.readText().replace("\r\n", "\n") }
            dir = dir.parentFile
        }
        return null
    }

    private fun table(source: String, name: String): Map<String, Pair<String, String>> {
        val start = source.indexOf("export const $name")
        assertTrue("missing $name", start >= 0)
        val end = listOf(source.indexOf("\n});", start), source.indexOf("\n} satisfies", start)).filter { it > start }.minOrNull()!!
        return Regex("""(\w+):\s*\{\s*'en-US':\s*'([^']*)',\s*'zh-CN':\s*'([^']*)',?\s*\}""")
            .findAll(source.substring(start, end)).associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
    }

    @Test
    fun everyTableMatchesTheTypeScriptReference() {
        val src = tsSource()
        assumeTrue("scoring/strings.ts not found", src != null)
        val s = src!!
        val reasons = table(s, "RISK_REASON_TEMPLATES")
        assertEquals(ReasonCode.entries.map { it.wireName() }.toSet(), reasons.keys)
        for ((code, copy) in RISK_REASON_TEMPLATES) assertEquals(code.wireName(), reasons.getValue(code.wireName()), copy.en to copy.zh)
        val ui = table(s, "RISK_UI_STRINGS")
        assertEquals(ui.keys, RiskUiString.entries.map { it.tsKey }.toSet())
        for (k in RiskUiString.entries) assertEquals(k.tsKey, ui.getValue(k.tsKey), k.copy.en to k.copy.zh)
        val labels = table(s, "SIGNAL_LABELS")
        val questions = table(s, "SELF_QUESTION_TEMPLATES")
        assertEquals(EpistemicSignal.entries.map { it.wireName() }.toSet(), labels.keys)
        assertEquals(EpistemicSignal.entries.map { it.wireName() }.toSet(), questions.keys)
        for (sig in EpistemicSignal.entries) {
            assertEquals(labels.getValue(sig.wireName()), SIGNAL_LABELS.getValue(sig).en to SIGNAL_LABELS.getValue(sig).zh)
            assertEquals(questions.getValue(sig.wireName()), SELF_QUESTION_TEMPLATES.getValue(sig).en to SELF_QUESTION_TEMPLATES.getValue(sig).zh)
        }
        val nudge = table(s, "NUDGE_UI_STRINGS")
        assertEquals(nudge.keys, NudgeUiString.entries.map { it.tsKey }.toSet())
        for (k in NudgeUiString.entries) assertEquals(nudge.getValue(k.tsKey), k.copy.en to k.copy.zh)
        assertTrue(s.contains("'en-US': Object.freeze({ field: ' · ', reason: '; ' })"))
        assertTrue(s.contains("'zh-CN': Object.freeze({ field: ' · ', reason: '；' })"))
        assertTrue(s.contains("Object.freeze({ 'en-US': ' — ', 'zh-CN': ' —— ' })"))
    }

    @Test
    fun noCopyClaimsAVerdictOrAStance() {
        val all = RISK_REASON_TEMPLATES.values + RiskUiString.entries.map { it.copy } + SIGNAL_LABELS.values + SELF_QUESTION_TEMPLATES.values + NudgeUiString.entries.map { it.copy }
        val banned = Regex("""(?i)\bverified\b|\btrue\b|\bfalse\b|fact check passed|\bliberal\b|\bconservative\b|\bleft-wing\b|\bright-wing\b""")
        for (c in all) {
            assertFalse(c.en, banned.containsMatchIn(c.en))
            assertFalse(c.zh, c.zh.contains("已核实") || c.zh.contains("真实") || c.zh.contains("虚假"))
        }
    }

    @Test
    fun formatNudgeAndLines() {
        val n = formatNudge(nudgeV2Risk(), UiLocale.EN_US)
        assertEquals(FormattedNudge(NudgeTier.EPISTEMIC_NUDGE, "Unverified · No source given", "Unverified · No source given · Not fact-checked", "Where does this claim come from?"), n)
        assertEquals("Unverified · No source given — Where does this claim come from? · Not fact-checked", formatNudgeLine(nudgeV2Risk(), UiLocale.EN_US))
        assertEquals("未经证实 · 没给出来源 —— 这个说法出自哪里？ · 未经事实核查", formatNudgeLine(nudgeV2Risk(), UiLocale.ZH_CN))
        assertEquals("This reports what someone else said · Not fact-checked", formatNudge(labelV2Risk(ContentKind.QUOTATION_OR_REPORTING), UiLocale.EN_US).title)
        assertEquals("Possible scam warning · Not fact-checked", formatNudge(scamV2Risk(), UiLocale.EN_US).title)
        assertNull(formatNudge(scamV2Risk(), UiLocale.EN_US).selfQuestion)
        val abstained = formatNudge(abstainedRisk(), UiLocale.ZH_CN)
        assertEquals(FormattedNudge(NudgeTier.NONE, null, "未分析 · 未经事实核查", null), abstained)
        assertEquals("Not fact-checked", formatNudge(scamRisk().copy(nudgeTier = NudgeTier.NONE), UiLocale.EN_US).title)
        assertEquals("Unverified · Not fact-checked", formatNudge(nudgeV2Risk().copy(signals = emptyList(), selfQuestions = emptyList()), UiLocale.EN_US).title)
        assertEquals("Possible scam warning · Suspicion 92/100 · Not fact-checked", formatRiskSummaryLine(scamRisk(), UiLocale.EN_US))
        assertEquals("Not rated · Opinion or viewpoint, not rated · Not fact-checked", formatRiskSummaryLine(abstainedRisk(), UiLocale.EN_US))
    }

    @Test
    fun preflightAndLocalAbstentions() {
        assertEquals(AbstainReason.INSUFFICIENT_TEXT, scoringPreflightAbstain("Wow so true", 1.0))
        assertNull(scoringPreflightAbstain("This sentence is long enough to judge.", 1.0))
        assertEquals(AbstainReason.LOW_EXTRACTION_QUALITY, scoringPreflightAbstain("This sentence is long enough to judge.", 0.49))
        assertEquals(AbstainReason.LOW_EXTRACTION_QUALITY, scoringPreflightAbstain("This sentence is long enough to judge.", Double.NaN))
        assertNull(scoringPreflightAbstain("今天天气很好啊", 1.0)) // 7 CJK >= 6
        assertEquals(AbstainReason.INSUFFICIENT_TEXT, scoringPreflightAbstain("今天天气好", 1.0))
        assertNull(scoringPreflightAbstain("今天天 abcdef", 1.0)) // 3/6 + 6/12 = 1: mixed text uses the weighted sum
        assertEquals(MeaningfulCharCounts(0, 0), countMeaningfulChars("!!! 😀 ..."))
        val r = abstainedPreliminaryRisk(AbstainReason.MODEL_UNAVAILABLE, UiLocale.ZH_CN, "bad model id!", -5, "")
        assertTrue(r.validate().isEmpty())
        assertEquals("unknown-model", r.modelId)
        assertEquals(listOf("暂时无法分析"), r.reasons)
        assertEquals(0, r.elapsedMs)
        assertEquals(NudgeTier.NONE, r.nudgeTier)
        assertNull(r.suspicionScore)
        val templated = withTemplateReasons(nudgeV2Risk().copy(reasonCodes = listOf(ReasonCode.NO_CLAIM), reasons = listOf("ECHO")), UiLocale.EN_US)
        assertEquals(listOf("No claim to assess here"), templated.reasons)
        assertEquals(listOf("Where does this claim come from?", "What is this number compared with?"), templated.selfQuestions)
        assertEquals(AbstainReason.entries.toSet(), ABSTAIN_REASON_CODES.keys)
    }
}
