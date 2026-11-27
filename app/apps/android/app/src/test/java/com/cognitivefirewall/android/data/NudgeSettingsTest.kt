package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_THRESHOLD
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.platform.capture.FrameKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nudge delivery choices (local only) and recording-frame identities (salted, never text). */
class NudgeSettingsTest {
    @Test
    fun missingOrCorruptValuesFallBackToTheContractDefaults() {
        assertEquals(DEFAULT_NUDGE_PREFERENCES, NudgePreferencesCodec.decode(null, null, null, null))
        assertEquals(false, NudgePreferencesCodec.decode(null, null, null, null).overlayLabels) // overlay labels OFF by default
        // An out-of-range stored threshold falls back to the default (75); an in-range stored value
        // is kept as stored (a device onboarded at 60 or 95 keeps it).
        assertEquals(DEFAULT_NUDGE_THRESHOLD, NudgePreferencesCodec.decode(true, true, true, 500).nudgeThreshold)
        assertEquals(75, DEFAULT_NUDGE_THRESHOLD)
        assertEquals(60, NudgePreferencesCodec.decode(true, true, true, 60).nudgeThreshold)
        assertEquals(95, NudgePreferencesCodec.decode(true, true, true, 95).nudgeThreshold)
        assertEquals(NudgePreferences(instantNudges = false, readingDigest = false, overlayLabels = true, nudgeThreshold = 75), NudgePreferencesCodec.decode(false, false, true, 75))
    }

    /** Enabled topics persist as one code string; absent = every topic, "" = none, unknown codes ignored. */
    @Test
    fun enabledTopicsPersistSafely() {
        val all = DEFAULT_NUDGE_PREFERENCES.enabledTopics
        assertEquals(TOPIC_DISPLAY_ORDER, all)
        // A store from before topics existed (no key) keeps every topic on and opinion labels on.
        assertEquals(all, NudgePreferencesCodec.decode(true, true, false, 60).enabledTopics)
        assertEquals(true, NudgePreferencesCodec.decode(true, true, false, 60, null, null).opinionLabels)
        assertEquals(false, NudgePreferencesCodec.decode(true, true, false, 60, null, false).opinionLabels)
        // Round trip in display order; the empty choice stays empty (scam warnings only), distinct from "absent".
        val serious = NudgePreferencesCodec.encodeTopics(SERIOUS_NEWS_TOPICS.reversed())
        assertEquals("politics_government,international,economy_finance,health_medicine,society_public_safety", serious)
        assertEquals(SERIOUS_NEWS_TOPICS, NudgePreferencesCodec.decodeTopics(serious))
        assertEquals("", NudgePreferencesCodec.encodeTopics(emptyList()))
        assertEquals(emptyList<Topic>(), NudgePreferencesCodec.decodeTopics(""))
        assertEquals(all, NudgePreferencesCodec.decodeTopics(NudgePreferencesCodec.encodeTopics(all)))
        // Unknown / corrupted / duplicate values never enable a topic they do not name, and never throw.
        assertEquals(listOf(Topic.SPORTS), NudgePreferencesCodec.decodeTopics("celebrity_gossip,sports,sports, left_wing"))
        assertEquals(listOf(Topic.POLITICS_GOVERNMENT, Topic.SPORTS), NudgePreferencesCodec.decodeTopics("sports,politics_government"))
        assertEquals(emptyList<Topic>(), NudgePreferencesCodec.decodeTopics("garbage,,"))
        val decoded = NudgePreferencesCodec.decode(false, true, true, 70, "sports,sports,other", true)
        assertTrue(decoded.validate().isEmpty())
        assertEquals(listOf(Topic.SPORTS, Topic.OTHER), decoded.enabledTopics)
    }

    @Test
    fun frameKeysAreSaltedCoarseAndStable() {
        val grid = IntArray(FrameKeys.GRID * FrameKeys.GRID) { (it * 7) % 256 }
        val same = grid.copyOf().also { it[0] = it[0] xor 1 } // below the 8-level quantization: same key
        val scrolled = IntArray(grid.size) { grid[(it + FrameKeys.GRID) % grid.size] }
        assertEquals(FrameKeys.keyOf(grid, "salt-a"), FrameKeys.keyOf(same, "salt-a"))
        assertNotEquals(FrameKeys.keyOf(grid, "salt-a"), FrameKeys.keyOf(scrolled, "salt-a"))
        assertNotEquals(FrameKeys.keyOf(grid, "salt-a"), FrameKeys.keyOf(grid, "salt-b"))
        assertTrue(Regex("rf_[A-Za-z0-9_-]{22}").matches(FrameKeys.keyOf(grid, "salt-a")))
    }
}
