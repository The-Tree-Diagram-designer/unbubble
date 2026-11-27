package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.decideForeground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForegroundRetryTest {
    @Test
    fun aRootThatBecomesAvailableWithoutAnotherEventCanStartReading() {
        val retry = ForegroundRetry()
        fun decision(pkg: String?) = decideForeground(
            ForegroundObservationBuilder.build(null, listOf(app(pkg)), NOW_ISO),
            allowed(SOCIAL), emptyList(), NOW_ISO,
        )
        val missingRoot = decision(null)
        assertEquals(ForegroundAction.BLOCK, missingRoot.action)
        assertEquals(250L, retry.nextDelayMs(missingRoot.reason, ready = true))
        // A timer samples fresh metadata with no event package; the same window now has its root.
        val availableRoot = decision(SOCIAL)
        assertEquals(ForegroundAction.SCAN, availableRoot.action)
        assertNull(retry.nextDelayMs(availableRoot.reason, ready = true))
    }

    @Test
    fun persistentUnknownWindowsExhaustRetriesAndANewWindowEventRestartsTheBudget() {
        val retry = ForegroundRetry()
        var total = 0L
        repeat(6) { total += requireNotNull(retry.nextDelayMs(ForegroundReason.PACKAGE_UNVERIFIED, true)) }
        assertEquals(4_750L, total)
        repeat(10) { assertNull(retry.nextDelayMs(ForegroundReason.PACKAGE_UNVERIFIED, true)) }
        retry.reset()
        assertEquals(0, retry.attempts)
        assertEquals(250L, retry.nextDelayMs(ForegroundReason.PACKAGE_UNVERIFIED, true))
    }

    @Test
    fun closedSessionsAndDefinitiveDecisionsNeverScheduleMetadataRetries() {
        val retry = ForegroundRetry()
        for (reason in ForegroundReason.entries) assertNull(retry.nextDelayMs(reason, ready = false))
        for (reason in listOf(ForegroundReason.APP_DENIED, ForegroundReason.APP_SENSITIVE,
            ForegroundReason.OWN_APP, ForegroundReason.SCAN_ALLOWED, ForegroundReason.WINDOW_INPUT_METHOD)) {
            assertNull(retry.nextDelayMs(reason, ready = true))
        }
        assertNull(retry.nextDelayMs(null, ready = true))
        assertEquals(0, retry.attempts)
    }

    @Test
    fun diagnosticFlagsDistinguishThePreviouslyAmbiguousUnverifiedCases() {
        fun flags(event: String?, windows: List<WindowSample>) = ForegroundObservationBuilder.diagnosticFlags(event, windows)
        assertEquals(0L, flags(null, emptyList()))
        assertEquals(1L, flags(null, listOf(app(SOCIAL, active = false, focused = false))))
        assertEquals(195L, flags(null, listOf(app(null)))) // app + primary + active + focused, no root package
        assertEquals(223L, flags(IME, listOf(app(SOCIAL)))) // mismatch, therefore NOT verified (bit 5 clear)
        assertEquals(231L, flags(null, listOf(app(SOCIAL))))
        assertEquals(239L, flags(SOCIAL, listOf(app(SOCIAL))))
        val system = window(WindowType.SYSTEM, active = true)
        assertEquals(0L, flags(null, listOf(system)))
    }
}
