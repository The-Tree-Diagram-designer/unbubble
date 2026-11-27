package com.cognitivefirewall.android.platform.experiment

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.platform.accessibility.StructureRead
import com.cognitivefirewall.android.platform.accessibility.WindowsSample

/*
 * Debug-only experiment seam of the accessibility service: the main code only adds an observer interface that does
 * nothing by default; the implementation lives in the debug source set.
 *
 * The service asks [ServiceExperimentBinding] (one file per build type with the same name: src/debug and src/release)
 * for an experiment when it connects. The release file always answers null, so a release build runs no experiment and
 * contains none of the debug code (ExperimentGatingTest). Nothing here changes a product decision: an experiment only
 * gets the same guarded reads the product uses, and it may never send anything (no relay, no pipeline access).
 */

/** What the service lends an experiment. Every read is guarded exactly like the product's own reads. */
interface ServiceExperimentHost {
    /** The service, for takeScreenshotOfWindow (API 34+) and a dynamically registered, DUMP-protected receiver. */
    val service: AccessibilityService

    /** A fresh getWindows() sample (metadata only). Any thread. */
    fun sampleWindows(): WindowsSample

    /** The service's scope-aware foreground decision (Selective Apps, sensitivity, IME, overlays). */
    fun decide(observation: ForegroundObservation): ForegroundDecision

    /** The product's guarded structure read (NodeReadGuard: ACTIVE accessibility session, open gates, fresh `scan`). */
    fun readStructure(expectedPackage: String): StructureRead?

    /**
     * The same guarded read (NodeReadGuard: ACTIVE session, open gates, fresh `scan` for [expectedPackage], root of that
     * package, everything re-checked after the read) with the experiment's own bounded walk; null when refused.
     */
    fun <T> readNodes(expectedPackage: String, read: (AccessibilityNodeInfo) -> T?): T?

    /** Global A, an ACTIVE accessibility session and open gates (screen on, unlocked, not paused) right now. */
    fun sessionReady(): Boolean

    /** Counter of window events seen (an app switch, keyboard, dialog or overlay changes it). */
    fun windowGeneration(): Long

    /** Monotonic clock shared by every process on the device (SystemClock.elapsedRealtime). */
    fun elapsedRealtimeMs(): Long
}

/** A running experiment. Every call comes from the service's main thread. */
interface ServiceExperiment {
    /** The protection gates closed (screen off / lock, Pause, Stop): stop at once. */
    fun onGatesClosed() {}

    /** The service disconnects: stop, release everything. */
    fun close()
}
