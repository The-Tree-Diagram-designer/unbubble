package com.cognitivefirewall.android.platform.ondevice

import com.cognitivefirewall.android.core.reading.UnitAnalyzer

/*
 * The seam between the app's reading flow and the student-model runtime (manifest-2, the multi-output ONNX runner, layer 1
 * mmBERT + layer 2 BidirLM, the layer-1 -> layer-2 forwarding). The wiring depends only on this interface. Both builds'
 * FreeTierBinding.studentRuntime return [BundledStudentRuntime] (the runtime on the files ModelAssetProvider copies out of
 * the APK). With no model in the APK (or the packaging placeholder) it reports NOT_BUNDLED: the reading flow reports
 * "model not ready" and reads nothing (no pretend analysis). [NoStudentRuntime] stays for tests.
 */

/** What the runtime reports without loading anything (cheap; may cache a one-time sha256 check). */
data class StudentRuntimeStatus(
    val state: State,
    /** Layers that will run on this phone: 2, or 1 on a low-memory phone (shown truthfully in Settings); 0 = none. */
    val layers: Int = 0,
) {
    enum class State {
        /** Bundled, checked against its manifest, loadable. */
        READY,

        /** No model in this build (or not yet extracted). */
        NOT_BUNDLED,

        /** A model file does not match its manifest's sha256: never loaded. */
        CHECKSUM_MISMATCH,

        /** Loading failed (out of memory, a broken file, an ONNX Runtime error). */
        LOAD_FAILED,
    }

    val ready: Boolean get() = state == State.READY && layers > 0
}

/**
 * What the reading flow runs per judged unit: the analyzer (split -> student layer 1 -> FWD-1 -> layer 2 on demand -> decode ->
 * law v3.33 -> ClaimVerdicts). The two-layer cascade lives in the analyzer itself (OnDeviceUnitAnalyzer over StudentLayer +
 * Layer2Source), so the runtime hands over the finished analyzer. The law pairing (MultiClaimSpec.requirePairsWith) is checked
 * by the runtime when it loads each layer. [fake] must be false for anything a release build loads.
 */
class StudentParts(val analyzer: UnitAnalyzer, val modelId: String, val fake: Boolean) {
    override fun toString(): String = "StudentParts(model=$modelId, fake=$fake)"
}

interface StudentRuntime {
    fun status(): StudentRuntimeStatus

    /** Loads on first use (the coordinator's thread) and returns the parts; null when not ready or loading failed. */
    fun open(): StudentParts?
}

/** No model at all (tests only; no build returns it). */
object NoStudentRuntime : StudentRuntime {
    override fun status(): StudentRuntimeStatus = StudentRuntimeStatus(StudentRuntimeStatus.State.NOT_BUNDLED)

    override fun open(): StudentParts? = null
}
