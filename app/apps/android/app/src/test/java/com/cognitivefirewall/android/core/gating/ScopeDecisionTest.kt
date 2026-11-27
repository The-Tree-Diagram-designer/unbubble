package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The All-apps-except-sensitive rule ([decideForegroundInScope]): the TS reference rule (coordinator
 * `decideForegroundIn` / `scopeGrants`: implicit allowed grants for packages that would resolve unknown, no
 * prompts) plus the Kotlin-local default exclusions. Selective Apps must be byte-for-byte the vector-tested
 * decideForeground.
 */
class ScopeDecisionTest {
    private val now = "2026-10-15T12:00:00.000Z"
    private val nowMs = IsoTime.parseMillis(now)!!

    private fun obs(
        pkg: String?,
        verified: Boolean = true,
        windowType: WindowType = WindowType.APPLICATION,
        multiWindow: Boolean = false,
        others: List<String> = emptyList(),
        otherTypes: List<WindowType>? = null,
        source: ForegroundSource = ForegroundSource.ACCESSIBILITY_EVENT,
        observedAt: String = now,
    ) = ForegroundObservation(Platform.ANDROID, pkg, verified, windowType, multiWindow, others, otherTypes, source, observedAt)

    private fun grant(pkg: String, status: AppGrantStatus, confirmed: Boolean? = null) =
        pkg to StoredAppGrant(Platform.ANDROID, pkg, status, AppGrantSource.EXPLICIT_USER_ACTION, now, confirmed)

    private val all = CaptureScope.ALL_EXCEPT_SENSITIVE
    private val bank = "com.chase.sig.android" // curated catalog, BLOCKED tier
    private val messenger = "com.whatsapp" // curated catalog, WARN tier
    private val news = "com.example.news"

    private fun d(o: ForegroundObservation, grants: GrantMap = emptyMap(), scope: CaptureScope = all, history: List<PromptRecord> = emptyList()) =
        decideForegroundInScope(scope, o, grants, history, now)

    @Test
    fun selectiveScopeIsExactlyDecideForeground() {
        val cases = listOf(obs(news), obs(bank), obs(null, verified = false), obs(news, otherTypes = listOf(WindowType.INPUT_METHOD)))
        for (o in cases) for (g in listOf(emptyMap(), mapOf(grant(news, AppGrantStatus.ALLOWED)))) {
            assertEquals(decideForeground(o, g, emptyList(), now), d(o, g, CaptureScope.SELECTIVE_APPS))
        }
    }

    @Test
    fun ordinaryUndecidedAppsAreScannedWithoutAPrompt() {
        val r = d(obs(news))
        assertEquals(ForegroundAction.SCAN, r.action)
        // TS rule: the implicit allow makes it an ordinary allowed scan.
        assertEquals(ForegroundReason.SCAN_ALLOWED, r.reason)
        assertEquals(AppGrantStatus.ALLOWED, r.status)
        assertEquals(news, r.appId)
        assertNull(r.promptText)
        // An expired Not Now resolves unknown again, so it is scanned; an unexpired one blocks.
        val expired = news to StoredAppGrant(Platform.ANDROID, news, AppGrantStatus.NOT_NOW, AppGrantSource.EXPLICIT_USER_ACTION, "2026-01-01T00:00:00.000Z")
        assertEquals(ForegroundAction.SCAN, d(obs(news), mapOf(expired)).action)
        // The implicit rows exist only for the decision: nothing is written to the stored map.
        val stored = mapOf(grant("com.example.video", AppGrantStatus.DENIED))
        assertEquals(listOf("com.example.video", news), allExceptSensitiveGrants(obs(news), stored, now).keys.toList())
        // Prompt budget exhausted / prompts disabled say nothing about the app in this scope.
        val history = (1..5).map { PromptRecord("com.example.app$it", now) }
        assertEquals(ForegroundAction.SCAN, d(obs(news), history = history).action)
        // Explicitly allowed apps are scanned as in Selective Apps.
        assertEquals(ForegroundReason.SCAN_ALLOWED, d(obs(news), mapOf(grant(news, AppGrantStatus.ALLOWED))).reason)
    }

    @Test
    fun sensitiveDeniedNeverAskNotNowAndUnidentifiedStayBlocked() {
        assertEquals(ForegroundAction.BLOCK, d(obs(bank)).action)
        assertEquals(ForegroundReason.APP_SENSITIVE, d(obs(bank)).reason)
        // A BLOCKED-tier app is never read, in either scope, whatever is stored.
        assertEquals(ForegroundAction.BLOCK, d(obs(bank), mapOf(grant(bank, AppGrantStatus.ALLOWED))).action)
        assertEquals(ForegroundAction.BLOCK, d(obs(bank), mapOf(grant(bank, AppGrantStatus.ALLOWED, confirmed = true))).action)
        assertEquals(ForegroundAction.BLOCK, d(obs(bank), mapOf(grant(bank, AppGrantStatus.ALLOWED, confirmed = true)), CaptureScope.SELECTIVE_APPS).action)
        // A WARN-tier app is scanned only after "Allow Anyway" (sensitiveConfirmed).
        assertEquals(ForegroundReason.APP_SENSITIVE, d(obs(messenger)).reason)
        assertEquals(ForegroundAction.BLOCK, d(obs(messenger), mapOf(grant(messenger, AppGrantStatus.ALLOWED))).action)
        assertEquals(ForegroundAction.SCAN, d(obs(messenger), mapOf(grant(messenger, AppGrantStatus.ALLOWED, confirmed = true))).action)
        for (st in listOf(AppGrantStatus.DENIED, AppGrantStatus.NEVER_ASK, AppGrantStatus.NOT_NOW)) {
            assertEquals(st.name, ForegroundAction.BLOCK, d(obs(news), mapOf(grant(news, st))).action)
        }
        assertEquals(ForegroundAction.BLOCK, d(obs(null, verified = false)).action)
        assertEquals(ForegroundAction.BLOCK, d(obs("com.android.systemui")).action)
        assertEquals(ForegroundAction.BLOCK, d(obs("not a package")).action)
    }

    /** Review fix (Kotlin-local narrowing): phone, contacts and OEM permission centres need an explicit allow. */
    @Test
    fun callContactsAndPermissionUiAreExcludedByDefaultInTheAllAppsScope() {
        for (pkg in ALL_APPS_EXCLUDED_PACKAGES + listOf("com.example.dialer", "com.oem.incallui", "com.vendor.permissionmanager")) {
            val r = d(obs(pkg))
            assertEquals(pkg, ForegroundAction.BLOCK, r.action)
            assertEquals(pkg, ForegroundReason.APP_SENSITIVE, r.reason)
            // An explicit user allow still lets the user include it.
            assertEquals(pkg, ForegroundAction.SCAN, d(obs(pkg), mapOf(grant(pkg, AppGrantStatus.ALLOWED))).action)
            // As the other half of a split screen it blocks too.
            assertEquals(pkg, ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, d(obs(news, multiWindow = true, others = listOf(pkg))).reason)
        }
        // Selective Apps is unchanged: the vector-tested rule decides (prompt for an undecided app).
        assertEquals(decideForeground(obs("com.google.android.dialer"), emptyMap(), emptyList(), now), d(obs("com.google.android.dialer"), scope = CaptureScope.SELECTIVE_APPS))
        // Ordinary apps are not caught by the tokens.
        assertEquals(ForegroundAction.SCAN, d(obs("com.example.video")).action)
    }

    @Test
    fun windowAndObservationRulesStillBlock() {
        assertEquals(ForegroundReason.WINDOW_INPUT_METHOD, d(obs(news, otherTypes = listOf(WindowType.INPUT_METHOD))).reason)
        assertEquals(ForegroundReason.WINDOW_ACCESSIBILITY_OVERLAY, d(obs(news, otherTypes = listOf(WindowType.ACCESSIBILITY_OVERLAY))).reason)
        assertEquals(ForegroundReason.OBSERVATION_STALE, d(obs(news, observedAt = IsoTime.formatMillis(nowMs - 10_000))).reason)
        assertEquals(ForegroundReason.SOURCE_CANNOT_AUTHORIZE_SCAN, d(obs(news, source = ForegroundSource.USAGE_STATS)).reason)
        // Split screen: every other visible app must itself be scannable in this scope.
        assertEquals(ForegroundAction.SCAN, d(obs(news, multiWindow = true, others = listOf("com.example.video"))).action)
        assertEquals(ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, d(obs(news, multiWindow = true, others = listOf(bank))).reason)
        assertEquals(ForegroundReason.MULTI_WINDOW_UNVERIFIED, d(obs(news, multiWindow = true)).reason)
        assertEquals(
            ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED,
            d(obs(news, multiWindow = true, others = listOf("com.example.video")), mapOf(grant("com.example.video", AppGrantStatus.DENIED))).reason,
        )
    }

    @Test
    fun scopeFollowsTheSnapshot() {
        val s = initialProtectionSnapshot(Platform.ANDROID, com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability.EXPERIMENTAL)
        assertNull(captureScopeOf(s))
        assertEquals(CaptureScope.ALL_EXCEPT_SENSITIVE, captureScopeOf(s.copy(mode = PrivacyMode.GLOBAL_PROTECTION)))
        assertEquals(CaptureScope.SELECTIVE_APPS, captureScopeOf(s.copy(mode = PrivacyMode.GLOBAL_PROTECTION, selectiveApps = true)))
        assertNull(captureScopeOf(s.copy(mode = PrivacyMode.PRIVATE_MANUAL)))
    }
}
