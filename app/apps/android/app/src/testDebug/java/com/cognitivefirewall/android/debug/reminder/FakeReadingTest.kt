package com.cognitivefirewall.android.debug.reminder

import com.cognitivefirewall.android.ui.reminder.ConsequenceKey
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FAKE student -> the real reading flow, decoder, law v3.33 and the hand-over layer -> the screens' post. Checks that
 * the two branches fit together on invented text (debug source set only; the fake is not in release).
 */
class FakeReadingTest {
    private val pack = File("src/main/assets/freetier/law-pack-v3.33.json").readText()

    private fun run(sample: String, lang: String = "zh") =
        FakeReading.run(pack, lang, "org.example.news", "Example News", "t1s", 1_700_000_000_000L, sample)

    @Test fun oneNudgeReachesTheScreensAsALabelledSamplePost() {
        val r = run("one_nudge_l5").single()
        val post = r.post!!
        assertTrue("fake results are sample posts", post.sample)
        assertTrue(r.fake)
        val item = post.claims.single()
        assertEquals(ReminderKind.NUDGE, item.kind)
        assertEquals(FakeReading.body("zh").lines()[0], item.sentence)
        assertEquals(ConsequenceKey.C1, item.consequence)
        assertEquals("Example News", post.appLabel)
        assertEquals(1_700_000_000_000L, post.seenAtMs)
    }

    @Test fun theDefaultDemoGivesAPostInBothLanguages() {
        for (lang in listOf("zh", "en")) {
            val posts = run(FakeReading.DEFAULT_SAMPLE, lang)
            val post = posts.mapNotNull { it.post }.single()
            assertTrue(post.sample)
            assertTrue(post.claims.isNotEmpty())
            assertTrue(post.claims.all { it.sentence in FakeReading.body(lang).lines() })
        }
    }

    @Test fun aSecondClaimIsPlacedOnItsOwnSentence() {
        val item = run("two_claims_nudge_second").single().post!!.claims.single()
        assertEquals(FakeReading.body("zh").lines()[1], item.sentence)
        assertEquals(ConsequenceKey.C9, item.consequence)
    }

    @Test fun aStrongScamSignalIsAnAlertNotAReminder() {
        val r = run("scam_strong").single()
        assertTrue(r.scamWarning)
        assertNull(r.post)
        assertFalse(r.toString().contains("示例"))
    }
}
