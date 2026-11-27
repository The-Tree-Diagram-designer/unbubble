package com.cognitivefirewall.android.platform.notifications

import android.app.NotificationManager
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.pipeline.AutomaticOutcome
import com.cognitivefirewall.android.core.pipeline.NudgeEvent
import com.cognitivefirewall.android.core.pipeline.ObservationKind
import com.cognitivefirewall.android.core.pipeline.ScanCoordinatorConfig
import com.cognitivefirewall.android.core.pipeline.makePipeline
import com.cognitivefirewall.android.core.pipeline.nudgeV2Risk
import com.cognitivefirewall.android.core.pipeline.qualifyAndObserve
import com.cognitivefirewall.android.core.pipeline.text
import com.cognitivefirewall.android.data.NudgeDeliveryCodec
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Instant nudges pop up (heads-up) without sound or vibration by default; "Pop-up
 * nudges" off routes them to the quiet channel; nudges from video (caption segments, the live-caption experiment) follow
 * the same setting. Channel choice, the upgrade path, and source checks that the pop-up stays able to peek.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NudgeChannelsTest {
    private val allOn = NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = false, nudgeThreshold = 60)

    @Test
    fun articleNudgesAreQuietEvenWhenPopUpIsOnAndBlockedQuietDoesNotFallBack() {
        val posted = mutableListOf<String>()
        var accept = true
        val sink = ChannelRoutedNudgeSink(popUp = { true }) { _, channel -> posted += channel; accept }
        val event = NudgeEvent("t", "q", "b", "cid_0123456789abcdef_1", emptyList(), nudgeV2Risk(), silent = true)
        sink.nudge(event)
        accept = false
        try { sink.nudge(event); fail("blocked quiet delivery must report failure") } catch (_: IllegalStateException) { }
        assertEquals(listOf(NudgeChannels.QUIET, NudgeChannels.QUIET), posted)
    }

    @Test
    fun theDefaultIsThePopUpChannel() {
        assertTrue(NudgeChannels.DEFAULT_POP_UP)
        assertTrue("a missing stored value is the default", NudgeDeliveryCodec.decodePopUp(null))
        assertEquals(NudgeChannels.DEFAULT_POP_UP, NudgeDeliveryCodec.DEFAULT_POP_UP_NUDGES)
        assertEquals("cf_reading_nudges_popup", NudgeChannels.channelFor(NudgeDeliveryCodec.decodePopUp(null)))
        assertEquals(NudgeChannels.POP_UP, NotificationIds.CHANNEL_NUDGES_POP_UP)
    }

    @Test
    fun theSettingOffUsesTheQuietChannelWhichIsThePreA15Channel() {
        assertFalse(NudgeDeliveryCodec.decodePopUp(false))
        assertTrue(NudgeDeliveryCodec.decodePopUp(true))
        assertEquals("cf_reading_nudges", NudgeChannels.channelFor(false))
        assertEquals(NudgeChannels.QUIET, NotificationIds.CHANNEL_NUDGES_QUIET)
        // The scam-alert and every other channel id are unchanged.
        assertEquals("cf_scam_alerts", NotificationIds.CHANNEL_ALERTS)
        assertEquals("cf_app_prompts", NotificationIds.CHANNEL_PROMPTS)
        assertEquals("cf_start_protection", NotificationIds.CHANNEL_START)
        assertEquals("cf_protection_status", NotificationIds.CHANNEL_STATUS)
    }

    @Test
    fun theSinkReadsTheSettingForEveryNudgeAndReportsAFailedPost() {
        var popUp = true
        val posted = mutableListOf<String>()
        var accept = true
        val sink = ChannelRoutedNudgeSink(popUp = { popUp }) { _, channel ->
            posted += channel
            accept
        }
        val event = NudgeEvent("t", "q", "b", "cid_0123456789abcdef_1", emptyList(), nudgeV2Risk())
        sink.nudge(event)
        popUp = false
        sink.nudge(event)
        popUp = true
        sink.nudge(event)
        assertEquals(listOf(NudgeChannels.POP_UP, NudgeChannels.QUIET, NudgeChannels.POP_UP), posted)
        accept = false
        try {
            sink.nudge(event)
            fail("a nudge that was not posted must throw (counted as nudge_dispatch_failed)")
        } catch (_: IllegalStateException) {
        }
    }

    /** Video nudges (caption segments, live captions) pop up too, with the same setting. */
    @Test
    fun captionSegmentNudgesFollowThePopUpSettingLikeEveryOtherNudge() = runTest {
        for (popUp in listOf(true, false)) {
            val posted = mutableListOf<String>()
            val sink = ChannelRoutedNudgeSink(popUp = { popUp }) { _, channel ->
                posted += channel
                true
            }
            val p = makePipeline(config = ScanCoordinatorConfig(budget = null), nudgePreferences = allOn, nudgeSink = sink)
            p.transport.autoRisk = nudgeV2Risk()
            fun caption(t: String) = p.text(rawText = t, kind = ObservationKind.CAPTION_FRAGMENT, itemKey = "fake-caption-surface")
            p.coordinator.observeAutomatic(caption("Studies show 80% of people"))
            p.clock.advance(1500)
            assertEquals(AutomaticOutcome.Buffered, p.coordinator.observeAutomatic(caption("Studies show 80% of people recover")))
            p.clock.advance(500)
            val out = p.coordinator.observeAutomatic(caption("Studies show 80% of people recover in 3 days because of this tea."))
            assertTrue("caption nudge delivered (popUp=$popUp): $out", (out as AutomaticOutcome.Completed).nudge.delivered)
            assertEquals(listOf(NudgeChannels.channelFor(popUp)), posted)

            // A text nudge on the same pipeline uses the very same channel.
            val q = makePipeline(nudgePreferences = allOn, nudgeSink = sink)
            q.transport.autoRisk = nudgeV2Risk()
            val text = qualifyAndObserve(q) { q.text(itemKey = "fake-item-key-0001", rawText = "Studies show 80% of people recover in 3 days because of this tea.") }.second.await()
            assertTrue((text as AutomaticOutcome.Completed).nudge.delivered)
            assertEquals(listOf(NudgeChannels.channelFor(popUp), NudgeChannels.channelFor(popUp)), posted)
        }
    }

    @Test
    fun upgradePathKeepsTheOldChannelAndHonorsABlockedOne() {
        assertEquals(NotificationManager.IMPORTANCE_NONE, NudgeChannels.IMPORTANCE_BLOCKED)
        // Only a fully blocked old channel counts as "the user turned nudge notifications off".
        assertFalse(NudgeChannels.quietBlocked(null))
        assertFalse(NudgeChannels.quietBlocked(NotificationManager.IMPORTANCE_LOW))
        assertFalse(NudgeChannels.quietBlocked(NotificationManager.IMPORTANCE_HIGH))
        assertTrue(NudgeChannels.quietBlocked(NotificationManager.IMPORTANCE_NONE))

        fun migrate(migrated: Boolean?, stored: Boolean?, quietImportance: Int?) =
            NudgeDeliveryCodec.migrationWrite(migrated, stored, NudgeChannels.quietBlocked(quietImportance))
        // Fresh install (no old channel): nothing seeded, pop-up by default.
        assertNull(migrate(migrated = null, stored = null, quietImportance = null))
        // Upgrade from the silent build with the old low-importance channel: pop-up by default.
        assertNull(migrate(migrated = null, stored = null, quietImportance = NotificationManager.IMPORTANCE_LOW))
        // The user had BLOCKED the old channel: "Pop-up nudges" starts off, so nudges stay on the blocked channel.
        assertEquals(false, migrate(migrated = null, stored = null, quietImportance = NotificationManager.IMPORTANCE_NONE))
        assertEquals(false, migrate(migrated = false, stored = null, quietImportance = NotificationManager.IMPORTANCE_NONE))
        // A failed or interrupted write stores neither the seed nor the marker: the next start decides again, the same way.
        assertEquals(false, migrate(migrated = null, stored = null, quietImportance = NotificationManager.IMPORTANCE_NONE))
        // Decided once: after the marker is stored, a later block of the quiet channel never seeds again.
        assertNull(migrate(migrated = true, stored = null, quietImportance = NotificationManager.IMPORTANCE_NONE))
        // A stored choice always wins.
        assertNull(migrate(migrated = null, stored = true, quietImportance = NotificationManager.IMPORTANCE_NONE))
        assertNull(migrate(migrated = null, stored = false, quietImportance = NotificationManager.IMPORTANCE_LOW))
        // Until the retry, a quiet seed that could not be stored keeps quiet delivery in memory; a stored choice wins.
        assertFalse(NudgeDeliveryCodec.decodePopUp(null, pendingQuiet = true))
        assertTrue(NudgeDeliveryCodec.decodePopUp(true, pendingQuiet = true))
        assertTrue(NudgeDeliveryCodec.decodePopUp(null, pendingQuiet = false))

        // The old channel is read BEFORE the channels are (re)created, and the migration runs before boot loads settings.
        val app = source("CfApplication.kt")
        val read = app.indexOf("g.notifications.quietNudgeImportance()")
        val create = app.indexOf("g.notifications.createChannels()")
        val migrateCall = app.indexOf("g.settingsStore.migrateNudgeDelivery(NudgeChannels.quietBlocked(quietNudgeImportance))")
        val boot = app.indexOf("g.controller.boot(reason)")
        assertTrue(app, read in 0 until create && migrateCall in 0 until boot)
        // The seed and the marker are written in one DataStore edit.
        val store = source("data/ProtectionSettingsStore.kt")
        val edit = store.substringAfter("suspend fun migrateNudgeDelivery(").substringBefore("} catch (e: Exception)")
        assertTrue(edit, edit.contains("NudgeDeliveryCodec.migrationWrite(") && edit.contains("it[Keys.NUDGE_DELIVERY_MIGRATED] = true"))
        assertEquals(1, Regex("""protectionPrefs\.edit""").findAll(edit).count())
        // The old channel is never deleted (kept as the quiet channel); only the v2.4 alert channel is.
        val src = source("platform/notifications/ProtectionNotifications.kt")
        val deletes = Regex("""deleteNotificationChannel\(([^)]*)\)""").findAll(src).map { it.groupValues[1].trim() }.toList()
        assertEquals(listOf("NotificationIds.LEGACY_CHANNEL_ALERTS"), deletes)
    }

    /**
     * Heads-up needs an IMPORTANCE_HIGH channel and a notification that is not muted: NotificationCompat setSilent(true)
     * groups it as a muted child (GROUP_ALERT_SUMMARY) and setOnlyAlertOnce keeps a replacing nudge from peeking.
     */
    @Test
    fun thePopUpPeeksWithoutSoundOrVibration() {
        val src = source("platform/notifications/ProtectionNotifications.kt")
        val popUpChannel = src.substringAfter("NotificationChannel(NotificationIds.CHANNEL_NUDGES_POP_UP").substringBefore("},")
        assertTrue(popUpChannel, popUpChannel.contains("NotificationManager.IMPORTANCE_HIGH"))
        assertTrue(popUpChannel, popUpChannel.contains("setSound(null, null)") && popUpChannel.contains("enableVibration(false)"))
        // The lock-screen form is per notification (the locked form, asserted below and in LockScreenNudgeGuardTest).
        // CH2, the quiet nudge channel, is no longer created.
        assertFalse(src.substringAfter("fun createChannels()").substringBefore("\n    }\n").contains("NotificationChannel(NotificationIds.CHANNEL_NUDGES_QUIET"))

        val show = src.substringAfter("fun showNudge(").substringBefore("fun onScreenTransition(")
        val post = src.substringAfter("private fun postNudge(").substringBefore("\n    }\n")
        val popUpBranch = post.substringAfter("if (channelId == NudgeChannels.POP_UP) {").substringBefore("} else {")
        val common = post.substringBefore("if (channelId == NudgeChannels.POP_UP) {")
        for (part in listOf(show, common, popUpBranch)) {
            assertFalse(part, part.contains("setSilent"))
            assertFalse(part, part.contains("setOnlyAlertOnce"))
            assertFalse(part, part.contains("setGroup"))
            assertFalse(part, part.contains("setDefaults") || part.contains("setSound") || part.contains("setVibrate"))
            // No category on the pop-up: no CATEGORY_RECOMMENDATION, and no made-up one to get past system filters.
            assertFalse(part, part.contains("setCategory"))
        }
        // Only a re-render of the nudge already in the shade (lock / unlock, LockScreenNudgeGuard) never alerts again; a new
        // pop-up nudge is posted with update = false and peeks.
        val afterBranches = post.substringAfter("if (channelId == NudgeChannels.POP_UP) {").substringAfter("} else {").substringAfter("}")
        assertTrue(afterBranches, afterBranches.trimStart().startsWith("if (update) builder.setOnlyAlertOnce(true)"))
        val guard = source("platform/notifications/LockScreenNudgeGuard.kt")
        assertTrue(guard.contains("if (!port.post(payload, form, deadline, update = false, serial)) return false"))
        assertEquals("only show() posts a new (alerting) nudge", 1, Regex("""update = false""").findAll(guard).count())
        // Lock screen: the full form is VISIBILITY_SECRET, the locked form is "1 条阅读提醒" / "1 reading nudge".
        assertTrue(common, common.contains("setVisibility(NotificationCompat.VISIBILITY_SECRET)"))
        assertTrue(common, common.contains("setVisibility(NotificationCompat.VISIBILITY_PUBLIC)") && common.contains("R.string.nudge_public_title"))
        // Scam alerts: their own lock-screen form, the app name and "诈骗风险提醒" (LockScreenAlertGuardTest).
        assertTrue(src.substringAfter("private fun notifyLockedAlert(").contains(".setContentTitle(texts.getString(R.string.app_name))"))
        assertTrue(show, show.contains("NotificationPermission.canPost(context, channelId)"))
        // Quiet delivery is the plain notification.
        val quietBranch = post.substringAfter("} else {").substringBefore("if (update)")
        assertTrue(quietBranch, quietBranch.contains("setSilent(true)") && quietBranch.contains("PRIORITY_LOW"))
        // The platform sink routes by the setting only (never by the source of the nudge). The setting is the
        // pop-up mode; the current NudgeEvent has no level, so only "pop up all nudges" pops up.
        val graph = source("app/AppGraph.kt")
        assertTrue(graph.contains("popUp = { com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.legacyPopUp(reminderSettings.settings.value.deliveryMode) }"))
    }

    private fun source(path: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")
        return File(root, "com/cognitivefirewall/android/$path").readText().replace("\r\n", "\n")
    }
}
