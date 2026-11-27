package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the v2.5 additions to packages/contracts/src/contracts.test.ts: nudge preferences, the reading digest
 * summary, PersistedProtectionState, the always-on events, `no_claim`, `platform_unsupported` and the
 * Android-only client platforms. Decoding is the strict protocol Json (unknown keys are errors) plus validate().
 */
class V25ContractsTest {
    @Test
    fun requestTextBudgetsRequireExplicitV251AndRetainLegacyWireShape() {
        val envelope = ContractJson.json.decodeFromString(ContentEnvelope.serializer(), """{
            "source":"android_ocr","captureSessionId":"sess-1","contentId":"c0ffee00c0ffee00c0ffee00",
            "text":"sample","contentCoverage":"visible_text","observedAt":"2026-10-15T10:00:00.000Z",
            "extraction":{"extractedAt":"2026-10-15T10:00:00.000Z","method":"ocr","qualitySignal":1},
            "consentProof":{"kind":"global_capture","policyVersion":"consent-old","captureSessionId":"sess-1"},"redactionCount":0
        }""")
        val manual = envelope.copy(source = ContentSource.MANUAL_PASTE, captureSessionId = null,
            contentCoverage = ContentCoverage.USER_SUPPLIED,
            consentProof = ConsentProof(ConsentProofKind.MANUAL_SHARE, "consent-old"))
        assertNull(requestBudgetVersion(envelope.copy(text = "文".repeat(2000))))
        assertEquals(CONTRACT_VERSION, requestBudgetVersion(envelope.copy(text = "文".repeat(2001))))
        for (version in listOf(null, "2.5.0", CONTRACT_VERSION)) {
            val cap = if (version == CONTRACT_VERSION) 4000 else 2000
            val quick = QuickScanRequest("req-00001", UiLocale.EN_US, envelope.copy(text = "文".repeat(cap)), version)
            val explicit = ManualAnalyzeRequest("req-00001", UiLocale.EN_US, manual.copy(text = "文".repeat(cap)), version)
            assertTrue(quick.validate().isEmpty())
            assertTrue(explicit.validate().isEmpty())
            assertFalse(quick.copy(envelope = quick.envelope.copy(text = quick.envelope.text + "字")).validate().isEmpty())
            assertFalse(explicit.copy(envelope = explicit.envelope.copy(text = explicit.envelope.text + "字")).validate().isEmpty())
            val wire = ContractJson.json.encodeToString(QuickScanRequest.serializer(), quick)
            assertEquals(version != null, wire.contains("\"contractVersion\""))
            assertEquals(quick, ContractJson.json.decodeFromString(QuickScanRequest.serializer(), wire))
        }
        assertFalse(QuickScanRequest("req-00001", UiLocale.EN_US, envelope, "2.6.0").validate().isEmpty())
        assertFalse(ManualAnalyzeRequest("req-00001", UiLocale.EN_US, manual, "2.6.0").validate().isEmpty())
        assertFalse(QuickScanRequest("req-00001", UiLocale.EN_US, manual, CONTRACT_VERSION).validate().isEmpty())
        assertFalse(ManualAnalyzeRequest("req-00001", UiLocale.EN_US, envelope, CONTRACT_VERSION).validate().isEmpty())
    }

    private fun <T> parses(serializer: KSerializer<T>, json: String, validate: (T) -> List<ContractIssue> = { emptyList() }): Boolean =
        try {
            validate(ContractJson.json.decodeFromString(serializer, json)).isEmpty()
        } catch (_: SerializationException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    private fun p0() = NudgePreferences.serializer()

    @Test
    fun nudgePreferencesDefaultsAreStrictAndBounded() {
        assertEquals(NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = false, nudgeThreshold = 75), DEFAULT_NUDGE_PREFERENCES)
        // zod `.default()`: a missing key decodes to its default; every field is always encoded.
        assertEquals(DEFAULT_NUDGE_PREFERENCES, ContractJson.json.decodeFromString(NudgePreferences.serializer(), "{}"))
        assertEquals(
            """{"instantNudges":true,"readingDigest":true,"overlayLabels":false,"nudgeThreshold":75""" +
                ""","enabledTopics":["politics_government","international","economy_finance","health_medicine","science_technology",""" +
                """"society_public_safety","environment","culture_entertainment","sports","personal_life","other"],"opinionLabels":true}""",
            ContractJson.json.encodeToString(NudgePreferences.serializer(), DEFAULT_NUDGE_PREFERENCES),
        )
        // Unique known topic codes only (an empty list is valid: scam warnings only).
        assertTrue(parses(p0(), """{"enabledTopics":[]}""") { it.validate() })
        assertFalse(parses(p0(), """{"enabledTopics":["sports","sports"]}""") { it.validate() })
        assertFalse(parses(p0(), """{"enabledTopics":["celebrity_gossip"]}""") { it.validate() })
        assertFalse(parses(p0(), """{"opinionLabels":"yes"}""") { it.validate() })
        val p = NudgePreferences.serializer()
        assertFalse(parses(p, """{"nudgeThreshold":101}""") { it.validate() })
        assertFalse(parses(p, """{"nudgeThreshold":59.5}""") { it.validate() })
        assertFalse(parses(p, """{"stanceFilter":"left"}""") { it.validate() })
        assertTrue(parses(p, """{"nudgeThreshold":0,"overlayLabels":true}""") { it.validate() })
        val on = DEFAULT_NUDGE_PREFERENCES.copy(overlayLabels = true)
        assertTrue(nudgePreferencesForPlatform(on, Platform.ANDROID).overlayLabels)
        assertFalse(nudgePreferencesForPlatform(on, Platform.IOS).overlayLabels)
        assertEquals(NudgeRateLimit(minIntervalMs = 120_000, maxPerHour = 10), DEFAULT_NUDGE_RATE_LIMIT)
    }

    private val digest = """{"periodStart":"2026-10-16T00:00:00+08:00","periodEnd":"2026-10-17T00:00:00+08:00","itemsAnalyzed":40,""" +
        """"nudges":6,"scamAlerts":1,"opinionLabels":9,"bySignal":{"unsourced_claim":4,"emotional_over_evidence":3},""" +
        """"byTopic":{"health_medicine":4,"other":2},"bySourceLabel":{"android:com.example.reader":5,"manual":1},""" +
        """"contentKindCounts":{"factual_claim":20,"opinion_or_commentary":12,"no_claim":8}}"""

    private fun digestWith(key: String, value: String): String {
        val tree = ContractJson.json.parseToJsonElement(digest) as kotlinx.serialization.json.JsonObject
        return kotlinx.serialization.json.JsonObject(tree + (key to ContractJson.json.parseToJsonElement(value))).toString()
    }

    private fun digestParses(json: String) = parses(DigestSummary.serializer(), json) { it.validate() }

    @Test
    fun digestSummaryIsCountsOnlyAndConsistent() {
        assertTrue(digestParses(digest))
        assertEquals(digest, ContractJson.json.encodeToString(DigestSummary.serializer(), ContractJson.json.decodeFromString(DigestSummary.serializer(), digest)))
        // No free-text slot.
        assertFalse(digestParses(digestWith("note", "\"x\"")))
        assertFalse(digestParses(digestWith("bySourceLabel", """{"Example Bank balance screen":1}""")))
        assertFalse(digestParses(digestWith("bySignal", """{"Where does this number come from?":1}""")))
        assertFalse(digestParses(digestWith("byTopic", """{"left_wing":1}""")))
        // Internally consistent counts.
        assertFalse(digestParses(digestWith("periodEnd", "\"2026-10-16T00:00:00+08:00\"")))
        assertFalse(digestParses(digestWith("itemsAnalyzed", "10")))
        assertFalse(digestParses(digestWith("bySignal", """{"unsourced_claim":7}""")))
        assertFalse(digestParses(digestWith("byTopic", """{"other":7}""")))
        assertFalse(digestParses(digestWith("bySourceLabel", """{"manual":7}""")))
        assertFalse(digestParses(digestWith("contentKindCounts", """{"factual_claim":41}""")))
        assertFalse(digestParses(digestWith("nudges", "-1")))
        // iOS digests never name an app.
        assertTrue(digestParses(digestWith("bySourceLabel", """{"ios_global_screen":5,"share":1}""")))
        assertFalse(digestParses(digestWith("bySourceLabel", """{"ios:com.example.reader":1}""")))
    }

    @Test
    fun persistedProtectionStateIsExactlyWhatPersistSettingsStores() {
        val persisted = """{"mode":"global_protection","disclosureAcceptedVersion":"$CONSENT_POLICY_VERSION","selectiveApps":true,""" +
            """"lastUserAction":"stop","settings":{"autoScan":true,"automaticAlerts":true,"alertThreshold":80,"alwaysOn":true}}"""
        val s = PersistedProtectionState.serializer()
        assertEquals(persisted, ContractJson.json.encodeToString(s, ContractJson.json.decodeFromString(s, persisted)))
        assertFalse(parses(s, persisted.dropLast(1) + ""","session":{"state":"active"}}"""))
        assertFalse(parses(s, persisted.dropLast(1) + ""","globalCapability":"supported"}"""))
        assertFalse(parses(s, persisted.replace("\"stop\"", "\"resume\"")))
        assertFalse(parses(s, persisted.replace(""","alwaysOn":true""", "")))
        assertEquals(listOf("start", "pause", "stop"), UserProtectionAction.entries.map { it.wireName() })
    }

    @Test
    fun alwaysOnEventsCarryOnlyAPlatformMintedSessionId() {
        val e = ProtectionEvent.serializer()
        fun ok(json: String) = parses(e, json) { it.validate() }
        assertTrue(ok("""{"type":"ACCESSIBILITY_SERVICE_AVAILABLE","captureSessionId":"fake-id"}"""))
        assertFalse(ok("""{"type":"ACCESSIBILITY_SERVICE_AVAILABLE"}"""))
        assertFalse(ok("""{"type":"ACCESSIBILITY_SERVICE_AVAILABLE","captureSessionId":""}"""))
        assertFalse(ok("""{"type":"ACCESSIBILITY_SERVICE_AVAILABLE","captureSessionId":"fake-id","packageName":"com.x.y"}"""))
        assertTrue(ok("""{"type":"ACCESSIBILITY_SERVICE_LOST"}"""))
        assertTrue(ok("""{"type":"ALWAYS_ON_SET","enabled":true}"""))
        assertTrue(ok("""{"type":"APP_LAUNCHED","reason":"os_reboot"}"""))
        assertTrue(ok("""{"type":"APP_LAUNCHED","reason":"os_reboot","accessibilityService":{"captureSessionId":"fake-id"}}"""))
        assertFalse(ok("""{"type":"APP_LAUNCHED","reason":"os_reboot","accessibilityService":{}}"""))
        assertFalse(ok("""{"type":"APP_LAUNCHED","reason":"os_reboot","accessibilityService":{"captureSessionId":"fake-id","text":"x"}}"""))
        // The optional report is omitted on the wire when absent (TS `undefined`).
        assertEquals("""{"type":"APP_LAUNCHED","reason":"cold_start"}""", ContractJson.json.encodeToString(e, ProtectionEvent.AppLaunched(LaunchReason.COLD_START)))
        assertEquals("""{"type":"SHOW_RECONSENT_PROMPT"}""", ContractJson.json.encodeToString(ProtectionEffect.serializer(), ProtectionEffect.ShowReconsentPrompt))
        assertEquals("always_on_android_only", RejectionReason.ALWAYS_ON_ANDROID_ONLY.wireName())
        assertEquals(listOf(SessionAuthorization.ANDROID_ACCESSIBILITY, SessionAuthorization.ANDROID_MEDIA_PROJECTION), sessionAuthorizationsFor(Platform.ANDROID))
        assertEquals(listOf(SessionAuthorization.IOS_SCREEN_CAPTURE_KIT), sessionAuthorizationsFor(Platform.IOS))
    }

    @Test
    fun noClaimAndPlatformUnsupportedAreAppendedLastAndServersAreAndroidOnly() {
        assertEquals(ReasonCode.NO_CLAIM, ReasonCode.entries.last())
        assertEquals("no_claim", ReasonCode.NO_CLAIM.wireName())
        assertEquals(AbstainReason.NO_CLAIM, AbstainReason.entries.last())
        assertEquals("no_claim", AbstainReason.NO_CLAIM.wireName())
        assertEquals(ApiErrorCode.PLATFORM_UNSUPPORTED, ApiErrorCode.entries.last())
        assertEquals("platform_unsupported", ApiErrorCode.PLATFORM_UNSUPPORTED.wireName())
        assertEquals(listOf(Platform.ANDROID), SUPPORTED_CLIENT_PLATFORMS)
        assertTrue(isSupportedClientPlatform("android"))
        assertFalse(isSupportedClientPlatform("ios"))
        val platforms = ContentSource.entries.associate { it.wireName() to contentSourcePlatform(it) }
        assertEquals(
            mapOf(
                "android_accessibility" to Platform.ANDROID,
                "android_ocr" to Platform.ANDROID,
                "android_share" to Platform.ANDROID,
                "ios_global_ocr" to Platform.IOS,
                "ios_share" to Platform.IOS,
                "ios_manual_ocr" to Platform.IOS,
                "manual_paste" to null,
            ),
            platforms,
        )
        assertNull(contentSourcePlatform(ContentSource.MANUAL_PASTE))
        assertEquals("2.5.1", CONTRACT_VERSION)
        assertEquals("evidence-gap-rubric-2026-10-16.v3", RUBRIC_VERSION)
        assertEquals("consent-2026-11-21.v6", CONSENT_POLICY_VERSION)
        // Same as TS: nudge 75 on factual and mixed claims, scam 80; the factual-claims-only rule is an option, off.
        assertEquals(75, DEFAULT_NUDGE_THRESHOLD)
        assertEquals(80, DEFAULT_ALERT_THRESHOLD)
        assertEquals(setOf(ContentKind.FACTUAL_CLAIM, ContentKind.MIXED), NUDGE_CONTENT_KINDS)
        assertEquals(EVIDENCE_GAP_CONTENT_KINDS, NUDGE_CONTENT_KINDS)
        assertFalse(DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY)
        assertEquals(setOf(ContentKind.FACTUAL_CLAIM), FACTUAL_ONLY_NUDGE_CONTENT_KINDS)
        assertTrue(NUDGE_CONTENT_KINDS.containsAll(FACTUAL_ONLY_NUDGE_CONTENT_KINDS))
    }
}
