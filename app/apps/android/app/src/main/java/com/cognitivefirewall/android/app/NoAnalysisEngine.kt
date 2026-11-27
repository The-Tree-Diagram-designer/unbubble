package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.AnalyzeResponse
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.pipeline.ReadingRequestKind
import com.cognitivefirewall.android.core.pipeline.ScanTransport
import com.cognitivefirewall.android.core.pipeline.TransportException

/**
 * The pipeline's analysis engine in THIS build: none (the product runs purely on the
 * phone, with no relay and no remote inference; the Jev relay client was removed).
 *
 * Not a fake engine: it never produces a score, a label or an alert. [available] is false, so the platform reads nothing
 * automatically (ScanPipeline.automaticAnalysisAvailable, Home's "Not analyzing" line, the ongoing notification's "not in
 * this build" line); a manual analysis the user starts ends as an honest "Not analyzed" (core/pipeline Manual: the
 * [TransportException] becomes ManualStatus.UNAVAILABLE / model_unavailable, never a score and never a notification).
 */
object NoAnalysisEngine : ScanTransport {
    override val available: Boolean get() = false

    override suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse = throw TransportException()

    override suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse = throw TransportException()

    override suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse = throw TransportException()
}
