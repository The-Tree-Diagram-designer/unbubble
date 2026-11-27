package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureLogicTest {
    private val open = ProtectionGates(isRecording = true, canAutoAnalyze = true, canAutoAlert = true, canManualAnalyze = true)
    private val closed = ProtectionGates(isRecording = true, canAutoAnalyze = false, canAutoAlert = false, canManualAnalyze = true)

    @Test
    fun pixelsAreNeverReadUnlessEveryGatePassesAtThatInstant() {
        val s = FrameSampler()
        assertEquals(FrameDecision.SKIP_SESSION, s.decide(0, open, sessionMatches = false, pipelineWantsFrames = true))
        assertEquals(FrameDecision.SKIP_GATES, s.decide(0, closed, sessionMatches = true, pipelineWantsFrames = true))
        assertEquals(FrameDecision.SKIP_PIPELINE, s.decide(0, open, sessionMatches = true, pipelineWantsFrames = false))
        assertEquals(FrameDecision.READ, s.decide(0, open, sessionMatches = true, pipelineWantsFrames = true))
    }

    /** Recording mode: with the accessibility service connected, frames of a non-permitted app are dropped unread. */
    @Test
    fun recordingFramesNeedTheAccessibilityForegroundDecisionWhenConnected() {
        var asked = 0
        fun fg(v: FrameForeground): () -> FrameForeground = {
            asked++
            v
        }
        val s = FrameSampler()
        assertEquals(FrameDecision.SKIP_FOREGROUND, s.decide(0, open, true, true, fg(FrameForeground.BLOCKED)))
        assertEquals(FrameDecision.READ, s.decide(1_000, open, true, true, fg(FrameForeground.ALLOWED)))
        assertEquals(FrameDecision.READ, s.decide(2_000, open, true, true, fg(FrameForeground.NOT_CONNECTED)))
        assertEquals(FrameDecision.SKIP_FOREGROUND, s.decide(3_000, open, true, true) { throw IllegalStateException("window sampling failed") })
        assertEquals(3, asked)
        // The (getWindows-sampling) probe is consulted only after every cheaper check passed.
        assertEquals(FrameDecision.SKIP_PIPELINE, s.decide(9_000, open, true, false, fg(FrameForeground.ALLOWED)))
        assertEquals(FrameDecision.SKIP_GATES, s.decide(9_000, closed, true, true, fg(FrameForeground.ALLOWED)))
        assertEquals(FrameDecision.SKIP_RATE, s.decide(3_100, open, true, true, fg(FrameForeground.ALLOWED)))
        assertEquals(3, asked)
    }

    @Test
    fun atMostOneFramePerSecond() {
        val s = FrameSampler()
        var reads = 0
        // 60 fps for 5 s.
        for (i in 0 until 300) {
            if (s.decide(i * 1000L / 60, open, sessionMatches = true, pipelineWantsFrames = true) == FrameDecision.READ) reads++
        }
        assertTrue("reads=$reads", reads <= 5)
        assertEquals(5, reads)
        assertThrows(IllegalArgumentException::class.java) { FrameSampler(minIntervalMs = 500) }
    }

    @Test
    fun clockRegressionNeverBursts() {
        val s = FrameSampler()
        assertEquals(FrameDecision.READ, s.decide(10_000, open, true, true))
        assertEquals(FrameDecision.SKIP_RATE, s.decide(5_000, open, true, true))
        assertEquals(FrameDecision.SKIP_RATE, s.decide(5_500, open, true, true))
        assertEquals(FrameDecision.READ, s.decide(6_000, open, true, true))
    }

    @Test
    fun geometryIsReducedAndEven() {
        assertEquals(CaptureGeometry.Size(576, 1280, 299), CaptureGeometry.reduced(1080, 2400, 560))
        assertEquals(CaptureGeometry.Size(720, 1280, 320), CaptureGeometry.reduced(720, 1280, 320))
        val tiny = CaptureGeometry.reduced(0, 0, 0)
        assertTrue(tiny.width >= 2 && tiny.height >= 2 && tiny.densityDpi >= 1)
        val landscape = CaptureGeometry.reduced(2400, 1080, 420)
        assertEquals(1280, landscape.width)
        assertEquals(0, landscape.height % 2)
    }

    @Test
    fun projectionStopCauseCorrelatesWithLock() {
        assertEquals(OsSessionEndCause.SCREEN_LOCKED, ProjectionStopCause.of(keyguardLocked = true, interactive = true))
        assertEquals(OsSessionEndCause.SCREEN_LOCKED, ProjectionStopCause.of(keyguardLocked = false, interactive = false))
        assertEquals(OsSessionEndCause.UNKNOWN, ProjectionStopCause.of(keyguardLocked = false, interactive = true))
    }

    /** Review fix: a recording frame predates the gate; window events arrive late (notificationTimeout). */
    @Test
    fun recordingFramesNeedAQuietWindowSetAndASecondGateAfterTheCopy() {
        assertTrue("no window event since connect", FrameSettle.settled(null, 5_000))
        assertFalse(FrameSettle.settled(10_000, 10_000 + FrameSettle.SETTLE_MS - 1))
        assertTrue(FrameSettle.settled(10_000, 10_000 + FrameSettle.SETTLE_MS))
        assertFalse("clock regression", FrameSettle.settled(10_000, 9_000))
        assertTrue(FrameSettle.confirms(FrameForeground.ALLOWED, FrameForeground.ALLOWED))
        assertFalse(FrameSettle.confirms(FrameForeground.ALLOWED, FrameForeground.BLOCKED))
        assertFalse("the service disconnected while copying", FrameSettle.confirms(FrameForeground.ALLOWED, FrameForeground.NOT_CONNECTED))
        assertFalse(FrameSettle.confirms(FrameForeground.BLOCKED, FrameForeground.ALLOWED))
        assertTrue("disclosed full-display behaviour without the service", FrameSettle.confirms(FrameForeground.NOT_CONNECTED, FrameForeground.NOT_CONNECTED))
        assertFalse(FrameSettle.confirms(FrameForeground.NOT_CONNECTED, FrameForeground.BLOCKED))
    }
}
