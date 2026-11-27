package com.cognitivefirewall.android.platform.ondevice

import android.content.Context
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.freetier.AnalysisTier
import com.cognitivefirewall.android.freetier.OnDeviceAnalyzer
import com.cognitivefirewall.android.freetier.PowerState

/**
 * Release builds.
 *
 * READING FLOW (release builds construct the reading flow too): the student runtime ([studentRuntime]: the runtime on both
 * model layers bundled in the APK, BundledStudentRuntime). While the APK carries only the packaging placeholder the runtime
 * says NOT_BUNDLED: the app shows "model not ready" and nothing is read or analysed automatically (never a pretend analysis;
 * no fake model exists in release builds: ReleaseFakeDataAuditTest).
 *
 * SINGLE-CLAIM TIER: none (no relay), i.e. AppGraph's NoAnalysisEngine for the legacy caption / video-subtitle experiments
 * and for manual analysis until it moves to the reading flow's analyzer.
 */
internal object FreeTierBinding {
    fun installed(context: Context): Boolean = false
    fun analyzer(context: Context): OnDeviceAnalyzer? = null
    fun tier(context: Context): AnalysisTier = AnalysisTier.NONE
    fun power(context: Context): PowerState? = null

    /** The two-layer runtime on the bundled model files (the same object in the other build type's file). */
    fun studentRuntime(context: Context): StudentRuntime = BundledStudentRuntime.get(context)

    fun readingModelStatus(context: Context): StudentRuntimeStatus = studentRuntime(context).status()

    fun readingModelReady(context: Context): Boolean = readingModelStatus(context).ready

    /** The runtime's analyzer; never a FAKE student in a release build (fail closed). */
    fun readingAnalyzer(context: Context): UnitAnalyzer? = studentRuntime(context).open()?.takeIf { !it.fake }?.analyzer
}
