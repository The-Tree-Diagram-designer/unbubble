package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation

/**
 * The seam between the guard and the Android node APIs. The ONLY production implementation
 * (AccessibilityNodeAccess.kt) is the only code allowed to call getRootInActiveWindow(); it is handed
 * exclusively to [NodeReadGuard] (enforced by NodeAccessSourceAuditTest).
 */
interface NodeAccess<N> {
    /** Performs the node retrieval (AccessibilityService.getRootInActiveWindow()). */
    fun activeWindowRoot(): N?

    /** Package of a retrieved node (AccessibilityNodeInfo.getPackageName()). */
    fun packageOf(node: N): String?

    /** Release a retrieved node (recycle() below API 33). */
    fun release(node: N)
}

enum class NodeReadRefusal {
    NOT_ACCESSIBILITY_SESSION,
    GATES_CLOSED,
    NO_FRESH_OBSERVATION,
    NOT_SCAN,
    PACKAGE_MISMATCH,
    NO_ROOT,
    ROOT_PACKAGE_MISMATCH,
    CHANGED_DURING_READ,
}

sealed interface GuardedRead<out T> {
    data class Read<T>(val value: T?) : GuardedRead<T>

    data class Refused(val why: NodeReadRefusal) : GuardedRead<Nothing>
}

fun <T> GuardedRead<T>.valueOrNull(): T? = (this as? GuardedRead.Read<T>)?.value

/**
 * Accessibility node content may be read ONLY when, at that very moment,
 * 1. the user chose Global A and an accessibility ("Reading companion") session is ACTIVE (either scope:
 *    Selective Apps or All apps except sensitive; never a MediaProjection recording session),
 * 2. the protection gates allow automatic analysis,
 * 3. the scope-aware foreground decision (decideForegroundInScope) on a FRESH observation (built from
 *    getWindows() now) returns `scan` for exactly [expectedPackage], and
 * 4. the retrieved root belongs to that package.
 * After the read everything is re-checked; if the foreground, the gates or the epoch changed during the
 * read, the result is discarded (never returned). This is the single guarded function for reads of the
 * foreground app's nodes: visible text, and node structure (bounds/class/text length) for window
 * screenshots. Caption windows have their own guard ([CaptionReadGuard]).
 */
class NodeReadGuard(
    private val snapshot: () -> ProtectionSnapshot,
    private val gates: () -> ProtectionGates,
    private val freshObservation: () -> ForegroundObservation?,
    private val decide: (ForegroundObservation) -> ForegroundDecision,
) {
    fun <N, T> readIfPermitted(expectedPackage: String, access: NodeAccess<N>, read: (N) -> T?): GuardedRead<T> {
        val s = snapshot()
        if (s.mode != PrivacyMode.GLOBAL_PROTECTION ||
            s.session.authorization != SessionAuthorization.ANDROID_ACCESSIBILITY ||
            s.session.state != CaptureSessionState.ACTIVE
        ) {
            return GuardedRead.Refused(NodeReadRefusal.NOT_ACCESSIBILITY_SESSION)
        }
        if (!gates().canAutoAnalyze) return GuardedRead.Refused(NodeReadRefusal.GATES_CLOSED)
        val before = freshObservation() ?: return GuardedRead.Refused(NodeReadRefusal.NO_FRESH_OBSERVATION)
        val decision = decide(before)
        if (decision.action != ForegroundAction.SCAN) return GuardedRead.Refused(NodeReadRefusal.NOT_SCAN)
        if (decision.appId != expectedPackage) return GuardedRead.Refused(NodeReadRefusal.PACKAGE_MISMATCH)

        val epoch = s.session.epoch
        val root = access.activeWindowRoot() ?: return GuardedRead.Refused(NodeReadRefusal.NO_ROOT)
        val value: T?
        try {
            if (access.packageOf(root) != expectedPackage) return GuardedRead.Refused(NodeReadRefusal.ROOT_PACKAGE_MISMATCH)
            value = read(root)
        } finally {
            access.release(root)
        }

        // TOCTOU: discard if anything changed while reading (app switch, lock, pause, stop, new epoch).
        val s2 = snapshot()
        val after = freshObservation()
        val stillScan = after != null && decide(after).let { it.action == ForegroundAction.SCAN && it.appId == expectedPackage }
        if (!gates().canAutoAnalyze || s2.session.epoch != epoch || s2.session.state != CaptureSessionState.ACTIVE || !stillScan) {
            return GuardedRead.Refused(NodeReadRefusal.CHANGED_DURING_READ)
        }
        return GuardedRead.Read(value)
    }
}

/** Node access for ONE caption window (by AccessibilityWindowInfo id). Production: AccessibilityNodeAccess.kt. */
interface CaptionNodeAccess<N> {
    /** The root of window [windowId] if it is still listed (content of that window only). */
    fun windowRoot(windowId: Int): N?

    fun packageOf(node: N): String?

    fun release(node: N)
}

/**
 * The live-caption experiment's read path. The caption window's text may be read
 * ONLY when, at that instant, [plan] (a fresh getWindows() sample + LiveCaptionPolicy) still says Read for
 * the same caption window and the same permitted app underneath, and the retrieved root belongs to an
 * active caption source. Everything is re-checked after the read (app switch, lock, pause, new epoch).
 */
class CaptionReadGuard(
    private val snapshot: () -> ProtectionSnapshot,
    private val plan: () -> CaptionPlan,
) {
    fun <N> readIfPermitted(captionWindowId: Int, expectedApp: String, access: CaptionNodeAccess<N>, read: (N) -> String?): String? {
        fun stillPermitted(): Boolean = plan().let { it is CaptionPlan.Read && it.captionWindowId == captionWindowId && it.appId == expectedApp }
        if (!stillPermitted()) return null
        val epoch = snapshot().session.epoch
        val root = access.windowRoot(captionWindowId) ?: return null
        val text: String?
        try {
            if (access.packageOf(root) !in CaptionSources.ACTIVE_PACKAGES) return null
            text = read(root)
        } finally {
            access.release(root)
        }
        if (snapshot().session.epoch != epoch || !stillPermitted()) return null
        return text
    }
}
