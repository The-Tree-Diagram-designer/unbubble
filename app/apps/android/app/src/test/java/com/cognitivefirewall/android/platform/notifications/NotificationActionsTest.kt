package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.gating.GrantActionError
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.applyGrantAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationActionsTest {
    private val now = IsoTime.formatMillis(1_760_000_000_000L)
    private var grants: GrantMap = emptyMap()
    private val apply = { req: com.cognitivefirewall.android.core.gating.GrantActionRequest, at: String ->
        applyGrantAction(grants, req, at).also { grants = it.grants }
    }

    @Test
    fun sessionControlsAreNotificationActions() {
        assertEquals(ProtectionEvent.PauseRequested(ActionSource.NOTIFICATION_ACTION), NotificationActions.protectionEventFor(NotificationActions.ACTION_PAUSE))
        assertEquals(ProtectionEvent.ResumeRequested(ActionSource.NOTIFICATION_ACTION), NotificationActions.protectionEventFor(NotificationActions.ACTION_RESUME))
        assertEquals(ProtectionEvent.StopRequested(ActionSource.NOTIFICATION_ACTION), NotificationActions.protectionEventFor(NotificationActions.ACTION_STOP))
        assertNull(NotificationActions.protectionEventFor("android.intent.action.BOOT_COMPLETED"))
        assertNull(NotificationActions.protectionEventFor(null))
        assertNull(NotificationActions.protectionEventFor(NotificationActions.ACTION_PROMPT_ALLOW))
    }

    @Test
    fun promptButtonsApplyExplicitUserGrants() {
        val out = handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.example.video", now, apply)
        assertTrue(out is PromptActionOutcome.Applied)
        assertEquals(AppGrantStatus.ALLOWED, grants.getValue("com.example.video").status)
        handlePromptAction(NotificationActions.ACTION_PROMPT_NOT_NOW, "com.example.news", now, apply)
        handlePromptAction(NotificationActions.ACTION_PROMPT_NEVER_ASK, "com.example.games", now, apply)
        assertEquals(AppGrantStatus.NOT_NOW, grants.getValue("com.example.news").status)
        assertEquals(AppGrantStatus.NEVER_ASK, grants.getValue("com.example.games").status)
    }

    @Test
    fun allowForASensitiveAppNeedsInAppConfirmation() {
        // A WARN-tier app (messenger) needs the in-app "Allow Anyway" sheet.
        val out = handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.whatsapp", now, apply)
        assertEquals(PromptActionOutcome.NeedsInAppConfirmation("com.whatsapp"), out)
        assertTrue(grants.isEmpty())
        // Token-heuristic warn-tier package too.
        assertEquals(PromptActionOutcome.NeedsInAppConfirmation("com.example.groupchat"), handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.example.groupchat", now, apply))
        // A BLOCKED-tier app (bank, curated or by token) is refused outright: no sheet can enable it.
        assertEquals(PromptActionOutcome.Rejected(GrantActionError.APP_NOT_SELECTABLE), handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.chase.sig.android", now, apply))
        assertEquals(PromptActionOutcome.Rejected(GrantActionError.APP_NOT_SELECTABLE), handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.example.mybankapp", now, apply))
        assertTrue(grants.isEmpty())
    }

    @Test
    fun malformedOrUnloadedIsIgnoredAndSystemSurfacesRejected() {
        assertEquals(PromptActionOutcome.Ignored, handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "not a package", now, apply))
        assertEquals(PromptActionOutcome.Ignored, handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, null, now, apply))
        assertEquals(PromptActionOutcome.Ignored, handlePromptAction("other", "com.example.video", now, apply))
        assertEquals(PromptActionOutcome.Ignored, handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.example.video", now) { _, _ -> null })
        assertEquals(
            PromptActionOutcome.Rejected(GrantActionError.NEVER_SCAN_SURFACE),
            handlePromptAction(NotificationActions.ACTION_PROMPT_ALLOW, "com.android.systemui", now, apply),
        )
        assertTrue(grants.isEmpty())
    }

    @Test
    fun confirmTokensAreSingleUseAndExpire() {
        val tokens = SensitiveConfirmTokens(ttlMs = 1_000)
        tokens.issue("com.chase.sig.android", 0, "tok-aaaaaaaaaaaaaaaa")
        assertNull(tokens.consume("tok-unknown", 10))
        assertEquals("com.chase.sig.android", tokens.consume("tok-aaaaaaaaaaaaaaaa", 10))
        assertNull(tokens.consume("tok-aaaaaaaaaaaaaaaa", 20))
        tokens.issue("com.chase.sig.android", 0, "tok-bbbbbbbbbbbbbbbb")
        assertNull(tokens.consume("tok-bbbbbbbbbbbbbbbb", 1_000))
        assertNull(tokens.consume(null, 0))
    }
}
