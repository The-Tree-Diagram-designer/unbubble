package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorVideoTest {
    @Test fun disablingAnIdleIncompleteStreamReleasesItAndAllowsFreshVideo() = runTest {
        lateinit var p: TestPipeline
        p = makePipeline(selective = true, allowedApps = listOf(NEWS_APP),
            authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
            currentWindow = { ForegroundWindow(windowFor(p.clock, NEWS_APP), 7) })
        p.coordinator.attachReadingScope(backgroundScope)
        p.transport.readingReply = { r, kind -> responseFor(r,
            if (kind == ReadingRequestKind.SCAM) lowRisk() else nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "not_yet") }
        var done = 0
        p.coordinator.observeVideoSubtitle(VideoSubtitleInput("old", NEWS_APP, 7, p.epoch, ContentSource.ANDROID_OCR,
            SCAM_TEXT, "", 1.0, false, p.clock.mono, { true })) { done++ }
        runCurrent()
        assertEquals(0, done)
        p.coordinator.stopVideoSubtitles()
        assertEquals(1, done)
        p.transport.readingReply = { r, kind -> responseFor(r,
            if (kind == ReadingRequestKind.SCAM) lowRisk() else nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "shown") }
        p.coordinator.observeVideoSubtitle(VideoSubtitleInput("new", NEWS_APP, 7, p.epoch, ContentSource.ANDROID_OCR,
            SCAM_TEXT, "", 1.0, true, p.clock.mono, { true })) {}
        runCurrent()
        assertEquals(1, p.transport.readingCalls.count { it.first == ReadingRequestKind.SCORE })
    }

    @Test fun shownJudgesImmediatelyQuietlyWithSeparateRedactedBackground() = runTest {
        lateinit var p: TestPipeline
        p = makePipeline(selective = true, allowedApps = listOf(NEWS_APP),
            authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
            currentWindow = { ForegroundWindow(windowFor(p.clock, NEWS_APP), 7) })
        p.coordinator.attachReadingScope(backgroundScope)
        p.transport.readingReply = { request, kind -> responseFor(request,
            if (kind == ReadingRequestKind.SCAM) lowRisk() else nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "shown") }
        var consumed = 0
        var done = 0
        p.coordinator.observeVideoSubtitle(VideoSubtitleInput("video:0", NEWS_APP, 7, p.epoch,
            ContentSource.ANDROID_OCR, "作者支持水车一定让所有家庭电费减少九成的结论，因为一个摊位就是证据。",
            "标题：虚构水车；联系 212-555-0143", 1.0, false, p.clock.mono, { true }, { consumed++ })) { done++ }
        runCurrent()
        val score = p.transport.readingCalls.single { it.first == ReadingRequestKind.SCORE }.second.request
        assertFalse(score.envelope.text.contains("标题"))
        assertFalse(score.envelope.background!!.contains("212-555-0143"))
        assertTrue(score.envelope.background!!.contains("虚构水车"))
        assertEquals(1, consumed)
        assertEquals(1, done)
        assertEquals(1, p.nudgeSink.nudges.size)
        assertTrue(p.nudgeSink.nudges.all { it.silent })
        assertTrue(p.transport.quick.isEmpty())
        val beforeReplay = p.transport.readingCalls.size
        p.coordinator.observeVideoSubtitle(VideoSubtitleInput("another-session:0", NEWS_APP, 7, p.epoch,
            ContentSource.ANDROID_OCR, score.envelope.text, score.envelope.background!!, 1.0, true,
            p.clock.mono, { true })) {}
        runCurrent()
        assertEquals("a repeated segment reuses its local result without external requests", beforeReplay, p.transport.readingCalls.size)
    }

    @Test fun lateReplyAfterFeatureOffOrSensitivePageNeverScoresOrPresents() = runTest {
        lateinit var p: TestPipeline
        p = makePipeline(selective = true, allowedApps = listOf(NEWS_APP),
            authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
            currentWindow = { ForegroundWindow(windowFor(p.clock, NEWS_APP), 7) })
        p.coordinator.attachReadingScope(backgroundScope)
        var permitted = true
        p.coordinator.observeVideoSubtitle(VideoSubtitleInput("video:0", NEWS_APP, 7, p.epoch,
            ContentSource.ANDROID_OCR, SCAM_TEXT, "", 1.0, true, p.clock.mono, { permitted })) {}
        runCurrent()
        permitted = false
        p.transport.readingCalls.toList().forEach { (_, call) ->
            call.reply.complete(responseFor(call.request, nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "shown"))
        }
        runCurrent()
        assertFalse(p.transport.readingCalls.any { it.first == ReadingRequestKind.SCORE })
        assertTrue(p.nudgeSink.nudges.isEmpty())
        assertTrue(p.notifier.alerts.isEmpty())
    }
}
