package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.ContractViolationException
import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_DWELL_MS
import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_VISIBLE_FRACTION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/gating/eligibility.test.ts (no shared vectors exist for eligibility yet). */
class EligibilityTest {
    private fun o(
        at: Long,
        contentKey: String? = "k1",
        visibleFraction: Double = 1.0,
        screenInteractive: Boolean = true,
        screenLocked: Boolean = false,
        foregroundStable: Boolean = true,
        offscreenPreload: Boolean = false,
        secureOrBlackFrame: Boolean = false,
        overlayOrShadeVisible: Boolean = false,
    ) = VisibilityObservation(contentKey, visibleFraction, screenInteractive, screenLocked, foregroundStable, offscreenPreload,
        secureOrBlackFrame, overlayOrShadeVisible, at)

    private fun feed(t: EligibilityTracker, from: Long, to: Long, step: Long, make: (Long) -> VisibilityObservation): List<EligibilityResult> {
        val out = mutableListOf<EligibilityResult>()
        var at = from
        while (at <= to) {
            out += t.observe(make(at))
            at += step
        }
        return out
    }

    private fun tracker(
        minDwellMs: Long = DEFAULT_ELIGIBILITY_CONFIG.minDwellMs,
        requireForegroundStableMs: Long = DEFAULT_ELIGIBILITY_CONFIG.requireForegroundStableMs,
        maxRememberedItems: Int = DEFAULT_ELIGIBILITY_CONFIG.maxRememberedItems,
    ) = EligibilityTracker(
        DEFAULT_ELIGIBILITY_CONFIG.copy(
            minDwellMs = minDwellMs,
            requireForegroundStableMs = requireForegroundStableMs,
            maxRememberedItems = maxRememberedItems,
        ),
    )

    @Test
    fun defaultsToTheContractHeuristics() {
        assertEquals(DEFAULT_MIN_VISIBLE_FRACTION, DEFAULT_ELIGIBILITY_CONFIG.minVisibleFraction, 0.0)
        assertEquals(DEFAULT_MIN_DWELL_MS, DEFAULT_ELIGIBILITY_CONFIG.minDwellMs)
        assertEquals(DEFAULT_ELIGIBILITY_CONFIG, EligibilityTracker().config)
    }

    @Test
    fun rejectsConfigsThatWouldQualifyUnseenContent() {
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(minVisibleFraction = 0.0) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(minVisibleFraction = 1.1) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(minVisibleFraction = Double.NaN) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(minDwellMs = -1) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(maxContentAgeMs = 0) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_ELIGIBILITY_CONFIG.copy(maxRememberedItems = 0) }
    }

    @Test
    fun qualifiesExactlyAtMinDwellOnce() {
        val t = EligibilityTracker()
        val first = t.observe(o(0))
        assertEquals(EligibilityStateKind.PENDING, first.state)
        assertEquals(EligibilityReason.DWELL_PENDING, first.reason)
        assertEquals(1500L, first.nextCheckAt)
        val almost = t.observe(o(1499))
        assertEquals(1499L, almost.dwellMs)
        assertEquals(1500L, almost.nextCheckAt)
        assertEquals(
            EligibilityResult(EligibilityStateKind.QUALIFIED, EligibilityReason.QUALIFIED, "k1", 1500, 1500, 1500, null),
            t.observe(o(1500)),
        )
        assertEquals(EligibilityStateKind.ALREADY_EMITTED, t.observe(o(1600)).state)
    }

    @Test
    fun visibilityThresholdIsInclusive() {
        val at = EligibilityTracker()
        at.observe(o(0, visibleFraction = 0.6))
        assertEquals(EligibilityStateKind.QUALIFIED, at.observe(o(1500, visibleFraction = 0.6)).state)
        val below = EligibilityTracker()
        below.observe(o(0, visibleFraction = 0.5999))
        assertEquals(EligibilityReason.INSUFFICIENT_VISIBILITY, below.observe(o(1500, visibleFraction = 0.5999)).reason)
    }

    @Test
    fun aVisibilityFlickerResetsDwellButTimeToQualifyCountsFromFirstAppearance() {
        val t = EligibilityTracker()
        t.observe(o(0))
        t.observe(o(1000))
        assertEquals(EligibilityReason.INSUFFICIENT_VISIBILITY, t.observe(o(1200, visibleFraction = 0.3)).reason)
        val restarted = t.observe(o(1300))
        assertEquals(0L, restarted.dwellMs)
        assertEquals(2800L, restarted.nextCheckAt)
        assertEquals(EligibilityStateKind.PENDING, t.observe(o(2799)).state)
        val q = t.observe(o(2800))
        assertEquals(EligibilityStateKind.QUALIFIED, q.state)
        assertEquals(1500L, q.dwellMs)
        assertEquals(2800L, q.timeToQualifyMs)
    }

    @Test
    fun rapidScrollingNeverQualifies() {
        val t = EligibilityTracker()
        val results = (0 until 100).map { i -> t.observe(o(i * 200L, contentKey = "post-$i")) }
        assertFalse(results.any { it.state == EligibilityStateKind.QUALIFIED })
        assertTrue(results.all { it.dwellMs == 0L })
    }

    @Test
    fun aContentIdentityChangeResetsDwell() {
        val t = EligibilityTracker()
        t.observe(o(0, contentKey = "k1"))
        assertEquals(0L, t.observe(o(1000, contentKey = "k2")).dwellMs)
        assertEquals(0L, t.observe(o(1600, contentKey = "k1")).dwellMs)
        val q = t.observe(o(3100, contentKey = "k1"))
        assertEquals(EligibilityStateKind.QUALIFIED, q.state)
        assertEquals(1500L, q.timeToQualifyMs)
    }

    @Test
    fun hardGatesNeverQualifyForAnyDwell() {
        val cases: List<Pair<(Long) -> VisibilityObservation, EligibilityReason>> = listOf(
            { at: Long -> o(at, screenInteractive = false) } to EligibilityReason.SCREEN_OFF,
            { at: Long -> o(at, screenLocked = true) } to EligibilityReason.SCREEN_LOCKED,
            { at: Long -> o(at, secureOrBlackFrame = true) } to EligibilityReason.SECURE_OR_BLACK_FRAME,
            { at: Long -> o(at, overlayOrShadeVisible = true) } to EligibilityReason.OVERLAY_OR_SHADE_VISIBLE,
            { at: Long -> o(at, offscreenPreload = true) } to EligibilityReason.OFFSCREEN_PRELOAD,
            { at: Long -> o(at, foregroundStable = false) } to EligibilityReason.FOREGROUND_UNSTABLE,
            { at: Long -> o(at, contentKey = null) } to EligibilityReason.CONTENT_IDENTITY_MISSING,
        )
        for ((make, reason) in cases) {
            val results = feed(EligibilityTracker(), 0, 10_000, 250, make)
            assertTrue(reason.name, results.all { it.state == EligibilityStateKind.INELIGIBLE && it.reason == reason })
        }
    }

    @Test
    fun screenLockResetsForegroundStability() {
        val t = tracker(requireForegroundStableMs = 2000)
        t.observe(o(0))
        t.observe(o(1000, screenLocked = true))
        assertEquals(3100L, t.observe(o(1100)).nextCheckAt)
        val settling = t.observe(o(2600))
        assertEquals(EligibilityReason.FOREGROUND_SETTLING, settling.reason)
        assertEquals(3100L, settling.nextCheckAt)
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(3100)).state)
    }

    @Test
    fun rejectsMalformedObservationsAndClockRegressions() {
        val t = EligibilityTracker()
        t.observe(o(0))
        assertEquals(EligibilityReason.INVALID_OBSERVATION, t.observe(o(500, visibleFraction = Double.NaN)).reason)
        assertEquals(EligibilityReason.INVALID_OBSERVATION, t.observe(o(600, visibleFraction = 1.2)).reason)
        assertEquals(EligibilityReason.INVALID_OBSERVATION, t.observe(o(-1)).reason)
        assertEquals(EligibilityReason.INVALID_OBSERVATION, t.observe(o(700, contentKey = "")).reason)
        assertEquals(0L, t.observe(o(800)).dwellMs)
        assertEquals(EligibilityReason.CLOCK_REGRESSION, t.observe(o(400)).reason)
        assertEquals(0L, t.observe(o(1900)).dwellMs)
        assertEquals(EligibilityStateKind.PENDING, t.observe(o(3399)).state)
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(3400)).state)
    }

    @Test
    fun anObservationGapLongerThanMaxContentAgeBreaksContinuity() {
        val t = EligibilityTracker()
        t.observe(o(0))
        t.observe(o(1000))
        assertEquals(0L, t.observe(o(4001)).dwellMs)
        val q = t.observe(o(5501))
        assertEquals(EligibilityStateKind.QUALIFIED, q.state)
        assertEquals(1500L, q.timeToQualifyMs)
        val exact = EligibilityTracker()
        exact.observe(o(0))
        assertEquals(EligibilityStateKind.QUALIFIED, exact.observe(o(3000)).state)
    }

    @Test
    fun emitsAtMostOncePerStableItemAndReEmitsOnlyAfterBeingGone() {
        val t = EligibilityTracker()
        t.observe(o(0))
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(1500)).state)
        feed(t, 2000, 30_000, 1000) { o(it, contentKey = "k2") }
        assertEquals(EligibilityStateKind.ALREADY_EMITTED, t.observe(o(30_500)).state)
        feed(t, 31_000, 91_000, 1000) { o(it, contentKey = "k3") }
        assertEquals(0L, t.observe(o(91_500)).dwellMs)
        assertEquals(EligibilityStateKind.PENDING, t.observe(o(92_999)).state)
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(93_000)).state)
    }

    @Test
    fun remembersABoundedNumberOfEmittedIdentities() {
        val t = tracker(minDwellMs = 0, requireForegroundStableMs = 0, maxRememberedItems = 3)
        for (i in 0 until 5) assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(i * 100L, contentKey = "k$i")).state)
        assertEquals(listOf("k2", "k3", "k4"), t.state.remembered.map { it.contentKey })
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(600, contentKey = "k0")).state)
        assertEquals(EligibilityStateKind.ALREADY_EMITTED, t.observe(o(700, contentKey = "k3")).state)
    }

    @Test
    fun resetKeepsEmittedMemoryClearForgetsIt() {
        val t = EligibilityTracker()
        t.observe(o(0))
        t.observe(o(1500))
        t.reset()
        assertEquals(EligibilityStateKind.ALREADY_EMITTED, t.observe(o(1600)).state)
        t.clear()
        assertSame(INITIAL_ELIGIBILITY_STATE, t.state)
        assertEquals(EligibilityStateKind.PENDING, t.observe(o(1700)).state)
        assertEquals(EligibilityStateKind.QUALIFIED, t.observe(o(3200)).state)
    }

    @Test
    fun isStillQualifiedOnlyForTheCurrentRecentQualifiedVisibleItem() {
        val t = EligibilityTracker()
        t.observe(o(0))
        assertFalse(t.isStillQualified("k1", 100))
        t.observe(o(1500))
        assertTrue(t.isStillQualified("k1", 1500))
        assertTrue(t.isStillQualified("k1", 4500))
        assertFalse(t.isStillQualified("k1", 4501))
        assertFalse(t.isStillQualified("k1", 1499))
        assertFalse(t.isStillQualified("k2", 1500))
        t.observe(o(1600, visibleFraction = 0.1))
        assertFalse(t.isStillQualified("k1", 1600))
        t.observe(o(1700))
        assertTrue(t.isStillQualified("k1", 1700))
        t.observe(o(1800, contentKey = "k2"))
        assertFalse(t.isStillQualified("k1", 1800))
    }

    @Test
    fun reducerIsDeterministicAndDoesNotMutateItsInput() {
        val s1 = reduceEligibility(INITIAL_ELIGIBILITY_STATE, o(0)).state
        val copy = s1.copy()
        val a = reduceEligibility(s1, o(1500))
        val b = reduceEligibility(s1, o(1500))
        assertEquals(a, b)
        assertEquals(copy, s1)
        assertEquals(EligibilityStateKind.QUALIFIED, a.result.state)
    }
}
