package com.cognitivefirewall.android.platform.experiment

import com.cognitivefirewall.android.debug.subtitle.SubtitleArm

/**
 * Debug builds only (src/debug; release has its own file returning null). The subtitle-OCR experimental arm: idle until an
 * adb shell broadcast starts it, and it never sends anything.
 */
internal object ServiceExperimentBinding {
    fun captureRecord(app: String, record: Map<String, Any?>) = com.cognitivefirewall.android.debug.setup.ProductCaptureTrace.record(app, record)

    /** Debug only: the video-subtitle sampler's step name, text-free, to logcat tag cf-vsub. */
    fun step(step: String) { android.util.Log.d("cf-vsub", step) }

    /** Debug only (latency test): logs WHEN a recognized line / segment contains the test marker (no text). */
    fun marker(kind: String, text: String) { if (LATENCY_MARKERS.any { it in text }) android.util.Log.d("cf-vsub", "marker_$kind") }
    private val LATENCY_MARKERS = listOf("放射")

    fun create(host: () -> ServiceExperimentHost): ServiceExperiment? = SubtitleArm.attach(host())
}
