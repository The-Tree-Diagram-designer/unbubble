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
import com.cognitivefirewall.android.core.pipeline.FrameHandle
import com.cognitivefirewall.android.core.pipeline.ObservationKind
import com.cognitivefirewall.android.core.pipeline.TextRead
import com.cognitivefirewall.android.core.pipeline.TextSupplier
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.capture.ShotRequest
import com.cognitivefirewall.android.platform.overlay.OverlayPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reading companion's observation source and the overlay placement rules, with fakes (no Android, no device).
 * Nothing is read before Global A + an ACTIVE accessibility session + open gates + an engine + a fresh `scan`.
 */
class ReadingCompanionTest {
    private val pkg = "com.example.video"
    private var snapshot: ProtectionSnapshot = allAppsActive()
    private var shotsOn = true
    private val pipeline = RecordingPipeline(available = true, acceptFrames = true)
    private val bounds = IntRect(0, 0, 1080, 2400)
    private var windows = listOf(WindowSample(WindowType.APPLICATION, true, true, false, pkg, systemBar = false, windowId = 7, bounds = bounds))
    private var nodes = listOf(
        RegionNode(IntRect(0, 0, 1080, 2400), "android.widget.FrameLayout", null, 0, true),
        RegionNode(IntRect(0, 400, 1080, 1000), "android.widget.ImageView", "id/poster", 0, true),
        RegionNode(IntRect(0, 1100, 1080, 1200), "android.widget.TextView", null, 18, true),
    )
    private var webAreas = emptyList<IntRect>()
    private var structureReads = 0
    private var textReads = 0
    private val frames = mutableListOf<ShotRequest>()
    private var mono = 1_000L

    private fun sample() = WindowsSample(ForegroundObservationBuilder.build(null, windows, NOW_ISO), windows, bounds)

    private fun companion(sdk: Int = 34, withFrames: Boolean = true) = ReadingCompanion(
        sdkInt = sdk,
        windowShotsEnabled = { shotsOn },
        snapshot = { snapshot },
        gates = { protectionGates(snapshot) },
        pipeline = pipeline,
        decide = { o: ForegroundObservation -> decideForegroundInScope(captureScopeOf(snapshot) ?: CaptureScope.SELECTIVE_APPS, o, emptyMap(), emptyList(), NOW_ISO) },
        readStructure = { p ->
            structureReads++
            if (p == pkg) StructureRead(nodes, webAreas) else null
        },
        textFor = { TextSupplier { textReads++; "never read by the companion" } },
        keys = ItemKeys { "test-salt" },
        frameFor = if (withFrames) ({ r: ShotRequest -> frames += r; FakeLazyFrame() }) else null,
        monoNowMs = { mono },
    )

    private class FakeLazyFrame : FrameHandle {
        override val frameId: String = "lazy"

        override fun release() = Unit
    }

    @Test
    fun aSparseMediaRegionBecomesAWindowScreenshotItemWithProvenance() {
        val c = companion()
        assertEquals(ReadingStep.OCR_ITEM, c.onSample(sample()))
        val o = pipeline.submitted.single()
        assertEquals(ObservationKind.OCR_FRAME, o.kind)
        assertEquals(ContentSource.ANDROID_OCR, o.source)
        assertEquals(pkg, o.appIdVerified)
        assertEquals(7, o.windowId)
        assertTrue(o.itemKey!!.startsWith("mr_"))
        assertFalse(o.screen.foregroundStable) // first sample of this app
        assertEquals(ShotRequest(pkg, 7, bounds, IntRect(0, 400, 1080, 1000), snapshot.session.epoch), frames.single())
        mono += 1000
        c.onSample(sample())
        assertTrue(pipeline.submitted[1].screen.foregroundStable)
        assertEquals(pipeline.submitted[0].itemKey, pipeline.submitted[1].itemKey) // same region, same identity
        assertEquals(0, textReads)
        assertTrue(c.wantsTicks)
        assertEquals(IntRect(0, 400, 1080, 1000), c.anchorFor(o.itemKey!!)!!.content)
    }

    @Test
    fun textHeavyScreensAndDisabledScreenshotsBecomeTextItemsKeyedByStructure() {
        nodes = nodes + RegionNode(IntRect(0, 1300, 1080, 1500), "android.widget.TextView", null, 200, true)
        val c = companion()
        assertEquals(ReadingStep.TEXT_ITEM, c.onSample(sample()))
        val o = pipeline.submitted.single()
        assertEquals(ObservationKind.ACCESSIBILITY_TEXT, o.kind)
        assertTrue(o.itemKey!!.startsWith("ti_"))
        assertEquals(0, textReads) // the supplier is lazy: only the coordinator invokes it
        // An event burst within 500 ms reads nothing more.
        assertEquals(ReadingStep.THROTTLED, c.onSample(sample()))
        assertEquals(1, structureReads)
        // Scrolling (bounds change) yields a new identity; the same layout keeps it.
        mono += 1000
        c.onSample(sample())
        assertEquals(o.itemKey, pipeline.submitted[1].itemKey)
        nodes = nodes.map { it.copy(bounds = it.bounds.offset(0, -64)) }
        mono += 1000
        c.onSample(sample())
        assertNotEquals(o.itemKey, pipeline.submitted[2].itemKey)

        shotsOn = false
        nodes = nodes.dropLast(1)
        val d = companion()
        assertEquals(ReadingStep.TEXT_ITEM, d.onSample(sample()))
        val e = companion(sdk = 33) // API 30-33: display crop off by policy
        assertEquals(ReadingStep.TEXT_ITEM, e.onSample(sample()))
        assertTrue(frames.isEmpty())
    }

    @Test
    fun aWebImageUnderAStickyNavIsATextItemNotAWindowScreenshot() {
        // The structure read leaves out excluded web regions, so an article image under a sticky nav
        // looks "sparse"; the screenshot (on by default) would have captured the nav with it. Web content never takes
        // the OCR branch in phase 1.
        fun n(l: Int, t: Int, r: Int, b: Int, text: String? = null, role: String? = null, cls: String = "android.view.View", vararg kids: ScreenTextWalkTest.FakeNode) =
            ScreenTextWalkTest.FakeNode(intArrayOf(l, t, r, b), text, role = role, cls = cls, children = kids.toMutableList())
        val nav = n(0, 0, 1080, 130, null, "navigation", "android.view.View", n(0, 0, 540, 130, "Sections, menu and more links", "link"), n(540, 0, 1080, 130, "Subscribe to the daily letter", "link"))
        val main = n(0, 0, 1080, 1460, null, "main", "android.view.View", n(0, 0, 1080, 1400, null, "image", "android.widget.Image"), n(0, 1400, 1080, 1460, "Short caption", "paragraph", "android.widget.TextView"))
        val doc = n(0, 0, 1080, 2400, "Page title", "rootWebArea", "android.webkit.WebView", nav, main)
        val root = n(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout", n(0, 0, 1080, 2400, null, null, "android.webkit.WebView", doc))
        val fake = ScreenTextWalkTest.FakeNodes()
        val read = structureReadOf(ScreenTextWalk.walk(root, fake, ScreenTextWalk.Mode.STRUCTURE), fake, 400)
        nodes = read.nodes
        webAreas = read.webAreas
        assertTrue(nodes.any { it.web })
        assertTrue("the image looks sparse without the nav", SparseRegionFinder.find(nodes, bounds) != null)
        val c = companion()
        assertEquals(ReadingStep.TEXT_ITEM, c.onSample(sample()))
        assertTrue(frames.isEmpty())
        assertEquals(ObservationKind.ACCESSIBILITY_TEXT, pipeline.submitted.single().kind)
    }

    @Test
    fun nothingIsReadWithoutTheGatesOrAScanDecision() {
        val c = companion()
        for (s in listOf(recordingActive(), globalInactive(), privateMode(), reduceAll(allAppsActive(), ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP)))) {
            snapshot = s
            assertEquals(ReadingStep.PRECONDITION, c.onSample(sample()))
            assertFalse(c.wantsTicks)
        }
        snapshot = allAppsActive()
        pipeline.available = false // not enrolled: no engine
        assertEquals(ReadingStep.PRECONDITION, c.onSample(sample()))
        pipeline.available = true
        windows = windows + WindowSample(WindowType.INPUT_METHOD, false, false, false, null, systemBar = false, windowId = 9, bounds = IntRect(0, 1600, 1080, 2400))
        assertEquals(ReadingStep.NOT_SCAN, c.onSample(sample()))
        windows = listOf(WindowSample(WindowType.APPLICATION, true, true, false, BANK, systemBar = false, windowId = 7, bounds = bounds))
        assertEquals(ReadingStep.NOT_SCAN, c.onSample(sample()))
        assertEquals(0, structureReads)
        assertTrue(pipeline.submitted.isEmpty())
        assertNull(c.currentItemKey)
    }

    @Test
    fun noTextAndNoStructureSubmitNothing() {
        nodes = listOf(RegionNode(IntRect(0, 0, 1080, 2400), "android.widget.FrameLayout", null, 0, true))
        assertEquals(ReadingStep.NO_TEXT, companion().onSample(sample()))
        windows = listOf(WindowSample(WindowType.APPLICATION, true, true, false, pkg, systemBar = false, windowId = 7, bounds = null))
        assertEquals(ReadingStep.NO_TARGET_WINDOW, companion().onSample(sample()))
        assertTrue(pipeline.submitted.isEmpty())
    }

    @Test
    fun itemKeysAreSaltedAndNeverText() {
        val a = ItemKeys { "salt-a" }
        val b = ItemKeys { "salt-b" }
        assertNotEquals(a.text(pkg, 7, nodes), b.text(pkg, 7, nodes))
        assertNotEquals(a.text(pkg, 7, nodes), a.text("com.example.other", 7, nodes))
        assertNotEquals(a.caption("app.x", 3), a.caption("app.x", 4))
        assertTrue(a.caption("app.x", 3).startsWith("cs_"))
        assertTrue(Regex("[A-Za-z0-9_-]{8,64}").matches(a.text(pkg, 7, nodes)))
    }

    @Test
    fun overlayChipsSitNextToTheContentAndNeverCoverInputFields() {
        val window = IntRect(0, 0, 1080, 2400)
        val content = IntRect(40, 400, 1040, 1000)
        assertEquals(IntRect(40, 392 - 60, 440, 392), OverlayPlacement.place(ItemAnchor(pkg, 7, content, window, emptyList()), 400, 60))
        // Above is covered by an input field: below.
        val field = IntRect(0, 300, 1080, 395)
        assertEquals(IntRect(40, 1008, 440, 1068), OverlayPlacement.place(ItemAnchor(pkg, 7, content, window, listOf(field)), 400, 60))
        // Content at the very top: inside its top edge, unless that is an input field too.
        val top = IntRect(0, 0, 1080, 2390)
        assertEquals(IntRect(0, 8, 400, 68), OverlayPlacement.place(ItemAnchor(pkg, 7, top, window, emptyList()), 400, 60))
        assertNull(OverlayPlacement.place(ItemAnchor(pkg, 7, top, window, listOf(IntRect(0, 0, 1080, 2400))), 400, 60))
        assertNull(OverlayPlacement.place(ItemAnchor(pkg, 7, content, window, emptyList()), 0, 60))
    }

    @Test
    fun anOverlayChipLabelsOnlyTheItemThatIsOnScreenNow() {
        // The result arrives after the network call; by then the user may have scrolled (new key),
        // opened the keyboard or left the app (no current item). The stored anchor is only valid for the current item.
        assertTrue(OverlayPlacement.labelsCurrentItem("ti_a", "ti_a"))
        assertFalse("scrolled to another item", OverlayPlacement.labelsCurrentItem("ti_a", "ti_b"))
        assertFalse("nothing scannable now (keyboard, other app, pause)", OverlayPlacement.labelsCurrentItem("ti_a", null))

        // The companion's current key goes null as soon as the foreground stops being `scan` (e.g. the IME opened).
        val companion = companion()
        assertEquals(ReadingStep.OCR_ITEM, companion.onSample(sample()))
        val key = companion.currentItemKey!!
        assertTrue(OverlayPlacement.labelsCurrentItem(key, companion.currentItemKey))
        windows = windows + WindowSample(WindowType.INPUT_METHOD, false, false, false, null, systemBar = false, windowId = 9, bounds = IntRect(0, 1600, 1080, 2400))
        mono += 1000
        assertEquals(ReadingStep.NOT_SCAN, companion.onSample(sample()))
        assertFalse(OverlayPlacement.labelsCurrentItem(key, companion.currentItemKey))

        // The Android chip applies this check on the main thread right before adding its window.
        val root = sequenceOf(java.io.File("src/main/java"), java.io.File("app/src/main/java"), java.io.File("apps/android/app/src/main/java")).first { it.isDirectory }
        val chip = java.io.File(root, "com/cognitivefirewall/android/platform/overlay/AccessibilityOverlayChip.kt").readText()
        val show = chip.substringAfter("private fun showNow(").substringBefore("wm.addView(")
        assertTrue(show.contains("OverlayPlacement.labelsCurrentItem(event.anchorItemKey, currentItem())"))
    }

    @Test
    fun ourOwnOverlayChipDoesNotBlockTheAppItLabels() {
        val chip = IntRect(40, 332, 440, 392)
        val own = WindowSample(WindowType.ACCESSIBILITY_OVERLAY, false, false, false, null, systemBar = false, windowId = 11, bounds = chip)
        val foreign = own.copy(windowId = 12, bounds = IntRect(0, 0, 100, 100))
        val all = windows + own + foreign
        assertEquals(windows + foreign, OwnOverlayFilter.exclude(all, chip))
        assertEquals(all, OwnOverlayFilter.exclude(all, null))
    }

    // ------------------------------------------------ OCR scope and stale reads

    private fun fake(l: Int, t: Int, r: Int, b: Int, text: String? = null, role: String? = null, cls: String = "android.view.View", vararg kids: ScreenTextWalkTest.FakeNode) =
        ScreenTextWalkTest.FakeNode(intArrayOf(l, t, r, b), text, offscreen = role != null && (b <= 0 || t >= 2400 || t == b), role = role, cls = cls, children = kids.toMutableList())

    private fun structureOf(root: ScreenTextWalkTest.FakeNode): StructureRead {
        val f = ScreenTextWalkTest.FakeNodes()
        return structureReadOf(ScreenTextWalk.walk(root, f, ScreenTextWalk.Mode.STRUCTURE), f, 400)
    }

    @Test
    fun aNativeImageOverAWebPageWhoseMainIsScrolledOffIsNotAWindowScreenshot() {
        // Main scrolled off, only comments on screen: the scope keeps no web node, so "no web node in the
        // structure" opened the OCR branch again, and a native 600 x 600 image over the WebView would have been captured
        // with the comments under it. The WebView's visible bounds are in the structure now.
        val main = fake(0, 0, 1080, 0, null, "main", "android.view.View", fake(0, 0, 1080, 0, "Story paragraph", "paragraph"))
        val talk = fake(0, 0, 1080, 2400, null, "region", "android.view.View", fake(0, 100, 1080, 700, "First comment text here", "staticText"), fake(0, 1500, 1080, 2300, "Second comment text here", "staticText"))
        val web = fake(0, 0, 1080, 2400, null, null, "android.webkit.WebView", fake(0, 0, 1080, 2400, "Page title", "rootWebArea", "android.webkit.WebView", main, talk))
        val image = fake(240, 800, 840, 1400, null, null, "android.widget.ImageView")
        val label = fake(0, 2300, 1080, 2400, "Native label", null, "android.widget.TextView")
        val read = structureOf(fake(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout", web, image, label))
        assertTrue("no web node kept", read.nodes.none { it.web })
        assertEquals(listOf(IntRect(0, 0, 1080, 2400)), read.webAreas)
        assertTrue("the image alone looks sparse", SparseRegionFinder.find(read.nodes, bounds) != null)
        nodes = read.nodes
        webAreas = read.webAreas
        val step = companion().onSample(sample())
        assertNotEquals(ReadingStep.OCR_ITEM, step)
        assertTrue(frames.isEmpty())
    }

    @Test
    fun aNativeImageNextToAWebViewBannerIsStillAWindowScreenshot() {
        // An earlier screen-wide rule turned OCR off for every native image as soon as any WebView was on
        // screen (an ad banner is a WebView). Only a region over web content is refused now.
        val banner = fake(0, 2250, 1080, 2400, null, null, "android.webkit.WebView", fake(0, 2250, 1080, 2400, "Ad", "rootWebArea", "android.webkit.WebView", fake(0, 2250, 1080, 2400, "Sale today", "staticText")))
        val image = fake(0, 400, 1080, 1000, null, null, "android.widget.ImageView")
        val caption = fake(0, 1100, 1080, 1200, "A short caption here", null, "android.widget.TextView")
        val read = structureOf(fake(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout", image, caption, banner))
        assertTrue("the banner's web nodes are kept", read.nodes.any { it.web })
        nodes = read.nodes
        webAreas = read.webAreas
        assertEquals(ReadingStep.OCR_ITEM, companion().onSample(sample()))
        assertEquals(IntRect(0, 400, 1080, 1000), frames.single().region)
        // The same image overlapping the banner's visible bounds is refused.
        webAreas = listOf(IntRect(0, 900, 1080, 1100))
        frames.clear()
        mono += 1000
        assertNotEquals(ReadingStep.OCR_ITEM, companion().onSample(sample()))
        assertTrue(frames.isEmpty())
    }

    @Test
    fun theTextReadOfAQualifiedItemReadsNothingWhenTheScreenChangedSinceTheSample() {
        // Regression: the supplier was bound to the package only. Item K qualifies on screen A; before the coordinator
        // reads, the same app shows screen B. B's text must not be judged under K (it needs its own dwell).
        fun screen(vararg lines: String) = fake(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout", *lines.mapIndexed { i, t -> fake(0, 200 + i * 300, 1080, 500 + i * 300, t, null, "android.widget.TextView") }.toTypedArray())
        val a = screen("Screen A first line of text", "Screen A second line of text")
        val b = screen("Screen B other words entirely, longer", "Screen B more words here")
        val keys = ItemKeys { "test-salt" }
        val keyA = keys.text(pkg, 7, structureOf(a).nodes)
        val item = TextItemRef(pkg, 7, keyA)
        val fakeA = ScreenTextWalkTest.FakeNodes()
        val readA = readItemText(a, 7, fakeA, item, keys, release = {}, maxChars = 4_000)
        assertEquals("Screen A first line of text\nScreen A second line of text", (readA as TextRead.Text).value)
        val fakeB = ScreenTextWalkTest.FakeNodes()
        assertEquals(TextRead.Stale, readItemText(b, 7, fakeB, item, keys, release = {}, maxChars = 4_000))
        assertEquals("B's text is never read", 0, fakeB.textCalls)
        val fakeW = ScreenTextWalkTest.FakeNodes()
        assertEquals("another window of the app", TextRead.Stale, readItemText(a, 8, fakeW, item, keys, release = {}, maxChars = 4_000))
        assertEquals(0, fakeW.textCalls + fakeW.fetches)
        // Every node either walk fetched is released.
        val released = ArrayList<ScreenTextWalkTest.FakeNode>()
        readItemText(a, 7, ScreenTextWalkTest.FakeNodes(), item, keys, release = { released += it }, maxChars = 4_000)
        assertEquals(4, released.size) // two walks, two text views each
        // The companion hands the supplier exactly the item it submitted.
        val refs = ArrayList<TextItemRef>()
        nodes = structureOf(a).nodes
        webAreas = emptyList()
        val c = ReadingCompanion(
            sdkInt = 34, windowShotsEnabled = { false }, snapshot = { snapshot }, gates = { protectionGates(snapshot) }, pipeline = pipeline,
            decide = { o: ForegroundObservation -> decideForegroundInScope(captureScopeOf(snapshot) ?: CaptureScope.SELECTIVE_APPS, o, emptyMap(), emptyList(), NOW_ISO) },
            readStructure = { StructureRead(nodes) }, textFor = { r -> refs += r; TextSupplier { null } }, keys = keys, frameFor = null, monoNowMs = { mono },
        )
        assertEquals(ReadingStep.TEXT_ITEM, c.onSample(sample()))
        assertEquals(listOf(TextItemRef(pkg, 7, keyA)), refs)
        assertEquals(keyA, pipeline.submitted.single().itemKey)
    }
}
