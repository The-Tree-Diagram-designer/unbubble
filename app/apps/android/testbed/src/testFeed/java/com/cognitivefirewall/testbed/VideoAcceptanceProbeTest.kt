package com.cognitivefirewall.testbed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoAcceptanceProbeTest {
    @Test fun assertionDeadlineExpiresWhileVideoIsStillPlaying() {
        val duration = 20_000L
        for (screen in listOf("V1", "V2")) {
            val spec = VideoScripts.SCREENS.getValue(screen).copy(acceptanceProbe = true)
            val cue = VideoScripts.cues(spec, duration).single()
            assertEquals("probe-assertion", cue.id)
            assertTrue(cue.startMs < cue.endMs)
            assertTrue("video-end flushing must not mask the five-second deadline", cue.endMs + 5_000 < duration)
        }
    }
}
