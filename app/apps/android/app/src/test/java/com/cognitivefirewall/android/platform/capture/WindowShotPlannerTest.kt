package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.platform.accessibility.allAppsActive
import com.cognitivefirewall.android.platform.accessibility.globalInactive
import com.cognitivefirewall.android.platform.accessibility.privateMode
import com.cognitivefirewall.android.platform.accessibility.recordingActive
import com.cognitivefirewall.android.platform.accessibility.reduceAll
import com.cognitivefirewall.android.platform.accessibility.selectiveActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which window, when, and every refusal. Pure; no Android. */
class WindowShotPlannerTest {
    private val pkg = "com.example.video"
    private val appWindow = ShotWindow(7, WindowType.APPLICATION, pkg, IntRect(0, 0, 1080, 2400))
    private val statusBar = ShotWindow(1, WindowType.SYSTEM, null, IntRect(0, 0, 1080, 80))
    private val navBar = ShotWindow(2, WindowType.SYSTEM, null, IntRect(0, 2280, 1080, 2400))
    private val region = IntRect(0, 400, 1080, 1000)
    private val scan = ForegroundDecision(ForegroundAction.SCAN, AppGrantStatus.ALLOWED, ForegroundReason.SCAN_ALLOWED, pkg)

    private fun inputs(
        sdk: Int = 34,
        enabled: Boolean = true,
        snapshot: ProtectionSnapshot = allAppsActive(),
        pipeline: Boolean = true,
        decision: ForegroundDecision = scan,
        windows: List<ShotWindow> = listOf(appWindow, statusBar, navBar),
        target: Int? = 7,
        region: IntRect = this.region,
        dwell: Boolean = true,
        unscannable: UnscannableWindows = UnscannableWindows(),
        limiter: ShotRateLimiter = ShotRateLimiter(),
        now: Long = 10_000,
        displayCrop: Boolean = WindowShotPlanner.DISPLAY_CROP_DEFAULT,
    ) = ShotInputs(sdk, enabled, snapshot, protectionGates(snapshot), pipeline, decision, windows, target, region, dwell, unscannable, limiter, now, allowDisplayCrop = displayCrop)

    private fun refusal(i: ShotInputs) = (WindowShotPlanner.plan(i) as? ShotPlan.Refused)?.why

    @Test
    fun api34TakesOnlyThePermittedWindow() {
        val p = WindowShotPlanner.plan(inputs())
        assertEquals(ShotPlan.Window(7, pkg, appWindow.bounds, region), p)
        // Selective Apps sessions too (with an allowed app).
        assertTrue(WindowShotPlanner.plan(inputs(snapshot = selectiveActive())) is ShotPlan.Window)
    }

    /**
     * Review fix: getWindows() lists only interactive windows, so toasts and non-touchable overlays of other
     * apps cannot be excluded from a display screenshot. The 30-33 path is off by default (fail closed).
     */
    @Test
    fun api30To33DisplayCropIsOffByDefault() {
        assertFalse(WindowShotPlanner.DISPLAY_CROP_DEFAULT)
        for (sdk in 30..33) {
            assertEquals(ShotRefusal.DISPLAY_CROP_DISABLED, refusal(inputs(sdk = sdk)))
            assertEquals(ShotRefusal.DISPLAY_CROP_DISABLED, WindowShotPlanner.preconditionRefusal(sdk, true, allAppsActive(), protectionGates(allAppsActive()), true))
            assertFalse(WindowShotPlanner.supported(sdk))
            assertTrue(WindowShotPlanner.supported(sdk, allowDisplayCrop = true))
        }
        assertTrue(WindowShotPlanner.supported(34))
        assertTrue(WindowShotPlanner.supported(37))
        assertFalse(WindowShotPlanner.supported(29, allowDisplayCrop = true))
        assertTrue(WindowShotPlanner.plan(inputs(sdk = 34)) is ShotPlan.Window)
    }

    @Test
    fun api30To33TakeTheDisplayCroppedAndRefuseAnyOverlap() {
        fun dc(sdk: Int, windows: List<ShotWindow> = listOf(appWindow, statusBar, navBar), region: IntRect = this.region) =
            inputs(sdk = sdk, windows = windows, region = region, displayCrop = true)
        assertEquals(ShotPlan.DisplayCrop(7, pkg, appWindow.bounds, region), WindowShotPlanner.plan(dc(sdk = 30)))
        assertEquals(ShotPlan.DisplayCrop(7, pkg, appWindow.bounds, region), WindowShotPlanner.plan(dc(sdk = 33)))
        val cases = mapOf(
            "keyboard" to ShotWindow(3, WindowType.INPUT_METHOD, null, IntRect(0, 900, 1080, 2400)),
            "overlay" to ShotWindow(4, WindowType.ACCESSIBILITY_OVERLAY, null, IntRect(100, 500, 300, 700)),
            "system dialog" to ShotWindow(5, WindowType.SYSTEM, null, IntRect(0, 300, 1080, 600)),
            "other app" to ShotWindow(6, WindowType.APPLICATION, "com.example.chat", IntRect(540, 0, 1080, 2400)),
            "divider" to ShotWindow(8, WindowType.SPLIT_SCREEN_DIVIDER, null, IntRect(0, 990, 1080, 1010)),
            "same-app dialog" to ShotWindow(9, WindowType.APPLICATION, pkg, IntRect(100, 600, 900, 900)),
            "unknown bounds" to ShotWindow(10, WindowType.SYSTEM, null, WindowShotPlanner.UNKNOWN_BOUNDS),
        )
        for ((name, w) in cases) {
            assertEquals(name, ShotRefusal.OVERLAPPED, refusal(dc(sdk = 31, windows = listOf(appWindow, w))))
            // takeScreenshotOfWindow captures only that window's surface: overlap does not matter on 34+.
            assertTrue(name, WindowShotPlanner.plan(dc(sdk = 34, windows = listOf(appWindow, w))) is ShotPlan.Window)
        }
        // A crop that touches the status bar is refused on 30-33 (the bar would be in the pixels).
        assertEquals(ShotRefusal.OVERLAPPED, refusal(dc(sdk = 32, region = IntRect(0, 0, 1080, 600))))
    }

    @Test
    fun api29HasNoScreenshotsAtAll() {
        assertEquals(ShotRefusal.API_UNSUPPORTED, refusal(inputs(sdk = 29)))
        assertEquals(ShotApi.NONE, ShotApi.of(29))
        assertEquals(ShotApi.DISPLAY_CROP, ShotApi.of(30))
        assertEquals(ShotApi.WINDOW, ShotApi.of(34))
    }

    @Test
    fun nothingIsPlannedOutsideAnActiveAccessibilitySessionOrWhileAnythingIsOff() {
        assertEquals(ShotRefusal.FEATURE_OFF, refusal(inputs(enabled = false)))
        for (s in listOf(globalInactive(), privateMode(), recordingActive(), reduceAll(allAppsActive(), ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP)))) {
            assertEquals(ShotRefusal.NOT_ACCESSIBILITY_SESSION, refusal(inputs(snapshot = s)))
        }
        assertEquals(ShotRefusal.GATES_CLOSED, refusal(inputs(snapshot = reduceAll(allAppsActive(), ProtectionEvent.AutoScanSet(false)))))
        assertEquals(ShotRefusal.GATES_CLOSED, refusal(inputs(snapshot = reduceAll(allAppsActive(), ProtectionEvent.ScreenChanged(interactive = true, locked = true)))))
        // The fail-closed placeholder pipeline never accepts frames: this build plans no screenshot.
        assertEquals(ShotRefusal.PIPELINE_NOT_ACCEPTING, refusal(inputs(pipeline = false)))
    }

    @Test
    fun onlyTheWindowOfTheScannedPackage() {
        assertEquals(ShotRefusal.NOT_SCAN, refusal(inputs(decision = scan.copy(action = ForegroundAction.BLOCK))))
        assertEquals(ShotRefusal.NOT_SCAN, refusal(inputs(decision = scan.copy(action = ForegroundAction.PROMPT))))
        assertEquals(ShotRefusal.NOT_SCAN, refusal(inputs(decision = scan.copy(appId = null))))
        assertEquals(ShotRefusal.NO_TARGET_WINDOW, refusal(inputs(target = 99)))
        assertEquals(ShotRefusal.NO_TARGET_WINDOW, refusal(inputs(target = null)))
        assertEquals(ShotRefusal.WINDOW_PACKAGE_MISMATCH, refusal(inputs(decision = scan.copy(appId = "com.example.other"))))
        assertEquals(ShotRefusal.WINDOW_PACKAGE_MISMATCH, refusal(inputs(target = 1))) // the status bar is not the app
    }

    @Test
    fun secureWindowsStayUnscannableWhileTheyExist() {
        val u = UnscannableWindows()
        ShotErrorPolicy.apply(ShotError.SECURE_WINDOW, 7, pkg, 0, u, ShotRateLimiter())
        assertEquals(ShotRefusal.WINDOW_UNSCANNABLE, refusal(inputs(unscannable = u)))
        u.retainLive(setOf(7, 1, 2))
        assertEquals(ShotRefusal.WINDOW_UNSCANNABLE, refusal(inputs(unscannable = u)))
        u.retainLive(setOf(1, 2)) // the secure window closed: a new window may be scanned again
        assertEquals(0, u.size)
        assertTrue(WindowShotPlanner.plan(inputs(unscannable = u)) is ShotPlan.Window)
    }

    @Test
    fun onlyAfterDwellAndOnlyInsideTheWindow() {
        assertEquals(ShotRefusal.NOT_DWELLED, refusal(inputs(dwell = false)))
        assertEquals(ShotRefusal.REGION_OUTSIDE_WINDOW, refusal(inputs(region = IntRect(2000, 0, 2500, 500))))
        assertEquals(ShotRefusal.REGION_OUTSIDE_WINDOW, refusal(inputs(region = IntRect(0, 400, 40, 440)))) // too small for OCR
        val p = WindowShotPlanner.plan(inputs(region = IntRect(-100, 500, 1200, 900))) as ShotPlan.Window
        assertEquals(IntRect(0, 500, 1080, 900), p.cropInScreen) // clipped to the window
    }

    @Test
    fun atMostOneScreenshotPerSecondWithOsBackoff() {
        val l = ShotRateLimiter()
        assertTrue(l.tryAcquire(10_000))
        assertFalse(l.tryAcquire(10_500))
        assertTrue(l.tryAcquire(11_000))
        assertEquals(ShotRefusal.RATE_LIMITED, refusal(inputs(limiter = l, now = 11_400)))
        // ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT doubles the interval until a success.
        ShotErrorPolicy.apply(ShotError.INTERVAL_TIME_SHORT, 7, pkg, 12_000, UnscannableWindows(), l)
        assertEquals(2_000L, l.currentIntervalMs)
        assertFalse(l.tryAcquire(13_500))
        assertTrue(l.tryAcquire(14_000))
        repeat(10) { l.onIntervalTooShort(20_000) }
        assertEquals(16_000L, l.currentIntervalMs)
        l.onSuccess()
        assertEquals(1_000L, l.currentIntervalMs)
        // A clock regression restarts the interval, never bursts.
        assertFalse(l.tryAcquire(5_000))
        assertFalse(l.tryAcquire(5_500))
        assertTrue(l.tryAcquire(6_000))
        assertThrows(IllegalArgumentException::class.java) { ShotRateLimiter(minIntervalMs = 500) }
    }

    @Test
    fun cropMapsIntoTheBufferIncludingScaling() {
        val window = IntRect(0, 200, 1080, 2200)
        assertEquals(IntRect(0, 200, 1080, 800), WindowShotPlanner.cropInBuffer(IntRect(0, 400, 1080, 1000), window, 1080, 2000))
        // Half-resolution buffer.
        assertEquals(IntRect(0, 100, 540, 400), WindowShotPlanner.cropInBuffer(IntRect(0, 400, 1080, 1000), window, 540, 1000))
        assertNull(WindowShotPlanner.cropInBuffer(IntRect(0, 0, 100, 100), window, 1080, 2000))
        assertNull(WindowShotPlanner.cropInBuffer(IntRect(0, 400, 1080, 1000), window, 0, 0))
        val display = IntRect(0, 0, 1080, 2400)
        assertEquals(IntRect(0, 400, 1080, 1000), WindowShotPlanner.cropInBuffer(IntRect(0, 400, 1080, 1000), display, 1080, 2400))
    }

    @Test
    fun otherErrorsChangeNothing() {
        val u = UnscannableWindows()
        val l = ShotRateLimiter()
        for (e in listOf(ShotError.INVALID_WINDOW, ShotError.INVALID_DISPLAY, ShotError.NO_ACCESSIBILITY_ACCESS, ShotError.INTERNAL, ShotError.OTHER)) {
            ShotErrorPolicy.apply(e, 7, pkg, 0, u, l)
        }
        assertEquals(0, u.size)
        assertEquals(1_000L, l.currentIntervalMs)
    }
}
