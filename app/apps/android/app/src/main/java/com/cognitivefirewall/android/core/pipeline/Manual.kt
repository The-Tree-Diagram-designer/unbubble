package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.requestBudgetVersion
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.effectiveTopic
import com.cognitivefirewall.android.core.contracts.isValidClientRequestId
import com.cognitivefirewall.android.core.policy.AlertDecisionInput
import com.cognitivefirewall.android.core.policy.AlertOrigin
import com.cognitivefirewall.android.core.policy.DailyBudget
import com.cognitivefirewall.android.core.policy.LatencyStage
import com.cognitivefirewall.android.core.policy.NudgeDecisionInput
import com.cognitivefirewall.android.core.policy.decideAlert
import com.cognitivefirewall.android.core.policy.decideNudge
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.core.scoring.ScoringThresholds
import com.cognitivefirewall.android.core.gating.incompleteUnitCue
import com.cognitivefirewall.android.core.gating.shouldAbstainIncompleteUnit
import com.cognitivefirewall.android.core.scoring.applyIncompleteUnitPolicy
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk
import com.cognitivefirewall.android.core.scoring.formatNudge
import com.cognitivefirewall.android.core.scoring.localizeTopic
import com.cognitivefirewall.android.core.scoring.scoringPreflightAbstain
import com.cognitivefirewall.android.core.scoring.withTemplateReasons
import com.cognitivefirewall.android.core.text.contentIdFor
import com.cognitivefirewall.android.core.text.jsTrim
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.data.HistoryOrigin
import kotlinx.coroutines.CancellationException

/*
 * Port of the TypeScript reference manual analysis: manual, per-item analysis. Allowed in every mode —
 * it never reads the protection gates — but it is still minimized and redacted on device, uses `manual_share`
 * consent and `/v1/manual-analyze`, and is shown in the app only (never a notification). Not epoch-tagged: Stop /
 * Pause / mode switches do not cancel it. The card shows every tier the server suggested, without thresholds;
 * manual text is not prefiltered (the user chose it).
 */

/** modelId stamped on results decided on the device without any model call. */
const val DEVICE_LOCAL_MODEL_ID: String = "device-local"

private val RECORDED_STATUSES = setOf(ManualStatus.COMPLETED, ManualStatus.ABSTAINED, ManualStatus.SKIPPED_SENSITIVE, ManualStatus.UNAVAILABLE)
private val NO_GATES = ProtectionGates(isRecording = false, canAutoAnalyze = false, canAutoAlert = false, canManualAnalyze = true)

internal class ManualRuntime(
    val platform: Platform,
    val installSalt: String,
    val locale: UiLocale,
    val clock: PipelineClock,
    val ids: () -> String,
    val transport: ScanTransport,
    val timers: PipelineTimers,
    val timeoutMs: Long,
    val scoringThresholds: ScoringThresholds,
    val telemetry: PipelineTelemetry,
    val history: HistoryRecorder?,
    val recordManualHistory: () -> Boolean,
    /** Usage is recorded so automatic scans see the shared daily budget; manual is never blocked by it. */
    val budget: DailyBudget?,
    /** Called once per result the model actually assessed. */
    val recordDigest: (PreliminaryRisk, String) -> Boolean,
    /**
     * Is this topic enabled in the CURRENT preferences (null → OTHER)? Manual results are never filtered
     * (the user asked); the card marks the topic and a disabled topic code is not stored in history. Absent ⇒ every
     * topic counts as enabled.
     */
    val topicEnabled: ((Topic?) -> Boolean)? = null,
)

internal suspend fun runManualAnalysis(rt: ManualRuntime, input: ManualAnalysisInput): ManualAnalysisResult {
    rt.telemetry.count("manual_requested")
    val locale = input.locale ?: rt.locale
    fun local(status: ManualStatus, reason: AbstainReason, contentId: String?): ManualAnalysisResult =
        finish(rt, input, status, abstainedPreliminaryRisk(reason, locale, DEVICE_LOCAL_MODEL_ID, 0), locale, contentId)

    val raw = pickText(input)
    if (raw == null || input.source !in MANUAL_SOURCES || !manualSourceAllowed(rt.platform, input.source)) {
        rt.telemetry.count("manual_invalid_input")
        return local(ManualStatus.INVALID_INPUT, AbstainReason.INSUFFICIENT_TEXT, null)
    }
    val fromImage = input.imageOcrText != null
    val quality = if (fromImage) input.ocrQuality ?: 1.0 else 1.0

    val extractStart = rt.clock.monotonic()
    val minimized = minimizeText(raw)
    rt.telemetry.latency(LatencyOrigin.MANUAL, LatencyStage.EXTRACT, rt.clock.monotonic() - extractStart)
    if (minimized.sensitiveScreenLikely) {
        rt.telemetry.count("manual_skipped_sensitive")
        // Digest of the redacted text only, so the user can still find the row and give feedback.
        return local(ManualStatus.SKIPPED_SENSITIVE, AbstainReason.SENSITIVE_SCREEN_SKIPPED, contentIdFor(redactSensitive(raw).text, rt.installSalt))
    }
    if (shouldAbstainIncompleteUnit(raw, input.completeness)) {
        rt.telemetry.count("manual_abstained")
        return local(ManualStatus.ABSTAINED, AbstainReason.INCOMPLETE_UNIT, null)
    }
    if (minimized.text.isEmpty()) {
        rt.telemetry.count("manual_abstained")
        return local(ManualStatus.ABSTAINED, AbstainReason.INSUFFICIENT_TEXT, null)
    }
    val contentId = contentIdFor(minimized.text, rt.installSalt)
    scoringPreflightAbstain(minimized.text, quality, rt.scoringThresholds)?.let {
        rt.telemetry.count("manual_abstained")
        return local(ManualStatus.ABSTAINED, it, contentId)
    }

    val requestId = try {
        rt.ids().takeIf { isValidClientRequestId(it) }
    } catch (_: RuntimeException) {
        null
    }
    val nowIso = IsoTime.formatMillis(rt.clock.now())
    val envelope = buildManualEnvelope(input.source, fromImage, contentId, minimized, quality, nowIso)
    val request = requestId?.let { ManualAnalyzeRequest(it, locale, envelope, contractVersion = requestBudgetVersion(envelope)) }
    if (request == null || request.validate().isNotEmpty()) {
        rt.telemetry.count("manual_invalid_input")
        return local(ManualStatus.INVALID_INPUT, AbstainReason.INSUFFICIENT_TEXT, contentId)
    }

    val signal = AbortSignal()
    val unlink = input.signal?.invokeOnAbort { signal.abort(input.signal.reason ?: "aborted") } ?: {}
    val disarm = armTimeout(rt.timers, signal, rt.timeoutMs)
    val sentAt = rt.clock.monotonic()
    rt.telemetry.count("manual_sent")
    val response = try {
        raceAbort(signal) { rt.transport.manualAnalyze(request) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val cancelled = e is PipelineAbortException && e.reason != TIMEOUT_REASON
        rt.telemetry.count(if (cancelled) "manual_cancelled" else "manual_unavailable")
        // Network failure / timeout: honest "Analysis is unavailable right now", never a 0 score.
        return local(if (cancelled) ManualStatus.CANCELLED else ManualStatus.UNAVAILABLE, AbstainReason.MODEL_UNAVAILABLE, contentId)
    } finally {
        disarm()
        unlink()
    }

    if (response.validate().isNotEmpty() || response.clientRequestId != requestId || response.contentId != contentId) {
        rt.telemetry.count("manual_unavailable")
        return local(ManualStatus.UNAVAILABLE, AbstainReason.MODEL_UNAVAILABLE, contentId)
    }
    rt.telemetry.latency(LatencyOrigin.MANUAL, LatencyStage.NETWORK, rt.clock.monotonic() - sentAt)
    rt.budget?.recordUsage(response.usage)

    val risk = applyIncompleteUnitPolicy(withTemplateReasons(response.risk, locale),
        incompleteUnitCue(raw, input.completeness) != null || incompleteUnitCue(minimized.text) != null, locale)
    rt.telemetry.count(if (risk.abstained) "manual_abstained" else "manual_completed")
    return finish(rt, input, if (risk.abstained) ManualStatus.ABSTAINED else ManualStatus.COMPLETED, risk, locale, contentId)
}

private fun finish(rt: ManualRuntime, input: ManualAnalysisInput, status: ManualStatus, risk: PreliminaryRisk, locale: UiLocale, contentId: String?): ManualAnalysisResult {
    val dispatchStart = rt.clock.monotonic()
    // Policy row 1: a manual origin always renders in-app and never notifies, whatever the other inputs.
    val decision = decideAlert(AlertDecisionInput(risk, 0, NO_GATES, 0, 0, false, true, false, null, AlertOrigin.MANUAL))
    val display = formatAlert(risk, locale)
    val nudgeDecision = decideNudge(
        NudgeDecisionInput(risk, null, rt.platform, locale, NO_GATES, 0, 0, false, null, true, false, true, contentId ?: "", AlertOrigin.MANUAL),
    )
    val nudge = if (nudgeDecision.showInApp && !risk.abstained && risk.nudgeTier != NudgeTier.NONE) formatNudge(risk, locale) else null
    // The manual card shows everything but marks the topic (and whether it is off for automatic prompts).
    val topicOn = topicEnabledSafe(rt, risk.topic)
    val topic = if (risk.abstained) null else ManualTopicMark(effectiveTopic(risk.topic), localizeTopic(risk.topic, locale), topicOn)
    val sourceLabel = manualSourceLabel(input.source)
    if (risk.abstainReason != AbstainReason.INCOMPLETE_UNIT && risk.modelId != DEVICE_LOCAL_MODEL_ID && (status == ManualStatus.COMPLETED || status == ManualStatus.ABSTAINED)) {
        rt.recordDigest(risk, sourceLabel)
    }
    var historyRowId: String? = null
    if (risk.abstainReason != AbstainReason.INCOMPLETE_UNIT && decision.showInApp && contentId != null && status in RECORDED_STATUSES && rt.recordManualHistory()) {
        historyRowId = recordHistory(rt.history, rt.telemetry, rt.ids) { id ->
            historyRowFor(
                id = id,
                atIso = IsoTime.formatMillis(rt.clock.now()),
                origin = HistoryOrigin.MANUAL,
                contentId = contentId,
                sourceLabel = sourceLabel,
                // The user asked, so the row is kept, but a topic they turned off is not stored (it reveals interests).
                risk = if (topicOn) risk else risk.copy(topic = null),
                shownAlertKind = risk.alertKind,
                shownNudgeTier = if (risk.abstained) NudgeTier.NONE else risk.nudgeTier,
            )
        }
    }
    rt.telemetry.latency(LatencyOrigin.MANUAL, LatencyStage.DISPATCH, rt.clock.monotonic() - dispatchStart)
    return ManualAnalysisResult(status, risk, display, nudge, contentId, historyRowId, topic)
}

/** Topic check for the manual card; a missing accessor counts as enabled, a throwing one as disabled. */
private fun topicEnabledSafe(rt: ManualRuntime, topic: Topic?): Boolean {
    val enabled = rt.topicEnabled ?: return true
    return try {
        enabled(topic)
    } catch (_: RuntimeException) {
        false
    }
}

/** Exactly one non-blank string of `text` / `imageOcrText`. */
private fun pickText(input: ManualAnalysisInput): String? {
    if ((input.text == null) == (input.imageOcrText == null)) return null
    val value = input.text ?: input.imageOcrText ?: return null
    return value.takeIf { it.jsTrim().isNotEmpty() }
}
