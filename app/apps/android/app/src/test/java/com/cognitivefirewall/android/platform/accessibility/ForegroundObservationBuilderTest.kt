package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.decideForeground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundObservationBuilderTest {
    private val statusBar = window(WindowType.SYSTEM, systemBar = true)
    private val navBar = window(WindowType.SYSTEM, systemBar = true)

    private fun decide(windows: List<WindowSample>, eventPackage: String? = null, grants: GrantMap = allowed(SOCIAL)) =
        decideForeground(ForegroundObservationBuilder.build(eventPackage, windows, NOW_ISO), grants, emptyList(), NOW_ISO)

    @Test
    fun singleAllowedAppWindowWithBarsIsScannable() {
        val obs = ForegroundObservationBuilder.build(SOCIAL, listOf(statusBar, app(SOCIAL), navBar), NOW_ISO) { "Social" }
        assertTrue(obs.verified)
        assertEquals(SOCIAL, obs.packageName)
        assertEquals(WindowType.APPLICATION, obs.windowType)
        assertFalse(obs.multiWindow)
        assertEquals(emptyList<String>(), obs.otherVisiblePackages)
        assertEquals(emptyList<WindowType>(), obs.otherWindowTypes)
        assertEquals("Social", obs.appLabel)
        assertEquals(ForegroundAction.SCAN, decide(listOf(statusBar, app(SOCIAL), navBar), SOCIAL).action)
    }

    @Test
    fun keyboardUpBlocks() {
        val d = decide(listOf(app(SOCIAL), window(WindowType.INPUT_METHOD)))
        assertEquals(ForegroundAction.BLOCK, d.action)
        assertEquals(ForegroundReason.WINDOW_INPUT_METHOD, d.reason)
    }

    @Test
    fun mismatchedEventPackageIsUnverified() {
        val obs = ForegroundObservationBuilder.build(IME, listOf(app(SOCIAL)), NOW_ISO)
        assertFalse(obs.verified)
        assertNull(obs.appLabel)
        assertEquals(ForegroundReason.PACKAGE_UNVERIFIED, decide(listOf(app(SOCIAL)), IME).reason)
    }

    @Test
    fun noApplicationWindowIsUnverified() {
        val obs = ForegroundObservationBuilder.build(null, listOf(window(WindowType.SYSTEM, active = true)), NOW_ISO)
        assertFalse(obs.verified)
        assertNull(obs.packageName)
        assertEquals(WindowType.SYSTEM, obs.windowType)
        assertEquals(ForegroundAction.BLOCK, decideForeground(obs, allowed(SOCIAL), emptyList(), NOW_ISO).action)
    }

    @Test
    fun unknownRootPackageIsUnverified() {
        assertEquals(ForegroundReason.PACKAGE_UNVERIFIED, decide(listOf(app(null))).reason)
    }

    @Test
    fun splitScreenWithBankBlocks() {
        val windows = listOf(app(SOCIAL), app(BANK, active = false), window(WindowType.SPLIT_SCREEN_DIVIDER))
        val obs = ForegroundObservationBuilder.build(null, windows, NOW_ISO)
        assertTrue(obs.multiWindow)
        assertEquals(listOf(BANK), obs.otherVisiblePackages)
        val d = decide(windows)
        assertEquals(ForegroundAction.BLOCK, d.action)
        assertEquals(ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, d.reason)
    }

    @Test
    fun splitScreenWithTwoAllowedAppsScans() {
        val windows = listOf(app(SOCIAL), app(NEWS, active = false), window(WindowType.SPLIT_SCREEN_DIVIDER))
        assertEquals(ForegroundAction.SCAN, decide(windows, grants = allowed(SOCIAL, NEWS)).action)
    }

    @Test
    fun otherWindowWithUnknownPackageCanNeverBeAllowed() {
        val windows = listOf(app(SOCIAL), app(null, active = false))
        val obs = ForegroundObservationBuilder.build(null, windows, NOW_ISO)
        assertEquals(listOf(ForegroundObservationBuilder.UNIDENTIFIED_WINDOW_PACKAGE), obs.otherVisiblePackages)
        assertEquals(ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, decide(windows).reason)
    }

    @Test
    fun pictureInPictureOfSameAppIsTreatedAsUnverifiedMultiWindow() {
        val d = decide(listOf(app(SOCIAL), app(SOCIAL, active = false, pip = true)))
        assertEquals(ForegroundReason.MULTI_WINDOW_UNVERIFIED, d.reason)
    }

    @Test
    fun overlaysAndHeadsUpBlock() {
        assertEquals(ForegroundReason.WINDOW_ACCESSIBILITY_OVERLAY, decide(listOf(app(SOCIAL), window(WindowType.ACCESSIBILITY_OVERLAY))).reason)
        assertEquals(ForegroundReason.WINDOW_SYSTEM, decide(listOf(app(SOCIAL), window(WindowType.SYSTEM, systemBar = false))).reason)
        assertEquals(ForegroundReason.WINDOW_UNKNOWN, decide(listOf(app(SOCIAL), window(WindowType.UNKNOWN))).reason)
    }

    @Test
    fun focusedWindowIsUsedWhenNoneIsActive() {
        val obs = ForegroundObservationBuilder.build(null, listOf(app(SOCIAL, active = false, focused = true)), NOW_ISO)
        assertTrue(obs.verified)
        assertEquals(SOCIAL, obs.packageName)
    }

    @Test
    fun systemBarHeuristic() {
        val density = 2.75f // 1080x2400 class device
        // Status bar: 24dp tall, full width, at the top.
        assertTrue(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 0, 0, 1080, 66, 1080, 2400, density))
        // Gesture nav bar at the bottom.
        assertTrue(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 0, 2340, 1080, 2400, 1080, 2400, density))
        // Landscape side nav bar.
        assertTrue(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 2280, 0, 2400, 1080, 2400, 1080, density))
        // Heads-up notification: ~100dp tall, inset — counts as a covering window.
        assertFalse(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 24, 66, 1056, 341, 1080, 2400, density))
        // Expanded shade / full-screen system window.
        assertFalse(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 0, 0, 1080, 2400, 1080, 2400, density))
        // Thin but floating in the middle: not a bar.
        assertFalse(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 0, 1200, 1080, 1260, 1080, 2400, density))
        // Never applies to non-system windows (an IME strip is still an IME).
        assertFalse(SystemBarHeuristic.isSystemBar(WindowType.INPUT_METHOD, 0, 2340, 1080, 2400, 1080, 2400, density))
        // Zero-area windows cover nothing.
        assertTrue(SystemBarHeuristic.isSystemBar(WindowType.SYSTEM, 0, 0, 0, 0, 1080, 2400, density))
    }
}
