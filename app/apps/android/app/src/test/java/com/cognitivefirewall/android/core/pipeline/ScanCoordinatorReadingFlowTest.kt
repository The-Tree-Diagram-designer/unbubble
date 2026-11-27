package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The coordinator hands the real read path to the reading flow. Accessibility text: gates (1)(2), then EVERY read is
 * read, redacted and passed on (no coordinator dwell, no article requests, no legacy engine call); OCR frames: one OCR run
 * after the coordinator's own dwell, then a dwelled read; captions stay on the legacy path. The flow's authorizer follows the
 * session, the epoch, the grant and the foreground; stop / pause end the flow's session, withdrawn consent clears it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorReadingFlowTest {
    private class RecordingFlow(var ready: Boolean = true) : ReadingFlow {
        val reads = ArrayList<RedactedRead>()
        val dwelled = ArrayList<RedactedRead>()
        val events = ArrayList<ReadingEvent>()
        var cleared = 0
        var lastAuthorizer: ((String) -> Boolean)? = null
        override val available: Boolean get() = ready
        override fun onRead(read: RedactedRead, authorized: (String) -> Boolean) { reads += read; lastAuthorizer = authorized }
        override fun onDwelledRead(read: RedactedRead, authorized: (String) -> Boolean) { dwelled += read; lastAuthorizer = authorized }
        override fun onEvent(event: ReadingEvent, at: Long) { events += event }
        override fun clear() { cleared++ }
    }

    private fun setup(flow: RecordingFlow, allowed: List<String> = listOf(NEWS_APP)): TestPipeline {
        lateinit var p: TestPipeline
        p = makePipeline(selective = true, allowedApps = allowed, authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
            useCurrentForeground = true,
            currentWindow = { ForegroundWindow(windowFor(p.clock, p.currentForeground?.packageName ?: NEWS_APP), 7) },
            readingFlow = flow)
        p.currentForeground = windowFor(p.clock, NEWS_APP)
        return p
    }

    private fun screen(p: TestPipeline, text: String, title: String? = "虚构水车文章", read: () -> TextRead = {
        TextRead.Text(text, ArticleScreen(title, "ScrollView", true, false, false, false, host = "news.example.org"))
    }, screenFlags: ScreenFlags = VISIBLE_SCREEN): AutomaticObservation = AutomaticObservation(
        ObservationKind.ACCESSIBILITY_TEXT, ContentSource.ANDROID_ACCESSIBILITY, NEWS_APP, windowFor(p.clock, NEWS_APP), windowId = 7,
        itemKey = "ti_screen_1", visibleFraction = 1.0, screen = screenFlags,
        text = object : TextSupplier {
            override fun read(): String? = text
            override fun readItem(): TextRead = read()
        }, epoch = p.epoch, at = p.clock.mono,
    )

    private val body = "有人声称水车一定让所有家庭的电费减少九成。联系人电话 $FAKE_PHONE。"

    @Test fun everyTextReadGoesToTheFlowRedactedWithoutTheOldDwellOrEngine() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow)
        assertEquals(AutomaticOutcome.Buffered, p.coordinator.observeAutomatic(screen(p, body)))
        p.clock.advance(800)
        assertEquals(AutomaticOutcome.Buffered, p.coordinator.observeAutomatic(screen(p, body)))
        assertEquals(2, flow.reads.size)
        val r = flow.reads.first().read
        assertEquals(NEWS_APP, r.appId); assertEquals("虚构水车文章", r.title); assertEquals("news.example.org", r.host)
        assertFalse("redacted before the flow", r.visibleText.contains("555"))
        assertTrue(r.container!!.startsWith("w7:"))
        assertTrue("no legacy engine call", p.transport.quick.isEmpty() && p.transport.readingCalls.isEmpty())
        assertEquals(2L, p.telemetry.total("reading_reads"))
    }

    @Test fun theAuthorizerFollowsTheGrantTheForegroundAndTheEpoch() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow)
        p.coordinator.observeAutomatic(screen(p, body))
        val ok = flow.lastAuthorizer!!
        assertTrue(ok(NEWS_APP))
        assertFalse("another app", ok(SOCIAL_APP))
        p.currentForeground = windowFor(p.clock, SOCIAL_APP)
        assertFalse("the app left the foreground", ok(NEWS_APP))
        p.currentForeground = windowFor(p.clock, NEWS_APP)
        assertTrue(ok(NEWS_APP))
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        assertFalse("paused: a new epoch, gates closed", ok(NEWS_APP))
        assertTrue("pause ends the flow's session", flow.events.contains(ReadingEvent.LEAVE))
    }

    @Test fun blockedSensitiveLockedAndCoveredScreensReadNothing() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow)
        assertTrue(p.coordinator.observeAutomatic(screen(p, body, read = { TextRead.Blocked })) is AutomaticOutcome.Dropped)
        assertEquals(ReadingEvent.LEAVE, flow.events.last())
        assertTrue(p.coordinator.observeAutomatic(screen(p, BANK_SCREEN_TEXT)) is AutomaticOutcome.Skipped)
        assertEquals(1L, p.telemetry.total("reading_sensitive_skipped"))
        assertTrue(p.coordinator.observeAutomatic(screen(p, body, screenFlags = VISIBLE_SCREEN.copy(locked = true))) is AutomaticOutcome.Dropped)
        assertTrue(p.coordinator.observeAutomatic(screen(p, body, screenFlags = VISIBLE_SCREEN.copy(overlayOrShadeVisible = true))) is AutomaticOutcome.Dropped)
        assertEquals(ReadingEvent.WINDOW, flow.events.last())
        assertTrue(p.coordinator.observeAutomatic(screen(p, body, read = { TextRead.Stale })) is AutomaticOutcome.Dropped)
        assertTrue(flow.reads.isEmpty())
    }

    @Test fun aNotAllowedAppIsNeverRead() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow, allowed = emptyList())
        var touched = false
        val o = screen(p, body, read = { touched = true; TextRead.Text(body) })
        assertTrue(p.coordinator.observeAutomatic(o) is AutomaticOutcome.Dropped)
        assertFalse(touched); assertTrue(flow.reads.isEmpty())
    }

    @Test fun withoutAModelTheLegacyPathRunsAndTheFlowSeesNothing() = runTest {
        val flow = RecordingFlow(ready = false)
        val p = setup(flow)
        p.coordinator.observeAutomatic(screen(p, body))
        assertTrue(flow.reads.isEmpty())
    }

    @Test fun ocrFramesAreReadOnceAfterTheDwellAndPassedAsDwelled() = runTest {
        val flow = RecordingFlow()
        lateinit var p: TestPipeline
        p = makePipeline(selective = true, allowedApps = listOf(SOCIAL_APP), authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
            currentWindow = { ForegroundWindow(windowFor(p.clock, SOCIAL_APP), 9) }, readingFlow = flow)
        p.ocr.text = "虚构的通知：水车一定让所有家庭的电费减少九成，联系 $FAKE_PHONE。"
        val shot = { p.frame(appIdVerified = SOCIAL_APP, windowInfo = windowFor(p.clock, SOCIAL_APP), windowId = 9) }
        assertTrue(p.coordinator.observeAutomatic(shot()) is AutomaticOutcome.Dropped)
        assertEquals(0, p.ocr.calls)
        p.clock.advance(1_500)
        val second = async { p.coordinator.observeAutomatic(shot()) }
        runCurrent()
        assertEquals(AutomaticOutcome.Buffered, second.await())
        assertEquals(1, p.ocr.calls); assertEquals(1, flow.dwelled.size)
        val r = flow.dwelled.single().read
        assertTrue(r.container!!.startsWith("ocr:")); assertFalse(r.visibleText.contains("555"))
        assertTrue(p.transport.quick.isEmpty())
        // the same region again: already processed, no second OCR run
        p.clock.advance(800)
        p.coordinator.observeAutomatic(shot())
        assertEquals(1, p.ocr.calls)
    }

    @Test fun stopEndsTheSessionAndWithdrawnConsentClearsTheFlow() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow)
        p.coordinator.observeAutomatic(screen(p, body))
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertTrue(flow.events.contains(ReadingEvent.LEAVE)); assertEquals(0, flow.cleared)
        p.harness.dispatch(ProtectionEvent.DisclosureRevoked)
        assertEquals(1, flow.cleared)
    }

    @Test fun readingEventsAndClearReachTheFlow() = runTest {
        val flow = RecordingFlow()
        val p = setup(flow)
        p.coordinator.onReadingEvent(ReadingEvent.SCROLL, 10)
        p.coordinator.onReadingEvent(ReadingEvent.WINDOW, 20)
        p.coordinator.clearReading()
        assertEquals(listOf(ReadingEvent.SCROLL, ReadingEvent.WINDOW), flow.events.take(2))
        assertEquals(1, flow.cleared)
    }
}
