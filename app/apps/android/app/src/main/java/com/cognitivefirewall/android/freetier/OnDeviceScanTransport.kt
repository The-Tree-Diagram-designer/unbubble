package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.AnalyzeResponse
import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.ModelStatus
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.UsageMeter
import com.cognitivefirewall.android.core.pipeline.ReadingRequestKind
import com.cognitivefirewall.android.core.pipeline.ScanTransport
import com.cognitivefirewall.android.core.pipeline.TransportException
import com.cognitivefirewall.android.freetier.law.Facts

/** One post analysed on the phone: the combined verdict and the facts of the piece it came from. */
class OnDeviceResult(val verdict: String?, val facts: Facts, val elapsedMs: Long, val modelId: String, val rubricVersion: String)

/** The free tier's analyzer (pre-split -> student -> doubt layer -> law program); null text result = nothing could run. */
fun interface OnDeviceAnalyzer {
    fun analyze(text: String, language: String?): OnDeviceResult
}

/**
 * The pipeline's [ScanTransport] for the FREE tier: nothing leaves the phone. Every call runs the on-device analyzer on the
 * (already redacted) envelope text; the reading companion's three steps (position, scam, score) reuse one analysis of the
 * same content. Any failure is a [TransportException] (a quiet failure: no alert, no score, no history).
 */
class OnDeviceScanTransport(
    private val installed: () -> Boolean,
    private val analyzer: () -> OnDeviceAnalyzer?,
    val gate: FreeTierGate = FreeTierGate(),
    private val power: () -> PowerState? = { null },
) : ScanTransport {
    /** Why the last request did not run the model (counters only; never the text). */
    val skips = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Cheap (no model load): whether a model is installed. The model loads on the first analysis (pipeline thread). */
    override val available: Boolean get() = installed()

    private fun analyzeCached(text: String, language: String?): OnDeviceResult {
        val key = gate.key(text, language)
        return when (val d = gate.check(key, text, power())) {
            is FreeTierGate.Decision.Cached -> { skips.merge("cached", 1, Int::plus); d.result }
            is FreeTierGate.Decision.Skip -> { skips.merge(d.reason, 1, Int::plus); throw TransportException() }
            FreeTierGate.Decision.Run -> synchronized(this) {
                val a = analyzer() ?: throw TransportException()
                val r = try { a.analyze(text, language) } catch (e: RuntimeException) { throw TransportException() }
                gate.remember(key, r)
                r
            }
        }
    }

    private fun response(clientRequestId: String, contentId: String, captureSessionId: String?, locale: UiLocale, r: OnDeviceResult, position: String?) = AnalyzeResponse(
        requestId = "local-$clientRequestId", clientRequestId = clientRequestId, contentId = contentId, captureSessionId = captureSessionId,
        risk = OnDeviceRisk.risk(r.verdict, r.facts, r.modelId, r.rubricVersion, r.elapsedMs, locale),
        usage = UsageMeter(inputTokens = 0, outputTokens = 0, estimatedCostUsd = null, priceSource = null),
        contractVersion = CONTRACT_VERSION, modelStatus = ModelStatus.OK, readingPosition = position,
    )

    override suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse {
        val e = request.envelope
        val r = analyzeCached(e.text, e.language)
        val position = if (kind == ReadingRequestKind.POSITION) OnDeviceRisk.readingPosition(r.facts).name.lowercase() else null
        return response(request.clientRequestId, e.contentId, e.captureSessionId, request.locale, r, position)
    }

    override suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse {
        val e = request.envelope
        return response(request.clientRequestId, e.contentId, e.captureSessionId, request.locale, analyzeCached(e.text, e.language), null)
    }

    override suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse {
        val e = request.envelope
        return response(request.clientRequestId, e.contentId, e.captureSessionId, request.locale, analyzeCached(e.text, e.language), null)
    }
}

/**
 * Which analysis tier the pipeline uses. NONE (default) = no analysis engine (the Jev relay tier is gone with the relay
 * client; AppGraph wires NONE to NoAnalysisEngine); ON_DEVICE = the free tier.
 */
enum class AnalysisTier { NONE, ON_DEVICE }

/** Routes every pipeline call to the selected tier; ON_DEVICE reports itself unavailable when no model is installed. */
class TierSwitchTransport(private val none: ScanTransport, private val onDevice: ScanTransport, private val tier: () -> AnalysisTier) : ScanTransport {
    private fun t(): ScanTransport = if (tier() == AnalysisTier.ON_DEVICE) onDevice else none
    override val available: Boolean get() = t().available
    override suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse = t().reading(request, kind)
    override suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse = t().quickScan(request)
    override suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse = t().manualAnalyze(request)
}
