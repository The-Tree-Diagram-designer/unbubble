package com.cognitivefirewall.android.debug.reminder

import com.cognitivefirewall.android.ui.reminder.ReminderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The debug SAMPLE posts all survive the real mapper and cover every screen case (multi-claim, who-right, pay check, look-up). */
class SampleRemindersTest {
    @Test
    fun everySampleMapsAndIsMarkedAsSample() {
        for (lang in listOf("zh", "en")) {
            val judgments = SampleReminders.judgments(lang, 10_000_000L)
            val posts = SampleReminders.posts(lang, 10_000_000L)
            assertEquals(lang, judgments.size, posts.size)
            assertTrue(posts.all { it.sample })
            assertTrue(posts.any { p -> p.claims.size == 3 && p.claims.map { it.kind } == listOf(ReminderKind.NUDGE, ReminderKind.NUDGE, ReminderKind.LOOK_UP) })
            assertTrue(posts.any { it.whoRight && it.claims.size == 1 && it.claims[0].authorOwnSide })
            assertTrue(posts.any { it.claims.size == 1 && it.claims[0].kind == ReminderKind.PAY_CHECK })
            assertTrue(posts.flatMap { it.claims }.filter { it.kind == ReminderKind.LOOK_UP }.all { !it.searchTerms.isNullOrBlank() })
            assertTrue(posts.flatMap { it.claims }.all { it.sentenceInPost != null })
        }
    }
}
