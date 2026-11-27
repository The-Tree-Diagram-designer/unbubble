package com.cognitivefirewall.android.ui.manual

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisInput
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.data.NoWrongMarks
import com.cognitivefirewall.android.data.WrongMarkPort
import com.cognitivefirewall.android.ui.model.ImageExtraction
import com.cognitivefirewall.android.ui.model.ImageFailure
import com.cognitivefirewall.android.ui.model.ImageRef
import com.cognitivefirewall.android.ui.model.ImageTextExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ManualStage { READING_IMAGE, ANALYZING }

/**
 * The user's own submission. Held in memory only (never in saved instance state, never logged); the
 * OCR text of an image is never kept in state at all — it goes straight to the pipeline.
 */
data class ManualUiState(
    val text: String = "",
    val truncated: Boolean = false,
    val image: ImageRef? = null,
    /** Arrived through the Android Share sheet (ACTION_SEND). */
    val fromShare: Boolean = false,
    val stage: ManualStage? = null,
    val result: ManualResultUi? = null,
    /** Items of [result] the user marked "Not right" (hidden from the card; reset with every new result). */
    val hiddenItems: Set<String> = emptySet(),
    /** The last "Not right" while its "Undo" is offered (the snackbar shows while this is set). */
    val wrongUndo: ManualWrongUndo? = null,
) {
    val busy: Boolean get() = stage != null
    val canAnalyze: Boolean get() = !busy && (image != null || text.isNotBlank())

    /** Never print user content. */
    override fun toString(): String =
        "ManualUiState(textLength=${text.length}, image=${image != null}, fromShare=$fromShare, stage=$stage, result=$result, hidden=${hiddenItems.size})"
}

/** What an undo of "Not right" on the manual card takes back; [key] = the salted sentence key when this mark added it. */
data class ManualWrongUndo(val itemId: String, val key: String?) {
    override fun toString(): String = "ManualWrongUndo(itemId=$itemId, key=${if (key == null) "none" else "set"})"
}

/**
 * "Analyze This Content": paste box, Share-sheet text, or ONE user-chosen image. Nothing is
 * analyzed until the user taps Analyze (a shared item only pre-fills the screen, so another app cannot
 * trigger an analysis by sharing). The image path runs on-device OCR on that image only. Uses
 * [ScanPipeline.analyzeManual] (the ScanCoordinator: redaction on device, manual_share consent, the on-device
 * model and law program; in-app only, never a notification, never in the reminder record) and shows the law
 * program's verdict taken from [verdicts] (ManualVerdicts.kt).
 */
class ManualAnalysisViewModel(
    private val pipeline: ScanPipeline,
    private val ocr: ImageTextExtractor,
    private val locale: () -> UiLocale,
    scope: CoroutineScope,
    private val verdicts: ManualVerdictSource = NoManualVerdicts,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** "Not right" marks (the same salted sentence keys the automatic reminders check; nothing leaves the phone). */
    private val wrongMarks: WrongMarkPort = NoWrongMarks,
) : ViewModel(scope) {
    private val _state = MutableStateFlow(ManualUiState())
    val state: StateFlow<ManualUiState> = _state.asStateFlow()

    private var job: Job? = null

    fun onTextChanged(text: String) {
        val capped = text.take(MAX_MANUAL_INPUT_CHARS)
        _state.update { it.copy(text = capped, truncated = text.length > MAX_MANUAL_INPUT_CHARS, image = null, result = null) }
    }

    /** ACTION_SEND text/plain: pre-fill only. */
    fun onSharedText(text: String) {
        onTextChanged(text)
        _state.update { it.copy(fromShare = true) }
    }

    /** A user-chosen (picker) or shared (ACTION_SEND image/ *) image: selected only, not read yet. */
    fun onImageChosen(image: ImageRef, shared: Boolean) {
        cancel()
        _state.update { ManualUiState(image = image, fromShare = shared) }
    }

    fun clear() {
        cancel()
        _state.value = ManualUiState()
    }

    fun dismissResult() {
        _state.update { it.copy(result = null) }
    }

    /** The Analyze button. One analysis at a time. */
    fun analyze() {
        val s = _state.value
        if (!s.canAnalyze) return
        val image = s.image
        val source = if (s.fromShare) ContentSource.ANDROID_SHARE else ContentSource.MANUAL_PASTE
        _state.update { it.copy(stage = if (image != null) ManualStage.READING_IMAGE else ManualStage.ANALYZING, result = null) }
        job = viewModelScope.launch {
            val result = try {
                if (image != null) analyzeImage(image, source) else analyzeText(s.text, source, s.truncated)
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                ManualResultUi.NotAnalyzed(NotAnalyzedReason.UNAVAILABLE, null, limitationsFor(image != null, null, s.truncated, nothingSent = false))
            }
            _state.update { it.copy(stage = null, result = result, hiddenItems = emptySet(), wrongUndo = null) }
        }
    }

    /**
     * "Not right" on one item of the card: hidden from the card, and its sentence's salted key is kept so an automatic
     * reminder never brings the same sentence up on this phone. "Undo" is offered ([undoWrong]).
     */
    fun markWrong(itemId: String) {
        val s = _state.value
        val result = s.result as? ManualResultUi.Verdict ?: return
        val item = result.post?.claims?.firstOrNull { it.id == itemId } ?: return
        if (itemId in s.hiddenItems || marking) return
        marking = true
        viewModelScope.launch {
            val key = try {
                wrongMarks.mark(item.sentence)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            _state.update {
                if (it.result !== result) it else it.copy(hiddenItems = it.hiddenItems + itemId, wrongUndo = ManualWrongUndo(itemId, key))
            }
        }.invokeOnCompletion { marking = false }
    }

    /** Takes the last "Not right" back (the item shows again; its key goes only if that mark added it). */
    fun undoWrong() {
        val undo = _state.value.wrongUndo ?: return
        _state.update { it.copy(hiddenItems = it.hiddenItems - undo.itemId, wrongUndo = null) }
        undo.key?.let { key -> viewModelScope.launch { try { wrongMarks.unmark(key) } catch (e: Exception) { if (e is CancellationException) throw e } } }
    }

    /** The snackbar went away without "Undo". */
    fun dismissWrongUndo() = _state.update { it.copy(wrongUndo = null) }

    /**
     * The snackbar of [shown] is gone (timed out, swiped, or the tab left while it was up): its undo is cleared unless a newer
     * mark replaced it, so it does not show again on the next visit.
     */
    fun wrongUndoGone(shown: ManualWrongUndo) = _state.update { if (it.wrongUndo === shown) it.copy(wrongUndo = null) else it }

    @Volatile private var marking = false

    private suspend fun analyzeText(text: String, source: ContentSource, truncated: Boolean): ManualResultUi {
        if (text.isBlank()) {
            return ManualResultUi.NotAnalyzed(NotAnalyzedReason.NO_ACCESSIBLE_TEXT, null, limitationsFor(false, null, truncated, nothingSent = true))
        }
        val mark = verdicts.mark()
        val r = pipeline.analyzeManual(ManualAnalysisInput(text = text, imageOcrText = null, ocrQuality = null, source = source, locale = locale()))
        return manualResultUiOf(r, fromImage = false, ocrQuality = null, truncated = truncated, judgment = verdicts.take(mark), nowMs = nowMs())
    }

    private suspend fun analyzeImage(image: ImageRef, source: ContentSource): ManualResultUi {
        return when (val x = ocr.extract(image)) {
            is ImageExtraction.Failed -> ManualResultUi.NotAnalyzed(
                when (x.reason) {
                    ImageFailure.OCR_FAILED -> NotAnalyzedReason.NO_ACCESSIBLE_TEXT
                    ImageFailure.OCR_UNAVAILABLE -> NotAnalyzedReason.UNAVAILABLE
                    else -> NotAnalyzedReason.IMAGE_UNREADABLE
                },
                null,
                limitationsFor(fromImage = true, ocrQuality = null, truncated = false, nothingSent = true),
            )
            is ImageExtraction.Text -> {
                val quality = x.quality.coerceIn(0.0, 1.0)
                if (x.text.isBlank()) {
                    // "Not analyzed — no accessible text", never an invented score. Nothing is sent.
                    ManualResultUi.NotAnalyzed(NotAnalyzedReason.NO_ACCESSIBLE_TEXT, null, limitationsFor(true, quality, false, nothingSent = true))
                } else {
                    _state.update { it.copy(stage = ManualStage.ANALYZING) }
                    val text = x.text.take(MAX_MANUAL_INPUT_CHARS)
                    val mark = verdicts.mark()
                    val r = pipeline.analyzeManual(
                        ManualAnalysisInput(text = null, imageOcrText = text, ocrQuality = quality, source = source, locale = locale()),
                    )
                    manualResultUiOf(
                        r, fromImage = true, ocrQuality = quality, truncated = x.text.length > MAX_MANUAL_INPUT_CHARS,
                        judgment = verdicts.take(mark), nowMs = nowMs(),
                    )
                }
            }
        }
    }

    private fun cancel() {
        job?.cancel()
        job = null
    }

    companion object {
        /** Input cap for the paste box / shared text (the pipeline minimizes further to the envelope cap). */
        const val MAX_MANUAL_INPUT_CHARS: Int = 10_000
    }
}
