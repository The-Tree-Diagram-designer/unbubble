package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.app.RecordingPipeline
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.CaptureScope
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.captureScopeOf
import com.cognitivefirewall.android.core.gating.decideForegroundInScope
import com.cognitivefirewall.android.core.pipeline.ObservationKind
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live-caption EXPERIMENT seams and media-region detection. Pure; fakes only. */
class LiveCaptionsTest {
    private val video = "com.example.video"
    private var snapshot: ProtectionSnapshot = allAppsActive()
    private var enabled = true
    private var mono = 50_000L
    private var inCall = false

    private fun appW(pkg: String?, id: Int = 7) =
        WindowSample(WindowType.APPLICATION, true, true, false, pkg, systemBar = false, windowId = id, bounds = IntRect(0, 0, 1080, 2400))

    private fun captionW(pkg: String? = "com.google.android.as", type: WindowType = WindowType.SYSTEM, id: Int = 20) =
        WindowSample(type, false, false, false, null, systemBar = false, windowId = id, bounds = IntRect(0, 1800, 1080, 2000), ownerPackage = pkg)

    private var windows: List<WindowSample> = listOf(appW(video), captionW())

    private fun ws() = WindowsSample(ForegroundObservationBuilder.build(null, windows, NOW_ISO), windows, IntRect(0, 0, 1080, 2400))

    private val decide: (ForegroundObservation) -> com.cognitivefirewall.android.core.gating.ForegroundDecision = { o ->
        decideForegroundInScope(captureScopeOf(snapshot) ?: CaptureScope.SELECTIVE_APPS, o, emptyMap(), emptyList(), NOW_ISO)
    }

    private fun plan(sdk: Int = 33) = LiveCaptionPolicy.plan(enabled, sdk, snapshot, protectionGates(snapshot), null, windows, NOW_ISO, decide, inCall)

    @Test
    fun readsOnlyAnActiveCaptionSourceOverAPermittedApp() {
        val p = plan() as CaptionPlan.Read
        assertEquals(20, p.captionWindowId)
        assertEquals("com.google.android.as", p.captionPackage)
        assertEquals(video, p.appId)
        // The caption window itself would block a normal read (system window over the app); the plan excludes only it.
        assertTrue(ws().observation.otherWindowTypes!!.contains(WindowType.SYSTEM))
        assertTrue(p.underlying.otherWindowTypes.isNullOrEmpty())
    }

    @Test
    fun refusals() {
        enabled = false
        assertEquals(CaptionPlan.Refused(CaptionRefusal.EXPERIMENT_OFF), plan())
        enabled = true
        assertEquals("no window package below API 33", CaptionPlan.Refused(CaptionRefusal.API_UNSUPPORTED), plan(sdk = 32))
        for (s in listOf(globalInactive(), privateMode(), recordingActive(), reduceAll(allAppsActive(), ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP)))) {
            snapshot = s
            assertEquals(CaptionPlan.Refused(CaptionRefusal.NOT_ACCESSIBILITY_SESSION), plan())
        }
        snapshot = reduceAll(allAppsActive(), ProtectionEvent.ScreenChanged(interactive = true, locked = true))
        assertEquals(CaptionPlan.Refused(CaptionRefusal.GATES_CLOSED), plan())
        snapshot = allAppsActive()
        // Inactive candidate (unconfirmed vendor package), unknown window package, keyboard / IME windows are never caption windows.
        windows = listOf(appW(video), captionW(pkg = "com.xiaomi.aiasst.vision"))
        assertEquals(CaptionPlan.Refused(CaptionRefusal.NO_CAPTION_WINDOW), plan())
        windows = listOf(appW(video), captionW(pkg = null))
        assertEquals(CaptionPlan.Refused(CaptionRefusal.NO_CAPTION_WINDOW), plan())
        windows = listOf(appW(video), captionW(type = WindowType.INPUT_METHOD))
        assertEquals(CaptionPlan.Refused(CaptionRefusal.NO_CAPTION_WINDOW), plan())
        // The app underneath must be permitted: a bank under the captions, or a keyboard as well, blocks.
        windows = listOf(appW(BANK), captionW())
        assertEquals(CaptionPlan.Refused(CaptionRefusal.UNDERLYING_NOT_SCAN), plan())
        windows = listOf(appW(video), captionW(), WindowSample(WindowType.INPUT_METHOD, false, false, false, null, false, 30))
        assertEquals(CaptionPlan.Refused(CaptionRefusal.UNDERLYING_NOT_SCAN), plan())
        // Selective Apps: an app the user did not allow is not read either.
        snapshot = selectiveActive()
        windows = listOf(appW(video), captionW())
        assertEquals(CaptionPlan.Refused(CaptionRefusal.UNDERLYING_NOT_SCAN), plan())
    }

    @Test
    fun theCoordinatorFeedsALazyCaptionFragmentAndThePlaceholderNeverReadsIt() {
        val pipeline = RecordingPipeline()
        var reads = 0
        val c = LiveCaptionCoordinator(33, { enabled }, { snapshot }, { protectionGates(snapshot) }, pipeline, decide, { _, _ ->
            reads++
            "caption text"
        }, { mono }, { inCall })
        c.onSample(ws(), null)
        val obs = pipeline.submitted.single()
        assertEquals(ObservationKind.CAPTION_FRAGMENT, obs.kind)
        assertEquals(ContentSource.ANDROID_ACCESSIBILITY, obs.source)
        assertEquals(video, obs.appIdVerified)
        assertEquals("the fail-closed placeholder never invokes the supplier", 0, reads)
        assertFalse("no ticks while the pipeline cannot analyze", c.wantsTicks)
        // At most one submission per second.
        mono += 400
        c.onSample(ws(), null)
        assertEquals(1, pipeline.submitted.size)
        mono += 700
        c.onSample(ws(), null)
        assertEquals(2, pipeline.submitted.size)
        // If the pipeline does invoke it, the read goes through the supplier (the guard re-checks in production).
        assertEquals("caption text", obs.text!!.read())
        assertEquals(1, reads)
    }

    @Test
    fun theCaptionGuardReadsOnlyWhileTheSamePlanHoldsAndDiscardsChanges() {
        class FakeCaption(var pkg: String? = "com.google.android.as") : CaptionNodeAccess<String> {
            var roots = 0
            var released = 0
            var onRead: (() -> Unit)? = null

            override fun windowRoot(windowId: Int): String? {
                roots++
                return if (windowId == 20) "root" else null
            }

            override fun packageOf(node: String): String? = pkg

            override fun release(node: String) {
                released++
            }
        }
        val guard = CaptionReadGuard({ snapshot }) { plan() }
        val access = FakeCaption()
        assertEquals("text", guard.readIfPermitted(20, video, access) { "text" })
        assertEquals(1, access.released)
        // Wrong app expected / another window / root owned by another package: nothing returned.
        assertNull(guard.readIfPermitted(20, "com.example.other", access) { "text" })
        assertNull(guard.readIfPermitted(21, video, access) { "text" })
        access.pkg = "com.example.overlay"
        assertNull(guard.readIfPermitted(20, video, access) { "text" })
        access.pkg = "com.google.android.as"
        // The user switched to a bank while reading: discarded.
        assertNull(guard.readIfPermitted(20, video, access) { windows = listOf(appW(BANK), captionW()); "text" })
        windows = listOf(appW(video), captionW())
        // Paused while reading: discarded.
        assertNull(guard.readIfPermitted(20, video, access) { snapshot = reduceAll(snapshot, ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP)); "text" })
        // Nothing at all while the plan is refused.
        val rootsBefore = access.roots
        assertNull(guard.readIfPermitted(20, video, access) { "text" })
        assertEquals(rootsBefore, access.roots)
        assertEquals(access.roots, access.released)
    }

    /** Review fix (Play policy: no call audio): Live Caption also captions calls, over any app. */
    @Test
    fun nothingIsReadDuringAPhoneOrVoipCallOrWhenTheAudioModeIsUnknown() {
        inCall = true
        assertEquals(CaptionPlan.Refused(CaptionRefusal.IN_CALL), plan())
        val pipeline = RecordingPipeline()
        val c = LiveCaptionCoordinator(33, { enabled }, { snapshot }, { protectionGates(snapshot) }, pipeline, decide, { _, _ -> "x" }, { mono }, { inCall })
        assertEquals(CaptionPlan.Refused(CaptionRefusal.IN_CALL), c.onSample(ws(), null))
        assertTrue(pipeline.submitted.isEmpty())
        // The guard re-plans before and after reading, so a call starting mid-read discards the text.
        inCall = false
        val guard = CaptionReadGuard({ snapshot }) { plan() }
        val access = object : CaptionNodeAccess<String> {
            override fun windowRoot(windowId: Int): String? = "root"

            override fun packageOf(node: String): String? = "com.google.android.as"

            override fun release(node: String) = Unit
        }
        assertNull(guard.readIfPermitted(20, video, access) { inCall = true; "call words" })
        // A failing audio-mode probe counts as a call.
        val failing = LiveCaptionCoordinator(33, { enabled }, { snapshot }, { protectionGates(snapshot) }, pipeline, decide, { _, _ -> "x" }, { mono }, { throw IllegalStateException("no audio service") })
        assertEquals(CaptionPlan.Refused(CaptionRefusal.IN_CALL), failing.onSample(ws(), null))
        // AudioManager modes: only MODE_NORMAL is "no call".
        assertFalse(CallModes.inCall(0))
        for (mode in listOf(-2, -1, 1, 2, 3, 4, 5, 6, 7)) assertTrue("mode $mode", CallModes.inCall(mode))
    }

    @Test
    fun captionSourcesAreHonestAboutEvidence() {
        assertEquals(setOf("com.google.android.as"), CaptionSources.ACTIVE_PACKAGES)
        assertTrue(CaptionSources.ALL.all { it.evidence.isNotBlank() })
        assertTrue(CaptionSources.ALL.single { it.packageName == "com.xiaomi.aiasst.vision" }.let { !it.active })
        assertFalse(CaptionSupport.supported(32))
        assertTrue(CaptionSupport.supported(33))
    }

    @Test
    fun sparseRegionFinderPicksTheLargestQuietMediaNode() {
        val window = IntRect(0, 0, 1080, 2400)
        val img = RegionNode(IntRect(0, 300, 1080, 900), "android.widget.ImageView", "id/a", 0, true)
        val video = RegionNode(IntRect(0, 1000, 1080, 1800), "android.view.TextureView", "id/b", 0, true)
        val caption = RegionNode(IntRect(40, 1700, 1040, 1780), "android.widget.TextView", null, 12, true)
        val r = SparseRegionFinder.find(listOf(img, video, caption), window)!!
        assertEquals(video.bounds, r.bounds)
        assertEquals(12, r.textChars)
        // Text-heavy media (e.g. an article card rendered over an image) is not "sparse".
        val dense = RegionNode(IntRect(40, 1100, 1040, 1700), "android.widget.TextView", null, 300, true)
        assertEquals(img.bounds, SparseRegionFinder.find(listOf(img, video, dense), window)!!.bounds)
        // Invisible, tiny, non-media and off-window nodes never qualify.
        assertNull(SparseRegionFinder.find(listOf(img.copy(visibleToUser = false)), window))
        assertNull(SparseRegionFinder.find(listOf(RegionNode(IntRect(0, 0, 100, 100), "android.widget.ImageView", null, 0, true)), window))
        assertNull(SparseRegionFinder.find(listOf(RegionNode(IntRect(0, 0, 1080, 1200), "android.widget.LinearLayout", null, 0, true)), window))
        assertNull(SparseRegionFinder.find(listOf(img.copy(bounds = IntRect(2000, 0, 3000, 900))), window))
        // Partly scrolled out: the visible fraction is reported.
        val partly = SparseRegionFinder.find(listOf(img.copy(bounds = IntRect(0, 2000, 1080, 2800))), window)!!
        assertEquals(0.5, partly.visibleFraction, 1e-9)
        assertTrue("toString never prints view ids", !r.toString().contains("id/b") && !img.toString().contains("id/a"))
    }
}
