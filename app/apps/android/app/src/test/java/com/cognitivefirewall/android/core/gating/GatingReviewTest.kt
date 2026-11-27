package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/gating/review.test.ts (adversarial privacy review regressions). */
class GatingReviewTest {
    private val now = "2026-10-15T12:00:00.000Z"
    private val nowMs = IsoTime.parseMillis(now)!!
    private val reddit = "com.reddit.frontpage"
    private val youtube = "com.google.android.youtube"
    private val chase = "com.chase.sig.android"
    private val whatsapp = "com.whatsapp"
    private val album = "com.example.familyalbum"

    private fun obs(
        packageName: String? = reddit,
        multiWindow: Boolean = false,
        otherVisiblePackages: List<String> = emptyList(),
        otherWindowTypes: List<WindowType>? = null,
    ) = ForegroundObservation(
        platform = Platform.ANDROID,
        packageName = packageName,
        verified = true,
        windowType = WindowType.APPLICATION,
        multiWindow = multiWindow,
        otherVisiblePackages = otherVisiblePackages,
        otherWindowTypes = otherWindowTypes,
        source = ForegroundSource.ACCESSIBILITY_EVENT,
        observedAt = "2026-10-15T11:59:59.900Z",
        appLabel = "Reddit",
    )

    private fun allowedRow(appId: String, source: AppGrantSource = AppGrantSource.EXPLICIT_USER_ACTION, sensitiveConfirmed: Boolean? = null) =
        StoredAppGrant(Platform.ANDROID, appId, AppGrantStatus.ALLOWED, source, "2026-09-01T00:00:00.000Z", sensitiveConfirmed)

    private fun mapOf(vararg rows: StoredAppGrant): GrantMap = rows.associateBy { it.appId }

    private fun decide(o: ForegroundObservation, grants: GrantMap = emptyMap(), config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG) =
        decideForeground(o, grants, emptyList(), now, config)

    private fun allow(appId: String, confirm: Boolean = false, grants: GrantMap = emptyMap()) =
        applyGrantAction(grants, GrantActionRequest(appId, GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirm), now)

    @Test
    fun ownApplicationIdIsNeverPromptedOrScanned() {
        for (pkg in listOf("app.unbubble", "app.unbubble.debug", "com.cognitivefirewall.android", "com.cognitivefirewall.android.debug")) {
            assertEquals(ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.OWN_APP, pkg), decide(obs(pkg)))
            assertEquals(ForegroundReason.OWN_APP, decide(obs(pkg), mapOf(allowedRow(pkg))).reason)
            assertEquals(GrantActionError.NEVER_SCAN_SURFACE, (allow(pkg) as GrantActionResult.Err).error)
        }
    }

    @Test
    fun anUnconfirmedAllowOfANowSensitivePackageIsBlocked() {
        assertEquals(AppGrantStatus.SENSITIVE, resolveGrantStatus(chase, mapOf(allowedRow(chase)), nowMs).status)
        assertEquals(ForegroundReason.APP_SENSITIVE, decide(obs(chase), mapOf(allowedRow(chase))).reason)
        val cfg = DEFAULT_SELECTIVE_APPS_CONFIG.copy(extraSensitivePackages = listOf(album))
        assertEquals(ForegroundReason.APP_SENSITIVE, decide(obs(album), mapOf(allowedRow(album)), cfg).reason)
    }

    @Test
    fun aConfirmedAllowOfAWarnTierAppIsRecordedAndHonored() {
        val r = allow(whatsapp, confirm = true) as GrantActionResult.Ok
        assertEquals(StoredAppGrant(Platform.ANDROID, whatsapp, AppGrantStatus.ALLOWED, AppGrantSource.EXPLICIT_USER_ACTION, now, true), r.grant)
        assertEquals(
            """{"platform":"android","appId":"$whatsapp","status":"allowed","source":"explicit_user_action","updatedAt":"$now","sensitiveConfirmed":true}""",
            ContractJson.json.encodeToString(StoredAppGrant.serializer(), r.grant!!),
        )
        val d = decide(obs(whatsapp), r.grants)
        assertEquals(ForegroundAction.SCAN, d.action)
        assertEquals(whatsapp, d.appId)
    }

    /** A BLOCKED-tier app is not selectable, even explicitly confirmed. */
    @Test
    fun aBlockedTierAppCanNeverBeAllowed() {
        assertEquals(GrantActionError.APP_NOT_SELECTABLE, (allow(chase, confirm = true) as GrantActionResult.Err).error)
        assertEquals(GrantActionError.APP_NOT_SELECTABLE, (allow(chase) as GrantActionResult.Err).error)
        // A blocked-tier token match (unknown banking app) too.
        assertEquals(GrantActionError.APP_NOT_SELECTABLE, (allow("com.example.mybankapp", confirm = true) as GrantActionResult.Err).error)
    }

    /** A confirmed row for a blocked-tier app (written before v2.5 or by a corrupted store) never scans. */
    @Test
    fun aConfirmedRowForABlockedTierAppNeverScans() {
        val rows = mapOf(allowedRow(chase, sensitiveConfirmed = true), allowedRow(reddit))
        assertEquals(ForegroundReason.APP_SENSITIVE, decide(obs(chase), rows).reason)
        assertEquals(ForegroundAction.BLOCK, decide(obs(chase), rows).action)
        assertEquals(ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, decide(obs(multiWindow = true, otherVisiblePackages = listOf(chase)), rows).reason)
    }

    @Test
    fun ordinaryAllowsCarryNoConfirmationFlag() {
        val r = allow(reddit, confirm = true) as GrantActionResult.Ok
        assertEquals(StoredAppGrant(Platform.ANDROID, reddit, AppGrantStatus.ALLOWED, AppGrantSource.EXPLICIT_USER_ACTION, now), r.grant)
        assertFalse(ContractJson.json.encodeToString(StoredAppGrant.serializer(), r.grant!!).contains("sensitiveConfirmed"))
        assertEquals(ForegroundAction.SCAN, decide(obs(), r.grants).action)
    }

    @Test
    fun aConfirmationFlagOnANonUserRowNeverWidens() {
        assertEquals(AppGrantStatus.SENSITIVE, resolveGrantStatus(chase, mapOf(allowedRow(chase, AppGrantSource.ONBOARDING, true)), nowMs).status)
        assertEquals(AppGrantStatus.SENSITIVE, resolveGrantStatus(chase, mapOf(allowedRow(chase, AppGrantSource.POLICY, true)), nowMs).status)
        // `sensitiveConfirmed: false` is off-schema (literal true or absent): the row is ignored entirely.
        assertFalse(allowedRow(reddit, sensitiveConfirmed = false).isValid())
        assertEquals(AppGrantStatus.UNKNOWN, resolveGrantStatus(reddit, mapOf(allowedRow(reddit, sensitiveConfirmed = false)), nowMs).status)
    }

    @Test
    fun theConfirmationAlsoGatesASensitiveAppInAnotherSplitScreenWindow() {
        val grants = mapOf(allowedRow(reddit), allowedRow(chase))
        assertEquals(ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, decide(obs(multiWindow = true, otherVisiblePackages = listOf(chase)), grants).reason)
    }

    @Test
    fun aKeyboardOverlayOrSystemWindowOverAnAllowedAppFailsClosed() {
        val grants = mapOf(allowedRow(reddit), allowedRow(youtube))
        val cases = listOf(
            WindowType.INPUT_METHOD to ForegroundReason.WINDOW_INPUT_METHOD,
            WindowType.ACCESSIBILITY_OVERLAY to ForegroundReason.WINDOW_ACCESSIBILITY_OVERLAY,
            WindowType.SYSTEM to ForegroundReason.WINDOW_SYSTEM,
            WindowType.UNKNOWN to ForegroundReason.WINDOW_UNKNOWN,
        )
        for ((type, reason) in cases) {
            val d = decide(obs(otherWindowTypes = listOf(type)), grants)
            assertEquals(ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, reason, null), d)
            assertEquals(ForegroundAction.BLOCK, decide(obs("com.example.newapp", otherWindowTypes = listOf(type))).action)
            assertTrue(transitionInvalidates(decide(obs(), grants), d))
        }
        assertEquals(ForegroundAction.SCAN,
            decide(obs(multiWindow = true, otherVisiblePackages = listOf(youtube), otherWindowTypes = listOf(WindowType.SPLIT_SCREEN_DIVIDER)), grants).action)
        assertEquals(ForegroundReason.WINDOW_SPLIT_SCREEN_DIVIDER, decide(obs(otherWindowTypes = listOf(WindowType.SPLIT_SCREEN_DIVIDER)), grants).reason)
        assertEquals(ForegroundAction.SCAN, decide(obs(otherWindowTypes = emptyList()), grants).action)
    }

    @Test
    fun malformedObservationsFailClosedInsteadOfThrowing() {
        val grants = mapOf(allowedRow(reddit), allowedRow(youtube))
        val invalid = ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.OBSERVATION_INVALID, null)
        assertEquals(invalid, decide(obs(otherVisiblePackages = List(17) { youtube }), grants))
        assertEquals(invalid, decide(obs(otherWindowTypes = listOf(WindowType.APPLICATION)), grants))
        assertEquals(invalid, decide(obs().copy(observedAt = "2026-10-15"), grants))
        assertEquals(invalid, decide(obs().copy(platform = Platform.IOS, observedAt = "bad"), grants))
        // Off-schema JSON from the native bridge never becomes an observation at all (strict decoding).
        val json = ContractJson.json.encodeToString(ForegroundObservation.serializer(), obs())
        assertThrows(SerializationException::class.java) {
            ContractJson.json.decodeFromString(ForegroundObservation.serializer(), json.replace("\"windowType\":\"application\"", "\"windowType\":\"floating\""))
        }
        assertThrows(SerializationException::class.java) {
            ContractJson.json.decodeFromString(ForegroundObservation.serializer(), json.dropLast(1) + ",\"extra\":true}")
        }
        assertThrows(SerializationException::class.java) {
            ContractJson.json.decodeFromString(ForegroundObservation.serializer(), json.replace("\"otherVisiblePackages\":[],", ""))
        }
    }

    @Test
    fun appLabelsCannotRenderBlankOrOverflowThePrompt() {
        val cases = listOf(
            "ㅤﾠ" to "com.example.app", // Hangul fillers only
            "⠀⠀" to "com.example.app", // Braille blank only
            "́̂̃" to "com.example.app", // combining marks only
            "Re\uD800ddit" to "Reddit", // lone surrogate removed
            "ㅤYouTubeㅤ" to "YouTube", // filler hides a name
        )
        for ((label, expected) in cases) assertEquals(label, expected, sanitizeAppLabel(label, "com.example.app"))
        assertEquals("Z" + "̶".repeat(3) + "algo", sanitizeAppLabel("Z" + "̶".repeat(30) + "algo", "x.y"))
        assertEquals("Tiếng Việt", sanitizeAppLabel("Tiếng Việt", "x.y"))
        assertEquals("ภาษาไทย", sanitizeAppLabel("ภาษาไทย", "x.y"))
    }
}
