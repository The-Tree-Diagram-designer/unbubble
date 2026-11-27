package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION
import com.cognitivefirewall.android.app.videoSubtitlesConsented
import com.cognitivefirewall.android.data.CaptureFeaturesCodec
import org.junit.Assert.*
import org.junit.Test

class VideoSubtitleProductTest {
    @Test fun aLongPlayingPauseLeavesTimeForJudgmentBeforeTheReminderDeadline() {
        val buffer = SegmentAssembler(VIDEO_PRODUCT_SEGMENT_CONFIG)
        buffer.onLine(FinalLine(1, "每个家庭的电费必定减少九成。", 1.0, 1_000, 1_000, 1))
        buffer.touch(1, 2_000) // still visible in the next sample
        assertNull(buffer.onTick(2_500)) // short inter-cue gaps stay in the same caption segment
        // No new text, no video pause and no next sentence: close while playback continues.
        // The old 6 s threshold misses this and leaves no time within the 5 s budget.
        val complete = buffer.onTick(4_000)
        assertNotNull(complete)
        assertEquals(2_000L, complete!!.end)
        assertNull(buffer.flush())
    }

    @Test fun priorGlobalDisclosureNeedsReconsent() {
        val previous = com.cognitivefirewall.android.core.session.initialProtectionSnapshot(
            com.cognitivefirewall.android.core.contracts.Platform.ANDROID,
            com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability.SUPPORTED)
        val result = com.cognitivefirewall.android.core.session.reduceProtection(previous,
            com.cognitivefirewall.android.core.contracts.ProtectionEvent.DisclosureAccepted("consent-2026-10-17.v4"))
        assertNotNull(result.rejected)
        assertNull(result.snapshot.disclosureAcceptedVersion)
    }
    @Test fun oldInstallsAndUnknownConsentCannotEnableCapture() {
        assertFalse(CaptureFeatures().videoSubtitlesConsented)
        assertFalse(CaptureFeaturesCodec.decode(null, null, null, true, null).videoSubtitlesConsented)
        assertFalse(CaptureFeaturesCodec.decode(null, null, null, true, 99).videoSubtitlesConsented)
        assertTrue(CaptureFeaturesCodec.decode(null, null, null, true, VIDEO_SUBTITLE_CONSENT_VERSION).videoSubtitlesConsented)
    }

    @Test fun asynchronousJudgmentKeepsLaterUnjudgedLines() {
        val buffer = SegmentAssembler()
        buffer.onLine(FinalLine(1, "作者支持这个结论。", 1.0, 1000, 1000, 1))
        val judged = buffer.preview()!!
        buffer.onLine(FinalLine(2, "下一句尚未判断。", 1.0, 2000, 2000, 1))
        val remainder = buffer.consume(judged.index, judged.lines)!!
        assertEquals(listOf("下一句尚未判断。"), remainder.lines)
        assertEquals(judged.lines, remainder.background)
        assertNull(buffer.consume(judged.index, judged.lines))
        assertEquals(remainder.lines, buffer.flush()!!.lines)
    }

    @Test fun playbackDoesNotComeFromVideoMentionOrAnimation() {
        assertEquals(PlaybackState.UNKNOWN, PlaybackLabels.state("This video explains how to pause payments"))
        assertEquals(PlaybackState.UNKNOWN, PlaybackLabels.state("Video"))
        assertEquals(PlaybackState.PLAYING, PlaybackLabels.state("Pause video"))
        assertEquals(PlaybackState.PAUSED, PlaybackLabels.state("Video paused"))
        assertEquals(PlaybackState.PLAYING, PlaybackLabels.state("暂停"))
        assertEquals(PlaybackState.PAUSED, PlaybackLabels.state("播放"))
    }
}
