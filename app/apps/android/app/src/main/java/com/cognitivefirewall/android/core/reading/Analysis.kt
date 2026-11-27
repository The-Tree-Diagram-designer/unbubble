package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.contracts.ClaimVerdict

/**
 * The reading flow's view of the model + law program (implemented on the phone by freetier OnDeviceUnitAnalyzer: unit split ->
 * student -> MultiClaimDecoder -> law v3.33 -> ClaimVerdicts). Synchronous: the host calls it on its reading thread. It must
 * not keep the text after returning and must not log it. A failure is a [UnitJudgment] with [UnitJudgment.failed] (a quiet
 * failure: nothing is shown).
 */
fun interface UnitAnalyzer {
    fun analyze(unit: ReadingUnit): UnitJudgment
}

/**
 * The verdicts of one unit. [verdicts] carry sentence positions in the unit ([ClaimVerdict.sentence]: in [ReadingUnit.title]
 * when inHeadline, else in [ReadingUnit.text]). [postVerdict] = the law's combined verdict (nudge | no_nudge | not_judged |
 * needs_trace | scam_warning | scam_verify; null when nothing could run). [modelCalls] / [modelNanos]: student runs and their
 * total time (energy counters). [fake]: produced by a stand-in model (debug), never presented as a real result. [flags]:
 * decoder anomaly counts by name (no text).
 */
class UnitJudgment(
    val verdicts: List<ClaimVerdict>,
    val postVerdict: String?,
    val modelCalls: Int,
    val modelNanos: Long,
    val failed: Boolean,
    val fake: Boolean = false,
    val flags: Map<String, Int> = emptyMap(),
) {
    override fun toString(): String = "UnitJudgment(verdicts=${verdicts.size}, post=$postVerdict, calls=$modelCalls, failed=$failed, fake=$fake, flags=$flags)"

    companion object {
        fun failed(modelCalls: Int = 0, modelNanos: Long = 0, fake: Boolean = false) = UnitJudgment(emptyList(), null, modelCalls, modelNanos, true, fake)
    }
}
