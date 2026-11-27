package com.cognitivefirewall.android.platform.ondevice

import com.cognitivefirewall.android.core.contracts.AnalyzeResponse
import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.ModelStatus
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.UsageMeter
import com.cognitivefirewall.android.core.pipeline.ReadingRequestKind
import com.cognitivefirewall.android.core.pipeline.ScanTransport
import com.cognitivefirewall.android.core.pipeline.TransportException
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.core.text.detectLanguage
import com.cognitivefirewall.android.freetier.OnDeviceRisk
import com.cognitivefirewall.android.freetier.law.Facts

/**
 * The coordinator's engine (ScanTransport) once the reading flow exists:
 *  - MANUAL analysis (always allowed by the privacy constraints) runs the reading flow's analyzer (multi-claim student ->
 *    law v3.33) on the text the user shared, already redacted by core/pipeline Manual, as one single-screen unit; the post
 *    verdict and the deciding claim's facts map onto the result contract through freetier OnDeviceRisk. No analyzer ready ->
 *    the legacy engine (debug: STUDENT-02 when switched on; release: NoAnalysisEngine, i.e. an honest "Not analyzed").
 *  - the legacy automatic calls (captions, the video-subtitle experiment) stay on [legacy]; [available] is the legacy engine's,
 *    so those experiments never start without it.
 * Runs on the coordinator's thread (the reading flow runs there too, so the one model is never used concurrently).
 */
class ReadingManualTransport(
    private val legacy: ScanTransport,
    private val analyzer: () -> UnitAnalyzer?,
    private val modelId: () -> String = { "on-device-student" },
    private val rubricVersion: String = "law-v3.33",
    private val nanoClock: () -> Long = System::nanoTime,
) : ScanTransport {
    override val available: Boolean get() = legacy.available

    override suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse = legacy.reading(request, kind)

    override suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse = legacy.quickScan(request)

    override suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse {
        val a = try { analyzer() } catch (_: RuntimeException) { null } ?: return legacy.manualAnalyze(request)
        val e = request.envelope
        val lang = when (e.language) {
            "zh" -> TextLanguage.ZH
            "en" -> TextLanguage.EN
            else -> detectLanguage(e.text)
        }
        val t0 = nanoClock()
        val j = try {
            a.analyze(ReadingUnit(null, "manual", null, e.text, lang, emptyList(), truncated = false, wholeText = true, single = true))
        } catch (_: RuntimeException) {
            throw TransportException()
        }
        // A FAKE model's output (debug stand-in) is never presented as an analysis of what the user shared.
        if (j.failed || j.fake) throw TransportException()
        val elapsedMs = (nanoClock() - t0) / 1_000_000
        val deciding = j.verdicts.firstOrNull { it.deciding } ?: j.verdicts.firstOrNull { !it.postLevel }
        val facts = Facts().apply {
            deciding?.f2?.let { put("F2", it) }
            deciding?.f7?.let { put("F7", it) }
            deciding?.f9?.let { put("F9", it) }
            deciding?.impact?.let { put("F6a", it) }
            if (deciding != null) put("F3", "fact")
        }
        val risk = OnDeviceRisk.risk(j.postVerdict, facts, modelId(), rubricVersion, elapsedMs, request.locale)
        return AnalyzeResponse(
            requestId = "local-${request.clientRequestId}", clientRequestId = request.clientRequestId, contentId = e.contentId,
            captureSessionId = e.captureSessionId, risk = risk,
            usage = UsageMeter(inputTokens = 0, outputTokens = 0, estimatedCostUsd = null, priceSource = null),
            contractVersion = CONTRACT_VERSION, modelStatus = ModelStatus.OK, readingPosition = null,
        )
    }
}
