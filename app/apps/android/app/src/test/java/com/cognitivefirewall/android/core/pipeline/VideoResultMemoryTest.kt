package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.*
import com.cognitivefirewall.android.data.VideoResultCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoResultMemoryTest {
    @Test fun storageCanonicalizesTextAndDropsFreeFormProbabilityKeys() {
        val canary = "canary_captured_subtitle_七九甲"
        val risk = nudgeV2Risk(100).let { it.copy(reasons = it.reasonCodes.map { canary },
            selfQuestions = it.signals.map { canary }, levelProbabilities = mapOf(canary to 1.0)) }
        val encoded = VideoResultCodec.encode(listOf(VideoResultEntry("A".repeat(32), 1000, risk)), 1000)
        assertFalse(encoded.contains(canary))
        val restored = VideoResultCodec.decode(encoded, 1000).single()
        assertEquals(risk.evidenceGapScore, restored.risk.evidenceGapScore)
        assertNull(restored.risk.levelProbabilities)
        assertTrue(restored.risk.validate().isEmpty())
    }

    @Test fun corruptExpiredFutureAndNonFingerprintEntriesCannotRestore() {
        assertTrue(VideoResultCodec.decode("not json", 1000).isEmpty())
        val entry = VideoResultEntry("A".repeat(32), 1000, nudgeV2Risk(100))
        val encoded = VideoResultCodec.encode(listOf(entry), 1000)
        assertTrue(VideoResultCodec.decode(encoded, 1000 + VideoResultCodec.TTL_MS + 1).isEmpty())
        assertTrue(VideoResultCodec.decode(encoded, 999).isEmpty())
        assertEquals("[]", VideoResultCodec.encode(listOf(entry.copy(key = "subtitle source text")), 1000))
    }

    private class SavedMemory(var bytes: String = "[]", var savedAt: Long = 0) : VideoResultMemory {
        override fun snapshot() = VideoResultCodec.decode(bytes, savedAt)
        override fun save(entries: List<VideoResultEntry>) {
            savedAt = entries.maxOfOrNull { it.at } ?: savedAt
            bytes = VideoResultCodec.encode(entries, savedAt)
        }
    }

    @Test fun aNewCoordinatorRestoresResultWithoutResendingAndDeleteClearsIt() = runTest {
        fun create(memory: SavedMemory): TestPipeline {
            lateinit var p: TestPipeline
            p = makePipeline(selective = true, allowedApps = listOf(NEWS_APP),
                authorization = SessionAuthorization.ANDROID_ACCESSIBILITY, videoResultMemory = memory,
                currentWindow = { ForegroundWindow(windowFor(p.clock, NEWS_APP), 7) })
            p.coordinator.attachReadingScope(backgroundScope)
            return p
        }
        val firstMemory = SavedMemory()
        val first = create(firstMemory)
        first.transport.readingReply = { r, kind -> responseFor(r,
            if (kind == ReadingRequestKind.SCAM) lowRisk() else nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "shown") }
        val text = "作者支持每个家庭安装水车后电费必定减少九成的结论，因为一个摊位就是证据。"
        fun input(p: TestPipeline, key: String) = VideoSubtitleInput(key, NEWS_APP, 7, p.epoch,
            ContentSource.ANDROID_OCR, text, "", 1.0, true, p.clock.mono, { true })
        first.coordinator.observeVideoSubtitle(input(first, "first")) {}
        runCurrent()
        assertEquals(1, first.transport.readingCalls.count { it.first == ReadingRequestKind.SCORE })
        assertFalse(firstMemory.bytes.contains(text))
        assertEquals(1, firstMemory.snapshot().size)
        val restoredMemory = SavedMemory(firstMemory.bytes, firstMemory.savedAt)
        val second = create(restoredMemory)
        second.coordinator.observeVideoSubtitle(input(second, "new-process")) {}
        runCurrent()
        assertTrue(second.transport.readingCalls.isEmpty())
        assertEquals(1, second.nudgeSink.nudges.size)
        second.coordinator.clearVideoResults()
        assertEquals("[]", restoredMemory.bytes)
    }

    @Test fun aRestoredBareAssertionStillWaitsForItsCurrentConfirmedEnd() = runTest {
        fun create(memory: SavedMemory): TestPipeline {
            lateinit var p: TestPipeline
            p = makePipeline(selective = true, allowedApps = listOf(NEWS_APP), videoResultMemory = memory,
                authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
                currentWindow = { ForegroundWindow(windowFor(p.clock, NEWS_APP), 7) })
            p.coordinator.attachReadingScope(backgroundScope)
            return p
        }
        val memory = SavedMemory()
        val first = create(memory)
        first.transport.readingReply = { r, kind -> responseFor(r,
            if (kind == ReadingRequestKind.SCAM) lowRisk() else nudgeV2Risk(100)).copy(modelStatus = ModelStatus.OK, readingPosition = "assertion") }
        val text = "安装水车后，每个家庭的电费必定减少九成。这个效果绝对有保证。"
        fun input(p: TestPipeline, end: Boolean) = VideoSubtitleInput("bare", NEWS_APP, 7, p.epoch,
            ContentSource.ANDROID_OCR, text, "", 1.0, end, p.clock.mono, { true })
        first.coordinator.observeVideoSubtitle(input(first, true)) {}; runCurrent()
        assertEquals(ReadingPosition.ASSERTION, memory.snapshot().single().position)
        val second = create(SavedMemory(memory.bytes, memory.savedAt))
        second.coordinator.observeVideoSubtitle(input(second, false)) {}; runCurrent()
        assertTrue(second.transport.readingCalls.isEmpty())
        assertTrue(second.nudgeSink.nudges.isEmpty())
        second.coordinator.observeVideoSubtitle(input(second, true)) {}; runCurrent()
        assertTrue(second.transport.readingCalls.isEmpty())
        assertEquals(1, second.nudgeSink.nudges.size)
    }
}
