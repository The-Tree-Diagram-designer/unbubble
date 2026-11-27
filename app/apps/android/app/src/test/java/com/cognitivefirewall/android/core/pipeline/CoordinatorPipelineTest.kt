package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.app.PipelineHolder
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The thread-confining platform host over the coordinator and the fail-closed holder (fakes only). */
@OptIn(ExperimentalCoroutinesApi::class)
class CoordinatorPipelineTest {
    @Test
    fun observationsAreProcessedOnThePipelineDispatcherOnlyWithAnEngine() = runTest {
        val p = makePipeline()
        val outcomes = mutableListOf<AutomaticOutcome>()
        val host = CoordinatorPipeline(p.coordinator, StandardTestDispatcher(testScheduler), transportAvailable = { p.transport.available }, onOutcome = { outcomes += it })
        p.transport.isAvailable = false
        val frame = FakeFrame()
        host.submitAutomatic(p.frame(frame = frame))
        assertEquals(1, frame.released) // no engine: released unread, never processed
        assertFalse(host.automaticAnalysisAvailable)
        assertFalse(host.wantsFrames())

        p.transport.isAvailable = true
        assertTrue(host.wantsFrames())
        host.submitAutomatic(p.text())
        assertTrue(outcomes.isEmpty()) // asynchronous
        runCurrent()
        assertEquals(AutomaticDropReason.NOT_ELIGIBLE, (outcomes.single() as AutomaticOutcome.Dropped).reason)
    }

    @Test
    fun effectsAreForwardedAndTheLocalLatchClosesFrames() = runTest {
        val p = makePipeline()
        val host = CoordinatorPipeline(p.coordinator, StandardTestDispatcher(testScheduler), transportAvailable = { true })
        assertTrue(host.wantsFrames())
        host.applyEffect(ProtectionEffect.SuspendAnalysis)
        runCurrent()
        assertFalse(host.wantsFrames())
        host.applyEffect(ProtectionEffect.ResumeAnalysis)
        runCurrent()
        assertTrue(host.wantsFrames())
        assertTrue(host.counters().getValue("effects_applied") >= 2)
    }

    @Test
    fun atMostTwoFrameObservationsWaitAndTheRestAreReleasedUnread() = runTest {
        val p = makePipeline()
        val host = CoordinatorPipeline(p.coordinator, StandardTestDispatcher(testScheduler), transportAvailable = { true })
        val frames = List(4) { FakeFrame("f$it") }
        frames.forEach { host.submitAutomatic(p.frame(frame = it)) }
        assertEquals(listOf(0, 0, 1, 1), frames.map { it.released })
        runCurrent()
        assertEquals(listOf(1, 1, 1, 1), frames.map { it.released })
    }

    @Test
    fun captionTicksFinalizeLinesOnTheHost() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(budget = null))
        p.transport.autoRisk = lowRisk(30)
        val outcomes = mutableListOf<AutomaticOutcome>()
        val host = CoordinatorPipeline(p.coordinator, StandardTestDispatcher(testScheduler), transportAvailable = { true }, onOutcome = { outcomes += it })
        fun caption(t: String) = p.text(rawText = t, kind = ObservationKind.CAPTION_FRAGMENT, itemKey = "surface")
        host.submitAutomatic(caption("Send the deposit to this account"))
        runCurrent()
        p.clock.advance(1500)
        host.submitAutomatic(caption("Send the deposit to this account right away"))
        runCurrent()
        p.clock.advance(2600)
        advanceTimeBy(1_100)
        runCurrent()
        assertTrue(outcomes.any { it is AutomaticOutcome.Completed })
        assertEquals(1, p.transport.quick.size)
    }

    @Test
    fun theHolderIsFailClosedUntilInstalledAndManualWaitsForIt() = runTest {
        val holder = PipelineHolder()
        val p = makePipeline()
        val frame = FakeFrame()
        holder.submitAutomatic(p.frame(frame = frame))
        assertEquals(1, frame.released)
        assertFalse(holder.automaticAnalysisAvailable)
        assertFalse(holder.wantsFrames())
        holder.applyEffect(ProtectionEffect.StopOsCapture) // no-op, never throws
        assertTrue(holder.counters().isEmpty())
        p.transport.autoRisk = scamRisk()
        val host = CoordinatorPipeline(p.coordinator, StandardTestDispatcher(testScheduler), transportAvailable = { true })
        holder.install(host)
        assertTrue(holder.automaticAnalysisAvailable)
        val result = holder.analyzeManual(ManualAnalysisInput(SCAM_TEXT, null, null, ContentSource.MANUAL_PASTE))
        assertEquals(ManualStatus.COMPLETED, result.status)
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        holder.deleteDigest()
        runCurrent()
        assertEquals(0, holder.digest!!.size)
    }
}
