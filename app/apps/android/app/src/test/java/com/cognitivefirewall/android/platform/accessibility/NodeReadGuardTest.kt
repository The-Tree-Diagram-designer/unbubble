package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.decideForeground
import com.cognitivefirewall.android.core.session.protectionGates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Node reads are impossible unless decideForeground said `scan`" — via the NodeAccess seam. */
class NodeReadGuardTest {
    private class FakeNodes(var rootPackage: String? = SOCIAL) : NodeAccess<String> {
        var rootCalls = 0
        var released = 0
        var onRead: (() -> Unit)? = null

        override fun activeWindowRoot(): String? {
            rootCalls++
            onRead?.invoke()
            return if (rootPackage == null) null else "root-node"
        }

        override fun packageOf(node: String): String? = rootPackage

        override fun release(node: String) {
            released++
        }
    }

    private var snapshot: ProtectionSnapshot = selectiveActive()
    private var windows: List<WindowSample> = listOf(app(SOCIAL))
    private var grants: GrantMap = allowed(SOCIAL)
    private var reads = 0

    private val guard = NodeReadGuard(
        snapshot = { snapshot },
        gates = { protectionGates(snapshot) },
        freshObservation = { ForegroundObservationBuilder.build(null, windows, NOW_ISO) },
        decide = { obs: ForegroundObservation -> decideForeground(obs, grants, emptyList(), NOW_ISO) },
    )

    private fun read(nodes: FakeNodes, pkg: String = SOCIAL) = guard.readIfPermitted(pkg, nodes) { _: String ->
        reads++
        "visible text"
    }

    @Test
    fun scanForTheVerifiedPackageReads() {
        val nodes = FakeNodes()
        val r = read(nodes)
        assertEquals(GuardedRead.Read("visible text"), r)
        assertEquals(1, nodes.rootCalls)
        assertEquals(1, nodes.released)
        assertEquals(1, reads)
    }

    @Test
    fun noReadOutsideAnActiveAccessibilitySession() {
        for (s in listOf(globalInactive(), privateMode(), recordingActive(), reduceAll(selectiveActive(), ProtectionEvent.StopRequested(ActionSource.USER_IN_APP)))) {
            snapshot = s
            val nodes = FakeNodes()
            assertEquals(GuardedRead.Refused(NodeReadRefusal.NOT_ACCESSIBILITY_SESSION), read(nodes))
            assertEquals(0, nodes.rootCalls)
        }
        assertEquals(0, reads)
    }

    @Test
    fun noReadWhenGatesAreClosed() {
        snapshot = reduceAll(selectiveActive(), ProtectionEvent.AutoScanSet(false))
        val paused = reduceAll(selectiveActive(), ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        val locked = reduceAll(selectiveActive(), ProtectionEvent.ScreenChanged(interactive = true, locked = true))
        val nodes = FakeNodes()
        assertEquals(GuardedRead.Refused(NodeReadRefusal.GATES_CLOSED), read(nodes))
        snapshot = paused
        assertEquals(GuardedRead.Refused(NodeReadRefusal.NOT_ACCESSIBILITY_SESSION), read(nodes))
        snapshot = locked
        assertEquals(GuardedRead.Refused(NodeReadRefusal.GATES_CLOSED), read(nodes))
        assertEquals(0, nodes.rootCalls)
    }

    @Test
    fun noReadUnlessDecisionIsScan() {
        val cases = listOf(
            listOf(app(BANK)) to allowed(SOCIAL), // sensitive → block
            listOf(app(NEWS)) to allowed(SOCIAL), // unknown → prompt (a prompt never reads)
            listOf(app(SOCIAL), window(WindowType.INPUT_METHOD)) to allowed(SOCIAL), // keyboard up
            listOf(app(SOCIAL), app(BANK, active = false)) to allowed(SOCIAL), // split with a bank
            emptyList<WindowSample>() to allowed(SOCIAL), // no window info
        )
        for ((w, g) in cases) {
            windows = w
            grants = g
            val nodes = FakeNodes()
            val r = read(nodes)
            assertTrue("$w → $r", r is GuardedRead.Refused)
            assertEquals(0, nodes.rootCalls)
        }
        assertEquals(0, reads)
    }

    @Test
    fun scanForAnotherPackageDoesNotRead() {
        grants = allowed(SOCIAL, NEWS)
        windows = listOf(app(NEWS))
        val nodes = FakeNodes()
        assertEquals(GuardedRead.Refused(NodeReadRefusal.PACKAGE_MISMATCH), read(nodes, pkg = SOCIAL))
        assertEquals(0, nodes.rootCalls)
    }

    @Test
    fun rootOfAnotherPackageIsReleasedUnread() {
        val nodes = FakeNodes(rootPackage = BANK)
        assertEquals(GuardedRead.Refused(NodeReadRefusal.ROOT_PACKAGE_MISMATCH), read(nodes))
        assertEquals(1, nodes.released)
        assertEquals(0, reads)
    }

    @Test
    fun switchingToABankDuringTheReadDiscardsTheResult() {
        val nodes = FakeNodes()
        nodes.onRead = { windows = listOf(app(BANK)) }
        assertEquals(GuardedRead.Refused(NodeReadRefusal.CHANGED_DURING_READ), read(nodes))
    }

    @Test
    fun stopDuringTheReadDiscardsTheResult() {
        val nodes = FakeNodes()
        nodes.onRead = { snapshot = reduceAll(snapshot, ProtectionEvent.StopRequested(ActionSource.NOTIFICATION_ACTION)) }
        assertEquals(GuardedRead.Refused(NodeReadRefusal.CHANGED_DURING_READ), read(nodes))
    }

    @Test
    fun customDecisionSeamIsHonored() {
        val prompt = ForegroundDecision(ForegroundAction.PROMPT, AppGrantStatus.UNKNOWN, ForegroundReason.PROMPT_NEW_APP, SOCIAL)
        val g = NodeReadGuard({ snapshot }, { protectionGates(snapshot) }, { ForegroundObservationBuilder.build(null, windows, NOW_ISO) }, { prompt })
        val nodes = FakeNodes()
        assertEquals(GuardedRead.Refused(NodeReadRefusal.NOT_SCAN), g.readIfPermitted(SOCIAL, nodes) { _: String -> "x" })
        assertEquals(0, nodes.rootCalls)
    }
}
