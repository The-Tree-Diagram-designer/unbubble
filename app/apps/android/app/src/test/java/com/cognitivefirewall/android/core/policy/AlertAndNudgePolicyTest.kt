package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.abstainedRisk
import com.cognitivefirewall.android.core.pipeline.labelV2Risk
import com.cognitivefirewall.android.core.pipeline.lowRisk
import com.cognitivefirewall.android.core.pipeline.misleadingV2Risk
import com.cognitivefirewall.android.core.pipeline.nudgeV2Risk
import com.cognitivefirewall.android.core.pipeline.scamRisk
import com.cognitivefirewall.android.core.pipeline.scamV2Risk
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The alert and nudge policy as executable tables: every row of decideAlert / decideNudge / the overlay label in
 * precedence order, the threshold relabelers, classifyNudgeTier and the template copy (en-US + zh-CN).
 */
class AlertAndNudgePolicyTest {
    private val open = ProtectionGates(isRecording = true, canAutoAnalyze = true, canAutoAlert = true, canManualAnalyze = true)
    private val selective = SelectiveAppsAlertContext(required = true, sourceAppAllowed = true, sourceAppStillForeground = true)

    private fun alert(
        risk: PreliminaryRisk = scamRisk(),
        threshold: Int = 80,
        gates: ProtectionGates? = open,
        resultEpoch: Long = 3,
        currentEpoch: Long = 3,
        visible: Boolean = true,
        warned: Boolean = false,
        rate: Boolean = true,
        sel: SelectiveAppsAlertContext? = selective,
        origin: AlertOrigin = AlertOrigin.AUTOMATIC,
    ) = decideAlert(AlertDecisionInput(risk, threshold, gates, resultEpoch, currentEpoch, visible, warned, rate, sel, origin))

    @Test
    fun decideAlertRowsInPrecedenceOrder() {
        assertEquals(AlertDecision(false, true, AlertDecisionReason.MANUAL_IN_APP), alert(origin = AlertOrigin.MANUAL, gates = null, visible = false))
        assertEquals(AlertDecisionReason.STALE_EPOCH, alert(resultEpoch = 2).reason)
        assertEquals(AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED, alert(gates = null).reason)
        assertEquals(AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED, alert(gates = open.copy(canAutoAlert = false)).reason)
        assertEquals(AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED, alert(gates = open.copy(canAutoAnalyze = false)).reason)
        assertEquals(AlertDecisionReason.CONTENT_NOT_VISIBLE, alert(visible = false).reason)
        assertEquals(AlertDecisionReason.SOURCE_APP_NOT_ALLOWED, alert(sel = selective.copy(sourceAppAllowed = false)).reason)
        assertEquals(AlertDecisionReason.SOURCE_APP_CHANGED, alert(sel = selective.copy(sourceAppStillForeground = false)).reason)
        assertEquals(AlertDecisionReason.NOTIFY, alert(sel = SelectiveAppsAlertContext(false, false, false)).reason)
        assertEquals(AlertDecisionReason.INVALID_THRESHOLD, alert(threshold = 101).reason)
        assertEquals(AlertDecisionReason.INVALID_THRESHOLD, alert(threshold = -1).reason)
        assertEquals(AlertDecisionReason.ABSTAINED, alert(risk = abstainedRisk()).reason)
        assertEquals(AlertDecisionReason.INVALID_SCORE, alert(risk = scamRisk().copy(suspicionScore = 101)).reason)
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, alert(risk = scamRisk(79)).reason)
        assertEquals(AlertDecisionReason.NOTIFY, alert(risk = scamRisk(80)).reason) // equal notifies
        assertEquals(AlertDecisionReason.NO_ALERT_KIND, alert(risk = scamRisk().copy(alertKind = null)).reason)
        assertEquals(AlertDecisionReason.NO_CATEGORIES, alert(risk = scamRisk().copy(categories = emptyList())).reason)
        assertEquals(AlertDecisionReason.NOT_ALERT_TIER, alert(risk = misleadingV2Risk()).reason)
        assertEquals(AlertDecisionReason.ALREADY_WARNED, alert(warned = true).reason)
        assertEquals(AlertDecisionReason.RATE_LIMITED, alert(rate = false).reason)
        assertEquals(AlertDecision(true, true, AlertDecisionReason.NOTIFY), alert())
        assertEquals(AlertDecision(true, true, AlertDecisionReason.NOTIFY), alert(risk = scamV2Risk()))
        assertFalse(alert(rate = false).showInApp)
    }

    @Test
    fun rescoreForThresholdNeverNotifiesAndUsesRows7To13() {
        assertEquals(ThresholdEligibility(true, ThresholdReason.MEETS_THRESHOLD), rescoreForThreshold(scamRisk(60), 60))
        assertEquals(ThresholdReason.BELOW_THRESHOLD, rescoreForThreshold(scamRisk(59), 60).reason)
        assertEquals(ThresholdReason.INVALID_THRESHOLD, rescoreForThreshold(scamRisk(), 200).reason)
        assertEquals(ThresholdReason.ABSTAINED, rescoreForThreshold(abstainedRisk(), 0).reason)
        assertEquals(ThresholdReason.NOT_ALERT_TIER, rescoreForThreshold(misleadingV2Risk(), 10).reason)
        assertTrue(usesAlertChannel(lowRisk()))
        assertFalse(usesAlertChannel(nudgeV2Risk()))
        assertTrue(usesAlertChannel(scamV2Risk()))
    }

    @Test
    fun formatAlertMatchesTheReadmeTable() {
        val misleading = lowRisk(86)
        assertEquals("Potentially misleading claim · Suspicion 86/100 · Not fact-checked", formatAlert(misleading, UiLocale.EN_US).title)
        assertEquals("可能存在误导的说法 · 可疑度 86/100 · 未经事实核查", formatAlert(misleading, UiLocale.ZH_CN).title)
        assertEquals("Possible scam warning · Suspicion 92/100 · Not fact-checked", formatAlert(scamRisk(), UiLocale.EN_US).title)
        assertEquals("疑似诈骗提醒 · 可疑度 92/100 · 未经事实核查", formatAlert(scamRisk(), UiLocale.ZH_CN).title)
        val plain = scamRisk(12).copy(alertKind = null, reasonCodes = emptyList(), reasons = emptyList())
        assertEquals(FormattedAlert("Preliminary risk check · Suspicion 12/100 · Not fact-checked", "No independent fact-check performed"), formatAlert(plain, UiLocale.EN_US))
        assertEquals("初步风险检查 · 可疑度 12/100 · 未经事实核查", formatAlert(plain, UiLocale.ZH_CN).title)
        val abstained = abstainedPreliminaryRisk(AbstainReason.BUDGET_EXHAUSTED, UiLocale.EN_US, "device-local", 0)
        assertEquals(FormattedAlert("Not analyzed · Not fact-checked", "Daily analysis limit reached; try again later"), formatAlert(abstained, UiLocale.EN_US))
        assertEquals("未分析 · 未经事实核查", formatAlert(abstained, UiLocale.ZH_CN).title)
        val noReason = abstained.copy(reasonCodes = emptyList(), reasons = emptyList(), abstainReason = AbstainReason.NO_CLAIM)
        assertEquals("No claim to assess here", formatAlert(noReason, UiLocale.EN_US).body)
        val three = scamRisk().copy(reasonCodes = listOf(ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER, ReasonCode.CREATES_URGENCY_OR_SECRECY, ReasonCode.CLAIMS_OFFICIAL_AUTHORITY), reasons = listOf("a", "b", "c"))
        assertEquals("Asks for money or a transfer; Pressures you to act fast or keep it secret", formatAlert(three, UiLocale.EN_US).body)
        assertEquals("要求付款或转账；催促立即行动或要求保密", formatAlert(three, UiLocale.ZH_CN).body)
        // Free text in risk.reasons is ignored.
        assertFalse(formatAlert(scamRisk().copy(reasons = listOf("ECHO")), UiLocale.EN_US).body.contains("ECHO"))
    }

    /** Row-precedence tests use an explicit threshold of 60 (the default of 75 is covered on its own below). */
    private val prefs60 = DEFAULT_NUDGE_PREFERENCES.copy(overlayLabels = true, nudgeThreshold = 60)

    private fun nudge(
        risk: PreliminaryRisk = nudgeV2Risk(),
        prefs: NudgePreferences? = prefs60,
        platform: Platform = Platform.ANDROID,
        gates: ProtectionGates? = open,
        resultEpoch: Long = 1,
        visible: Boolean = true,
        sel: SelectiveAppsAlertContext? = null,
        nudged: Boolean = false,
        rate: Boolean = true,
        labeled: Boolean = false,
        anchor: String = "anchor-content-id-0001",
        origin: AlertOrigin = AlertOrigin.AUTOMATIC,
        factualOnly: Boolean = DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY,
    ) = decideNudge(NudgeDecisionInput(risk, prefs, platform, UiLocale.EN_US, gates, resultEpoch, 1, visible, sel, nudged, rate, labeled, anchor, origin, factualClaimsOnly = factualOnly))

    @Test
    fun decideNudgeInstantRowsInPrecedenceOrder() {
        val manual = nudge(origin = AlertOrigin.MANUAL)
        assertEquals(NudgeDecision(false, true, NudgeDecisionReason.MANUAL_IN_APP, OverlayDecision(false, OverlayDecisionReason.MANUAL_IN_APP, null)), manual)
        assertEquals(NudgeDecisionReason.STALE_EPOCH, nudge(resultEpoch = 0).reason)
        assertEquals(NudgeDecisionReason.AUTO_ALERT_NOT_PERMITTED, nudge(gates = open.copy(canAutoAlert = false)).reason)
        assertEquals(NudgeDecisionReason.CONTENT_NOT_VISIBLE, nudge(visible = false).reason)
        assertEquals(NudgeDecisionReason.SOURCE_APP_NOT_ALLOWED, nudge(sel = selective.copy(sourceAppAllowed = false)).reason)
        assertEquals(NudgeDecisionReason.SOURCE_APP_CHANGED, nudge(sel = selective.copy(sourceAppStillForeground = false)).reason)
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, nudge(prefs = null).reason)
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, nudge(prefs = DEFAULT_NUDGE_PREFERENCES.copy(nudgeThreshold = 101)).reason)
        assertEquals(NudgeDecisionReason.INSTANT_NUDGES_OFF, nudge(prefs = DEFAULT_NUDGE_PREFERENCES.copy(instantNudges = false)).reason)
        assertEquals(NudgeDecisionReason.ABSTAINED, nudge(risk = abstainedRisk()).reason)
        assertEquals(NudgeDecisionReason.NOT_NUDGE_TIER, nudge(risk = scamV2Risk()).reason)
        assertEquals(NudgeDecisionReason.NOT_NUDGE_TIER, nudge(risk = nudgeV2Risk().copy(contentKind = ContentKind.OPINION_OR_COMMENTARY)).reason)
        assertEquals(NudgeDecisionReason.INVALID_SCORE, nudge(risk = nudgeV2Risk().copy(evidenceGapScore = null)).reason)
        assertEquals(NudgeDecisionReason.BELOW_THRESHOLD, nudge(risk = nudgeV2Risk(59)).reason)
        assertEquals(NudgeDecisionReason.NUDGE, nudge(risk = nudgeV2Risk(60)).reason) // equal nudges
        assertEquals(NudgeDecisionReason.NO_SIGNALS, nudge(risk = nudgeV2Risk(70).copy(signals = emptyList(), selfQuestions = emptyList())).reason)
        assertEquals(NudgeDecisionReason.ALREADY_NUDGED, nudge(nudged = true).reason)
        assertEquals(NudgeDecisionReason.RATE_LIMITED, nudge(rate = false).reason)
        val ok = nudge()
        assertTrue(ok.instant && ok.showInApp)
    }

    /** Same as TS: default threshold 75 on factual and mixed claims, for the nudge and the chip. */
    @Test
    fun defaultsNudgeFactualAndMixedClaimsFrom75() {
        val defaults = DEFAULT_NUDGE_PREFERENCES.copy(overlayLabels = true)
        assertEquals(75, defaults.nudgeThreshold)
        assertFalse(DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY)
        for (kind in listOf(ContentKind.FACTUAL_CLAIM, ContentKind.MIXED)) {
            assertEquals(kind.name, NudgeDecisionReason.BELOW_THRESHOLD, nudge(risk = nudgeV2Risk(74).copy(contentKind = kind), prefs = defaults).reason)
            assertEquals(kind.name, OverlayDecisionReason.BELOW_THRESHOLD, nudge(risk = nudgeV2Risk(74).copy(contentKind = kind), prefs = defaults).overlay.reason)
            assertEquals(kind.name, NudgeDecisionReason.NUDGE, nudge(risk = nudgeV2Risk(75).copy(contentKind = kind), prefs = defaults).reason)
            assertEquals(kind.name, OverlayDecisionReason.LABEL, nudge(risk = nudgeV2Risk(75).copy(contentKind = kind), prefs = defaults).overlay.reason)
            assertEquals(kind.name, NudgeTier.EPISTEMIC_NUDGE, classifyNudgeTier(nudgeV2Risk(75).copy(contentKind = kind), TierThresholds(alertThreshold = 80, nudgeThreshold = 75)))
        }
        assertEquals(setOf(ContentKind.FACTUAL_CLAIM, ContentKind.MIXED), nudgeContentKinds())
    }

    /** The optional factual-claims-only rule (= TS `factualClaimsOnly`): off by default; when on, MIXED is never nudged or chipped. */
    @Test
    fun factualClaimsOnlyOptionRefusesMixedResults() {
        val defaults = DEFAULT_NUDGE_PREFERENCES.copy(overlayLabels = true)
        val mixed = nudgeV2Risk(99).copy(contentKind = ContentKind.MIXED)
        assertEquals(setOf(ContentKind.FACTUAL_CLAIM), nudgeContentKinds(factualClaimsOnly = true))
        for (p in listOf(defaults, prefs60, defaults.copy(nudgeThreshold = 0))) {
            val off = nudge(risk = mixed, prefs = p)
            assertEquals(NudgeDecisionReason.NUDGE, off.reason)
            assertEquals(OverlayDecisionReason.LABEL, off.overlay.reason)
            val on = nudge(risk = mixed, prefs = p, factualOnly = true)
            assertEquals(NudgeDecisionReason.NOT_NUDGE_TIER, on.reason)
            assertEquals(OverlayDecisionReason.NO_LABEL_TIER, on.overlay.reason)
            assertEquals(NudgeDecisionReason.NUDGE, nudge(risk = nudgeV2Risk(99), prefs = p, factualOnly = true).reason)
        }
        assertEquals(NudgeThresholdReason.MEETS_THRESHOLD, rescoreNudgeForThreshold(mixed, 0).reason)
        assertEquals(NudgeThresholdReason.NOT_NUDGE_TIER, rescoreNudgeForThreshold(mixed, 0, factualClaimsOnly = true).reason)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, classifyNudgeTier(mixed, TierThresholds(alertThreshold = 80, nudgeThreshold = 0)))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(mixed, TierThresholds(alertThreshold = 80, nudgeThreshold = 0, factualClaimsOnly = true)))
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, classifyNudgeTier(nudgeV2Risk(95), TierThresholds(alertThreshold = 80, nudgeThreshold = 95, factualClaimsOnly = true)))
        // Manual analysis still shows every tier in the app.
        assertEquals(NudgeDecisionReason.MANUAL_IN_APP, nudge(risk = mixed, prefs = defaults, factualOnly = true, origin = AlertOrigin.MANUAL).reason)
    }

    @Test
    fun overlayLabelRowsInPrecedenceOrder() {
        assertEquals(OverlayDecisionReason.STALE_EPOCH, nudge(resultEpoch = 0).overlay.reason)
        assertEquals(OverlayDecisionReason.INVALID_PREFERENCES, nudge(prefs = null).overlay.reason)
        assertEquals(OverlayDecisionReason.OVERLAY_ANDROID_ONLY, nudge(platform = Platform.IOS).overlay.reason)
        assertEquals(OverlayDecisionReason.OVERLAY_LABELS_OFF, nudge(prefs = DEFAULT_NUDGE_PREFERENCES).overlay.reason)
        assertEquals(OverlayDecisionReason.INVALID_ANCHOR, nudge(anchor = "short").overlay.reason)
        assertEquals(OverlayDecisionReason.ABSTAINED, nudge(risk = abstainedRisk()).overlay.reason)
        assertEquals(OverlayDecisionReason.NO_LABEL_TIER, nudge(risk = scamV2Risk()).overlay.reason)
        assertEquals(OverlayDecisionReason.NO_LABEL_TIER, nudge(risk = labelV2Risk().copy(contentKind = ContentKind.FACTUAL_CLAIM)).overlay.reason)
        assertEquals(OverlayDecisionReason.INVALID_SCORE, nudge(risk = nudgeV2Risk().copy(evidenceGapScore = 101)).overlay.reason)
        assertEquals(OverlayDecisionReason.BELOW_THRESHOLD, nudge(risk = nudgeV2Risk(10)).overlay.reason)
        assertEquals(OverlayDecisionReason.NO_SIGNALS, nudge(risk = nudgeV2Risk(70).copy(signals = emptyList(), selfQuestions = emptyList())).overlay.reason)
        assertEquals(OverlayDecisionReason.ALREADY_LABELED, nudge(labeled = true).overlay.reason)
        // Not time-throttled: a rate-limited nudge can still be labeled.
        val limited = nudge(rate = false)
        assertEquals(NudgeDecisionReason.RATE_LIMITED, limited.reason)
        assertEquals(OverlayLabel(NudgeTier.EPISTEMIC_NUDGE, "Unverified · No source given · Not fact-checked", "anchor-content-id-0001"), limited.overlay.label)
        assertEquals(OverlayLabel(NudgeTier.OPINION_LABEL, "This is an opinion · Not fact-checked", "anchor-content-id-0001"), nudge(risk = labelV2Risk()).overlay.label)
        assertNull(nudge(labeled = true).overlay.label)
    }

    @Test
    fun relabelersAndTierClassification() {
        assertEquals(NudgeThresholdEligibility(true, NudgeThresholdReason.MEETS_THRESHOLD), rescoreNudgeForThreshold(nudgeV2Risk(60), 60))
        assertEquals(NudgeThresholdReason.INVALID_THRESHOLD, rescoreNudgeForThreshold(nudgeV2Risk(), -5).reason)
        assertEquals(NudgeThresholdReason.ABSTAINED, rescoreNudgeForThreshold(abstainedRisk(), 60).reason)
        assertEquals(NudgeThresholdReason.NOT_NUDGE_TIER, rescoreNudgeForThreshold(labelV2Risk(), 60).reason)
        assertEquals(NudgeThresholdReason.BELOW_THRESHOLD, rescoreNudgeForThreshold(nudgeV2Risk(10), 60).reason)
        val t = TierThresholds(alertThreshold = 80, nudgeThreshold = 60)
        assertEquals(NudgeTier.SCAM_ALERT, classifyNudgeTier(scamV2Risk(92), t))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(scamV2Risk(70), t))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(scamRisk().copy(alertKind = AlertKind.POTENTIALLY_MISLEADING), t))
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, classifyNudgeTier(nudgeV2Risk(72), t))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(nudgeV2Risk(40), t))
        assertEquals(NudgeTier.OPINION_LABEL, classifyNudgeTier(labelV2Risk(ContentKind.QUOTATION_OR_REPORTING), t))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(abstainedRisk(), t))
        assertEquals(NudgeTier.NONE, classifyNudgeTier(lowRisk(), t))
    }

    @Test
    fun instantNudgeCopyIsTemplatesOnly() {
        val r = nudgeV2Risk(signals = listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.CAUSAL_LEAP, EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.RUMOR_OR_HEARSAY, EpistemicSignal.MISSING_CONTEXT))
        val en = formatInstantNudge(r, UiLocale.EN_US)
        assertEquals(InstantNudgeCopy("Unverified · No source given · Not fact-checked", "Where does this claim come from?", "Cause and effect not shown; Based on hearsay"), en)
        val zh = formatInstantNudge(r, UiLocale.ZH_CN)
        assertEquals("未经证实 · 没给出来源 · 未经事实核查", zh.title)
        assertEquals("这个说法出自哪里？", zh.selfQuestion)
        assertEquals("因果关系缺少依据；来自传闻", zh.body)
        val label = formatInstantNudge(labelV2Risk(), UiLocale.ZH_CN)
        assertEquals("这是观点 · 未经事实核查", label.title)
        assertNull(label.selfQuestion)
        assertEquals("未进行独立事实核查", label.body)
        assertFalse(en.toString().contains("CANARY"))
    }
}
