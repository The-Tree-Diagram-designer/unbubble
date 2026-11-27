package com.cognitivefirewall.android.ui.manual

import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.pipeline.DEVICE_LOCAL_MODEL_ID
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ManualStatus
import com.cognitivefirewall.android.core.scoring.ABSTAIN_REASON_CODES
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.UnlocatedItemUi

/*
 * The in-app result card: the law program's verdict shown the way a reminder shows it
 * (ManualVerdicts.kt: consequence phrase + one plain fact line per nudge, "Look it up" for a needs-trace item, the scam text
 * alone for a scam warning; no self-question, no advice, no score), extraction limitations and always "preliminary,
 * not a fact-check" — or an honest "Not analyzed". No score layout is shown. Manual results show every
 * item, no delivery mode or topic filter (the user asked for this analysis).
 */

/** What the user should know about how the input was extracted ("extraction limitations"). */
enum class Limitation {
    /** Only the pasted/shared text was considered; surrounding context is not visible to the analysis. */
    SUBMITTED_TEXT_ONLY,

    /** Text was recognized on this device from the image; the image is not stored or uploaded. */
    IMAGE_OCR_ON_DEVICE,

    /** Recognizer quality signal was low: words may be missing or misread. */
    LOW_OCR_QUALITY,

    /** The input was longer than the app accepts and was cut. */
    INPUT_TRUNCATED,

    /** Nothing left the phone (the app has no network permission at all). */
    NOTHING_SENT,
}

enum class NotAnalyzedReason {
    /** No text could be extracted. Nothing was sent. */
    NO_ACCESSIBLE_TEXT,

    /** The image could not be opened or is not an image. Nothing was sent. */
    IMAGE_UNREADABLE,
    ABSTAINED,
    SENSITIVE_SKIPPED,
    UNAVAILABLE,
    INVALID_INPUT,
    CANCELLED,
}

sealed interface ManualResultUi {
    val limitations: List<Limitation>

    /**
     * The law program judged the text (ManualVerdicts.kt). Only [ManualVerdict.ITEMS] has something to show: [post] = the
     * located items, [unlocated] = case B, [incidentalUnlocated] = case C, [payCheck] = case A.
     */
    data class Verdict(
        val verdict: ManualVerdict,
        val post: ReminderPostUi?,
        override val limitations: List<Limitation>,
        val unlocated: List<UnlocatedItemUi> = emptyList(),
        val incidentalUnlocated: Boolean = false,
        val payCheck: Boolean = false,
    ) : ManualResultUi {
        init {
            val any = post != null || unlocated.isNotEmpty() || incidentalUnlocated || payCheck
            require((verdict == ManualVerdict.ITEMS) == any) { "items exactly when there is something to show" }
        }
    }

    data class NotAnalyzed(
        val reason: NotAnalyzedReason,
        /** Template reason shown under the headline (abstain reason), if any. */
        val reasonCode: ReasonCode?,
        override val limitations: List<Limitation>,
    ) : ManualResultUi
}

/** OCR quality below this shows the low-quality limitation (display only; scoring has its own preflight). */
const val LOW_OCR_QUALITY: Double = 0.6

fun limitationsFor(fromImage: Boolean, ocrQuality: Double?, truncated: Boolean, nothingSent: Boolean): List<Limitation> = buildList {
    add(if (fromImage) Limitation.IMAGE_OCR_ON_DEVICE else Limitation.SUBMITTED_TEXT_ONLY)
    if (fromImage && ocrQuality != null && ocrQuality < LOW_OCR_QUALITY) add(Limitation.LOW_OCR_QUALITY)
    if (truncated) add(Limitation.INPUT_TRUNCATED)
    if (nothingSent) add(Limitation.NOTHING_SENT)
}

/**
 * Maps a pipeline result to the card. [judgment] = the law program's verdicts for this analysis (ManualVerdictCapture); a
 * completed or abstained result with a judgment shows the verdict, one without (the legacy engine, or two analyses at once)
 * is "not analyzed" rather than a guess.
 */
fun manualResultUiOf(
    result: ManualAnalysisResult,
    fromImage: Boolean,
    ocrQuality: Double?,
    truncated: Boolean,
    judgment: ManualJudgment? = null,
    nowMs: Long = System.currentTimeMillis(),
): ManualResultUi {
    val risk = result.risk
    fun notAnalyzed(reason: NotAnalyzedReason, code: ReasonCode?, nothingSent: Boolean) =
        ManualResultUi.NotAnalyzed(reason, code, limitationsFor(fromImage, ocrQuality, truncated, nothingSent))
    return when (result.status) {
        ManualStatus.COMPLETED, ManualStatus.ABSTAINED -> when {
            judgment != null -> manualVerdictUiOf(judgment, limitationsFor(fromImage, ocrQuality, truncated, nothingSent = false), nowMs)
            result.status == ManualStatus.COMPLETED && !risk.abstained -> notAnalyzed(NotAnalyzedReason.UNAVAILABLE, null, nothingSent = false)
            else -> notAnalyzed(NotAnalyzedReason.ABSTAINED, risk.reasonCodes.firstOrNull() ?: risk.abstainReason?.let { ABSTAIN_REASON_CODES[it] }, nothingSent = risk.modelId == DEVICE_LOCAL_MODEL_ID)
        }
        ManualStatus.SKIPPED_SENSITIVE -> notAnalyzed(NotAnalyzedReason.SENSITIVE_SKIPPED, ReasonCode.SENSITIVE_SCREEN_SKIPPED, nothingSent = true)
        ManualStatus.UNAVAILABLE -> notAnalyzed(NotAnalyzedReason.UNAVAILABLE, ReasonCode.MODEL_UNAVAILABLE, nothingSent = false)
        ManualStatus.INVALID_INPUT -> notAnalyzed(NotAnalyzedReason.INVALID_INPUT, null, nothingSent = true)
        ManualStatus.CANCELLED -> notAnalyzed(NotAnalyzedReason.CANCELLED, null, nothingSent = false)
    }
}
