package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.platform.notifications.NotificationSentenceText
import com.cognitivefirewall.android.platform.reminder.nextDigestAtMs
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reminder delivery (user-adjustable, with defaults): pop-up modes,
 * to-check items never pop up and are per-item only on request, the digest counts what did not pop up.
 */
class ReminderDeliveryPolicyTest {
    private fun nudge(id: String, level: Int) = ReminderClaimUi(id, ReminderKind.NUDGE, "S.", level = level, consequence = ConsequenceKey.C1, reason = ReasonKey.R1)
    private fun look(id: String) = ReminderClaimUi(id, ReminderKind.LOOK_UP, "T.", lookUp = LookUpKey.T3, consequence = ConsequenceKey.C8, searchTerms = "x")
    private fun pay(id: String) = ReminderClaimUi(id, ReminderKind.PAY_CHECK, "P.", payCheck = PayCheckKey.S4)
    private fun post(vararg c: ReminderClaimUi) = ReminderPostUi("p", "a", "A", 0L, c.toList())

    @Test
    fun nudgesFollowThePopUpMode() {
        val p = ReminderDeliveryPolicy
        assertEquals(Route.POP_UP, p.nudgeRoute(4, DeliveryMode.ALL))
        assertEquals(Route.POP_UP, p.nudgeRoute(5, DeliveryMode.LEVEL5_ONLY))
        assertEquals("level 4 gets no notification in level-5-only", Route.DIGEST_ONLY, p.nudgeRoute(4, DeliveryMode.LEVEL5_ONLY))
        assertEquals(Route.DIGEST_ONLY, p.nudgeRoute(5, DeliveryMode.QUIET))
        assertEquals(DeliveryMode.ALL, ReminderSettings().deliveryMode)
        // A post's nudge notification takes its strongest route.
        assertEquals(Route.POP_UP, p.forPost(post(nudge("a", 4), nudge("b", 5)), ReminderSettings(deliveryMode = DeliveryMode.LEVEL5_ONLY)).nudges)
        assertTrue(p.legacyPopUp(DeliveryMode.ALL))
        assertFalse(p.legacyPopUp(DeliveryMode.LEVEL5_ONLY) || p.legacyPopUp(DeliveryMode.QUIET))
    }

    @Test
    fun toCheckItemsNeverPopUpAndArePerItemOnlyOnRequest() {
        val p = ReminderDeliveryPolicy
        for (mode in DeliveryMode.entries) {
            val d = ReminderSettings(deliveryMode = mode)
            assertEquals(Route.DIGEST_ONLY, p.toCheckRoute(ReminderKind.LOOK_UP, d))
            assertEquals(Route.DIGEST_ONLY, p.toCheckRoute(ReminderKind.PAY_CHECK, d))
            val on = d.copy(lookUpPerItem = true, payCheckPerItem = true)
            assertEquals(Route.SHADE, p.toCheckRoute(ReminderKind.LOOK_UP, on))
            assertEquals(Route.SHADE, p.toCheckRoute(ReminderKind.PAY_CHECK, on))
        }
        val mixed = post(nudge("a", 5), look("b"), pay("c"))
        assertNull(p.forPost(post(nudge("a", 5)), ReminderSettings()).toCheck)
        assertEquals(listOf("b"), p.notifiedToCheck(mixed, ReminderSettings(lookUpPerItem = true)).map { it.id })
        assertTrue(p.notifiedToCheck(mixed, ReminderSettings()).isEmpty())
    }

    @Test
    fun theDigestCountsOnlyWhatDidNotPopUpAndSkipsEmptyDays() {
        val p = ReminderDeliveryPolicy
        val today = listOf(post(nudge("a", 5), nudge("b", 4), look("c")), post(pay("d")))
        assertEquals(DigestCounts(0, 2), p.digestCounts(today, ReminderSettings(deliveryMode = DeliveryMode.ALL)))
        assertEquals(DigestCounts(1, 2), p.digestCounts(today, ReminderSettings(deliveryMode = DeliveryMode.LEVEL5_ONLY)))
        assertEquals(DigestCounts(2, 2), p.digestCounts(today, ReminderSettings(deliveryMode = DeliveryMode.QUIET)))
        assertFalse(p.sendDigest(DigestCounts(0, 0), ReminderSettings()))
        assertTrue("every mode", p.sendDigest(DigestCounts(0, 1), ReminderSettings(deliveryMode = DeliveryMode.ALL, digestNotification = true)))
        assertFalse("off by default", p.sendDigest(DigestCounts(3, 1), ReminderSettings()))
    }

    @Test
    fun digestAlarmIsTheNextEveningAndTheSentenceIsCutAt80() {
        val zone = ZoneId.of("America/New_York")
        val morning = ZonedDateTime.of(2026, 11, 20, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val night = ZonedDateTime.of(2026, 11, 20, 21, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 11, 20, 20, 0, 0, 0, zone).toInstant().toEpochMilli(), nextDigestAtMs(morning, zone))
        assertEquals(ZonedDateTime.of(2026, 11, 21, 20, 0, 0, 0, zone).toInstant().toEpochMilli(), nextDigestAtMs(night, zone))
        // The whole sentence, cut at about 80 characters with an ellipsis; numbers stay hidden.
        assertEquals("降压药血压正常了就停掉，没关系。", NotificationSentenceText.cut("降压药血压正常了就停掉，没关系。", "〔号码已隐去〕"))
        val long = "很".repeat(100)
        assertEquals("很".repeat(80) + "……", NotificationSentenceText.cut(long, "〔号码已隐去〕"))
        assertEquals("a".repeat(80) + "…", NotificationSentenceText.cut("a".repeat(90), "[number hidden]"))
        assertEquals("Call [number hidden] now.", NotificationSentenceText.cut("Call [PHONE] now.", "[number hidden]"))
    }
}
