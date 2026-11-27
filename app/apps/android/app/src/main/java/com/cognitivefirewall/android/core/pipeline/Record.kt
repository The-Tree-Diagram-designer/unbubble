package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AnalyzeResponse
import com.cognitivefirewall.android.core.contracts.EVIDENCE_GAP_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow

/*
 * Port of the TypeScript reference record step plus the transport seam (ScanTransport).
 * Only ids, integers and closed vocabularies are copied from a risk into history: `reasons` and `selfQuestions`
 * (rendered strings) are never stored — only signal / content-kind / topic CODES (history v2) and
 * the integer evidence-gap score the History card shows for a nudge ("存疑" / "Unverified").
 */

const val UNKNOWN_RUBRIC_VERSION: String = "unknown-rubric"
private const val UNKNOWN_MODEL: String = "unknown-model"
private val VERSION_ID = Regex("[A-Za-z0-9._:-]{1,64}")

private fun versionOr(value: String, fallback: String): String = if (VERSION_ID.matches(value)) value else fallback

fun historyRowFor(
    id: String,
    atIso: String,
    origin: HistoryOrigin,
    contentId: String,
    sourceLabel: String,
    risk: PreliminaryRisk,
    shownAlertKind: AlertKind?,
    shownNudgeTier: NudgeTier = NudgeTier.NONE,
): HistoryRow {
    val abstained = risk.abstained || risk.suspicionScore == null
    return HistoryRow(
        id = id,
        at = atIso,
        origin = origin,
        contentId = contentId,
        sourceLabel = sourceLabel,
        suspicionScore = if (abstained) null else risk.suspicionScore,
        categories = if (abstained) emptyList() else risk.categories.toList(),
        alertKind = if (abstained) null else shownAlertKind,
        abstainReason = if (abstained) (risk.abstainReason ?: AbstainReason.MODEL_UNAVAILABLE) else null,
        modelId = versionOr(risk.modelId, UNKNOWN_MODEL),
        rubricVersion = versionOr(risk.rubricVersion, UNKNOWN_RUBRIC_VERSION),
        userFeedback = null,
        contentKind = if (abstained) null else risk.contentKind,
        signals = if (abstained) emptyList() else risk.signals.toList(),
        topic = if (abstained) null else risk.topic,
        nudgeTier = if (abstained) NudgeTier.NONE else shownNudgeTier,
        evidenceGapScore = if (abstained) null else risk.evidenceGapScore?.takeIf { it in 0..100 && risk.contentKind in EVIDENCE_GAP_CONTENT_KINDS },
    )
}

/** Adds the row; a rejected row (or a failing id source) is counted and dropped, never thrown into the scan path. */
internal fun recordHistory(
    recorder: HistoryRecorder?,
    telemetry: PipelineTelemetry,
    nextId: () -> String,
    build: (id: String) -> HistoryRow,
): String? {
    if (recorder == null) return null
    return try {
        val row = build(nextId())
        if (row.validate().isEmpty() && recorder.record(row)) {
            telemetry.count("history_recorded")
            row.id
        } else {
            telemetry.count("history_rejected")
            null
        }
    } catch (_: RuntimeException) {
        telemetry.count("history_rejected")
        null
    }
}

/** Why a transport call produced no response (never carries a body). */
class TransportException(val timeout: Boolean = false) : Exception(if (timeout) "transport timeout" else "transport failure")

/**
 * The analysis engine port: on the device only, never a network call. Production has none yet
 * (app/NoAnalysisEngine: unavailable, every call throws); the on-device engine plugs in
 * here. Throws [TransportException] (or anything else) when no valid response is available; coroutine cancellation
 * cancels the call.
 */
enum class ReadingRequestKind { POSITION, SCAM, SCORE }

interface ScanTransport {
    suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse =
        throw TransportException() // unsupported transports fail closed, never run the full rubric before the gate

    suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse

    suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse

    /** False when there is no engine (this build): automatic capture then reads nothing at all. */
    val available: Boolean get() = true
}
