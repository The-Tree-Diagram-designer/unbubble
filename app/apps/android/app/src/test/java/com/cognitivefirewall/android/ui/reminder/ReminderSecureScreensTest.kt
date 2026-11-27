package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.ui.components.SecureScreens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The flagged sentences are stored unencrypted, so the screens that show them are FLAG_SECURE (no
 * screenshot, no screen recording, no Recents thumbnail): the reminder detail page, the reminder record (its two pages: nudges
 * and "To check") and today's digest. The debug review switch is set only from src/debug.
 */
class ReminderSecureScreensTest {
    private val appDir = sequenceOf(File("."), File("app"), File("apps/android/app")).first { File(it, "src/main/java").isDirectory }
    private val main = File(appDir, "src/main/java/com/cognitivefirewall/android")

    @After fun reset() { SecureScreens.screenshotsForReview = false }

    @Test fun everyScreenWithFlaggedSentencesIsSecure() {
        for (name in listOf("ReminderDetailScreen", "ReminderHistoryScreen", "TodayDigestScreen")) {
            val text = File(main, "ui/reminder/$name.kt").readText()
            val body = text.substringAfter("fun $name(").substringAfter(") {").substringBefore("\n}\n")
            // within the first statements of the composable, before anything is drawn
            val head = body.lines().filterNot { it.isBlank() || it.trimStart().startsWith("//") }.take(2).joinToString("\n")
            assertTrue("$name must call SecureScreen() first", head.contains("SecureScreen()"))
        }
        val secure = File(main, "ui/components/SecureScreen.kt").readText()
        assertTrue(secure.contains("addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
    }

    @Test fun theReviewSwitchIsSetOnlyInDebugSources() {
        val setter = Regex("""screenshotsForReview\s*=""")
        val bad = sequenceOf("src/main", "src/release").flatMap { File(appDir, it).walkTopDown() }
            .filter { it.isFile && it.extension == "kt" && it.name != "SecureScreen.kt" }
            .filter { setter.containsMatchIn(it.readText()) }.map { it.path }.toList()
        if (bad.isNotEmpty()) fail("screenshotsForReview set outside src/debug: $bad")
    }

    private class Win : SecureScreens.Flags {
        var set = 0; var cleared = 0
        override val key: Any = this
        override fun set() { set++ }
        override fun clear() { cleared++ }
    }

    @Test fun theFlagStaysWhileAnySecureScreenIsShown() {
        val w = Win()
        SecureScreens.acquire(w) // the record
        SecureScreens.acquire(w) // the detail page composed before the record is disposed
        SecureScreens.release(w)
        assertEquals(1, w.set); assertEquals(0, w.cleared)
        SecureScreens.release(w)
        assertEquals(1, w.cleared); assertEquals(0, SecureScreens.held(w))
    }

    @Test fun theDebugReviewSwitchSkipsTheFlag() {
        val w = Win()
        SecureScreens.screenshotsForReview = true
        SecureScreens.acquire(w)
        assertEquals(0, w.set)
        SecureScreens.release(w)
        assertEquals(1, w.cleared)
    }
}
