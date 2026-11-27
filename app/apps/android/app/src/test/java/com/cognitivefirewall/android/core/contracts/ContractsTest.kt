package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/contracts/src/contracts.test.ts plus wire-format checks for the Kotlin mirror. */
class ContractsTest {
    private val json = ContractJson.json

    private val base = ContentEnvelope(
        source = ContentSource.ANDROID_OCR,
        captureSessionId = "sess-1",
        contentId = "c0ffee00c0ffee00c0ffee00",
        text = "Send 0.5 BTC now to double your money in 24 hours.",
        language = "en",
        contentCoverage = ContentCoverage.VISIBLE_TEXT,
        observedAt = "2026-10-15T10:00:00.000Z",
        extraction = ExtractionMeta(extractedAt = "2026-10-15T10:00:00.100Z", method = ExtractionMethod.OCR, qualitySignal = 0.9),
        consentProof = ConsentProof(kind = ConsentProofKind.GLOBAL_CAPTURE, policyVersion = CONSENT_POLICY_VERSION, captureSessionId = "sess-1"),
        redactionCount = 0,
    )

    private val manualEnv = base.copy(
        source = ContentSource.MANUAL_PASTE,
        captureSessionId = null,
        contentCoverage = ContentCoverage.USER_SUPPLIED,
        extraction = base.extraction.copy(method = ExtractionMethod.PASTE),
        consentProof = ConsentProof(kind = ConsentProofKind.MANUAL_SHARE, policyVersion = CONSENT_POLICY_VERSION),
    )

    private fun paths(issues: List<ContractIssue>) = issues.map { it.path }

    @Test
    fun acceptsAGlobalCaptureEnvelopeWithMatchingSessionIds() {
        assertEquals(emptyList<ContractIssue>(), base.validate())
    }

    @Test
    fun globalCaptureRequiresAMatchingSessionId() {
        assertTrue("captureSessionId" in paths(base.copy(captureSessionId = null).validate()))
        val mismatch = base.copy(consentProof = base.consentProof.copy(captureSessionId = "sess-2"))
        assertTrue("consentProof.captureSessionId" in paths(mismatch.validate()))
        assertTrue("consentProof.captureSessionId" in paths(base.copy(consentProof = base.consentProof.copy(captureSessionId = null)).validate()))
    }

    @Test
    fun iosCanNeverClaimPerAppAllowlistConsent() {
        val bad = base.copy(
            source = ContentSource.IOS_GLOBAL_OCR,
            appId = "com.example",
            consentProof = ConsentProof(kind = ConsentProofKind.ANDROID_APP_ALLOWLIST, policyVersion = "x"),
        )
        val p = paths(bad.validate())
        assertTrue(p.toString(), "consentProof.kind" in p)
        assertTrue(p.toString(), "source" in p)
    }

    @Test
    fun androidAllowlistConsentRequiresAVerifiedAppId() {
        val bad = base.copy(captureSessionId = null, consentProof = ConsentProof(kind = ConsentProofKind.ANDROID_APP_ALLOWLIST, policyVersion = "x"))
        assertTrue("appId" in paths(bad.validate()))
        val ok = bad.copy(source = ContentSource.ANDROID_ACCESSIBILITY, appId = "com.reddit.frontpage",
            extraction = bad.extraction.copy(method = ExtractionMethod.ACCESSIBILITY_TEXT))
        assertEquals(emptyList<ContractIssue>(), ok.validate())
    }

    @Test
    fun manualShareMustBeUserSupplied() {
        assertEquals(emptyList<ContractIssue>(), manualEnv.validate())
        assertTrue("contentCoverage" in paths(manualEnv.copy(contentCoverage = ContentCoverage.VISIBLE_TEXT).validate()))
    }

    @Test
    fun envelopeFieldConstraints() {
        assertTrue("contentId" in paths(base.copy(contentId = "short").validate()))
        assertTrue("text" in paths(base.copy(text = "").validate()))
        assertTrue("text" in paths(base.copy(text = "x".repeat(MAX_ENVELOPE_TEXT_CHARS + 1)).validate()))
        assertTrue("language" in paths(base.copy(language = "EN").validate()))
        assertTrue("observedAt" in paths(base.copy(observedAt = "2026-10-15 10:00").validate()))
        assertTrue("extraction.qualitySignal" in paths(base.copy(extraction = base.extraction.copy(qualitySignal = Double.NaN)).validate()))
        assertTrue("redactionCount" in paths(base.copy(redactionCount = -1).validate()))
    }

    @Test
    fun envelopeToStringNeverContainsScreenText() {
        assertFalse(base.toString().contains("BTC"))
    }

    @Test
    fun unknownFieldsAreRejectedNoSilentPermissionUpgrades() {
        val encoded = json.encodeToJsonElement(ContentEnvelope.serializer(), base).jsonObject
        val withRawFrame = kotlinx.serialization.json.JsonObject(encoded + ("rawFrame" to kotlinx.serialization.json.JsonPrimitive("AAAA")))
        assertThrows(SerializationException::class.java) { json.decodeFromString(ContentEnvelope.serializer(), withRawFrame.toString()) }
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(ProtectionEvent.serializer(), """{"type":"WAKE_TRIGGER","source":"ios_app_intent","intent":"prepare","text":"x"}""")
        }
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(ProtectionEvent.serializer(), """{"type":"MODE_SELECTED","mode":"unselected"}""")
        }
    }

    @Test
    fun envelopeWireFormatOmitsOptionalFieldsAndKeepsSchemaKeyOrder() {
        assertEquals(
            """{"source":"manual_paste","contentId":"c0ffee00c0ffee00c0ffee00","text":"Send 0.5 BTC now to double your money in 24 hours.",""" +
                """"language":"en","contentCoverage":"user_supplied","observedAt":"2026-10-15T10:00:00.000Z",""" +
                """"extraction":{"extractedAt":"2026-10-15T10:00:00.100Z","method":"paste","qualitySignal":0.9},""" +
                """"consentProof":{"kind":"manual_share","policyVersion":"consent-2026-11-21.v6"},"redactionCount":0}""",
            json.encodeToString(ContentEnvelope.serializer(), manualEnv),
        )
        val roundTrip = ContractJson.decodeValidated(ContentEnvelope.serializer(), json.encodeToString(ContentEnvelope.serializer(), base)) { it.validate() }
        assertEquals(base, roundTrip)
    }

    @Test
    fun apiRequestRoutingByConsentKind() {
        assertTrue(QuickScanRequest("req-00001", UiLocale.EN_US, manualEnv).validate().isNotEmpty())
        assertTrue(ManualAnalyzeRequest("req-00001", UiLocale.EN_US, base).validate().isNotEmpty())
        assertEquals(emptyList<ContractIssue>(), ManualAnalyzeRequest("req-00001", UiLocale.ZH_CN, manualEnv).validate())
        assertEquals(emptyList<ContractIssue>(), QuickScanRequest("req-00001", UiLocale.EN_US, base).validate())
        assertTrue(QuickScanRequest("bad id!", UiLocale.EN_US, base).validate().isNotEmpty())
        assertEquals(
            """{"clientRequestId":"req-00001","locale":"zh-CN","envelope":""" + json.encodeToString(ContentEnvelope.serializer(), manualEnv) + "}",
            json.encodeToString(ManualAnalyzeRequest.serializer(), ManualAnalyzeRequest("req-00001", UiLocale.ZH_CN, manualEnv)),
        )
    }

    @Test
    fun apiHeadersMatchTheProxy() {
        assertEquals("authorization", ApiHeaders.AUTHORIZATION)
        assertEquals("x-cf-install-id", ApiHeaders.INSTALL_ID)
        assertEquals("x-cf-nonce", ApiHeaders.NONCE)
        assertEquals("x-cf-timestamp", ApiHeaders.TIMESTAMP)
        assertEquals(300_000L, REPLAY_WINDOW_MS)
        assertTrue(isValidInstallId("fake-install-0001"))
        assertFalse(isValidInstallId("short"))
    }

    private val okRisk = PreliminaryRisk(
        suspicionScore = 86,
        categories = listOf(RiskCategory.GUARANTEED_INVESTMENT),
        reasonCodes = listOf(ReasonCode.PROMISES_GUARANTEED_RETURNS),
        reasons = listOf("Promises guaranteed returns"),
        abstained = false,
        abstainReason = null,
        alertKind = AlertKind.POSSIBLE_SCAM,
        modelId = "jev-1.13.0",
        rubricVersion = "r1",
        modelConfidence = 0.8,
        levelProbabilities = null,
        elapsedMs = 420,
        contentKind = ContentKind.FACTUAL_CLAIM,
        evidenceGapScore = 72,
        signals = listOf(EpistemicSignal.UNSOURCED_CLAIM),
        selfQuestions = listOf("Where does this number come from?"),
        topic = Topic.ECONOMY_FINANCE,
        nudgeTier = NudgeTier.SCAM_ALERT,
    )

    @Test
    fun preliminaryRiskRefinements() {
        assertEquals(emptyList<ContractIssue>(), okRisk.validate())
        val abstainedWithZero = okRisk.copy(abstained = true, abstainReason = AbstainReason.INSUFFICIENT_TEXT, suspicionScore = 0)
        assertTrue("suspicionScore" in paths(abstainedWithZero.validate()))
        assertTrue("notFactChecked" in paths(okRisk.copy(notFactChecked = false).validate()))
        assertTrue("abstained" in paths(okRisk.copy(suspicionScore = null).validate()))
        assertTrue("reasons" in paths(okRisk.copy(reasons = emptyList()).validate()))
    }

    /** v2.5 PreliminaryRiskSchema superRefine (packages/contracts/src/risk.ts). */
    @Test
    fun preliminaryRiskEpistemicRefinements() {
        val abstained = okRisk.copy(
            suspicionScore = null, abstained = true, abstainReason = AbstainReason.INSUFFICIENT_TEXT, alertKind = null,
            contentKind = null, evidenceGapScore = null, signals = emptyList(), selfQuestions = emptyList(), topic = null, nudgeTier = NudgeTier.NONE,
        )
        assertEquals(emptyList<ContractIssue>(), abstained.validate())
        assertTrue("evidenceGapScore" in paths(abstained.copy(evidenceGapScore = 10).validate()))
        assertTrue("nudgeTier" in paths(abstained.copy(nudgeTier = NudgeTier.EPISTEMIC_NUDGE).validate()))
        assertTrue("signals" in paths(okRisk.copy(signals = listOf(EpistemicSignal.CAUSAL_LEAP, EpistemicSignal.CAUSAL_LEAP), selfQuestions = listOf("a", "b")).validate()))
        assertTrue("selfQuestions" in paths(okRisk.copy(selfQuestions = emptyList()).validate()))
        assertTrue("nudgeTier" in paths(okRisk.copy(alertKind = AlertKind.POTENTIALLY_MISLEADING).validate()))
        assertTrue("nudgeTier" in paths(okRisk.copy(nudgeTier = NudgeTier.EPISTEMIC_NUDGE, signals = emptyList(), selfQuestions = emptyList()).validate()))
        assertTrue("nudgeTier" in paths(okRisk.copy(nudgeTier = NudgeTier.OPINION_LABEL).validate()))
        val opinion = okRisk.copy(
            nudgeTier = NudgeTier.OPINION_LABEL, contentKind = ContentKind.OPINION_OR_COMMENTARY,
            evidenceGapScore = null, signals = emptyList(), selfQuestions = emptyList(),
        )
        assertEquals(emptyList<ContractIssue>(), opinion.validate())
        assertTrue("contentKind" in paths(opinion.copy(evidenceGapScore = 40).validate()))
        assertTrue("contentKind" in paths(okRisk.copy(contentKind = ContentKind.NO_CLAIM).validate()))
        assertTrue("evidenceGapScore" in paths(okRisk.copy(evidenceGapScore = 101).validate()))
    }

    @Test
    fun preliminaryRiskWireFormatAlwaysCarriesNotFactCheckedAndExplicitNulls() {
        val encoded = json.encodeToString(PreliminaryRisk.serializer(), okRisk.copy(modelConfidence = 1.0))
        assertEquals(
            """{"suspicionScore":86,"categories":["guaranteed_investment"],"reasonCodes":["promises_guaranteed_returns"],""" +
                """"reasons":["Promises guaranteed returns"],"abstained":false,"abstainReason":null,"alertKind":"possible_scam",""" +
                """"notFactChecked":true,"modelId":"jev-1.13.0","rubricVersion":"r1","modelConfidence":1,"levelProbabilities":null,"elapsedMs":420,""" +
                """"contentKind":"factual_claim","evidenceGapScore":72,"signals":["unsourced_claim"],""" +
                """"selfQuestions":["Where does this number come from?"],"topic":"economy_finance","nudgeTier":"scam_alert"}""",
            encoded,
        )
        val tsShaped = """{"suspicionScore":null,"possibleHarmScore":null,"categories":[],"reasonCodes":["insufficient_text"],""" +
            """"reasons":["Not enough text"],"abstained":true,"abstainReason":"insufficient_text","alertKind":null,"notFactChecked":true,""" +
            """"modelId":"mock-1","rubricVersion":"r1","modelConfidence":null,"levelProbabilities":{"0":0.25,"1":7.5e-7},"elapsedMs":3,""" +
            """"contentKind":null,"evidenceGapScore":null,"signals":[],"selfQuestions":[],"topic":null,"nudgeTier":"none"}"""
        val decoded = ContractJson.decodeValidated(PreliminaryRisk.serializer(), tsShaped) { it.validate() }
        assertEquals(7.5e-7, decoded.levelProbabilities!!.getValue("1"), 0.0)
        assertTrue(json.encodeToString(PreliminaryRisk.serializer(), decoded).contains(""""levelProbabilities":{"0":0.25,"1":7.5e-7}"""))
    }

    @Test
    fun analyzeAndHealthResponsesDecodeFromProxyShapedJson() {
        val response = """{"requestId":"r-1","clientRequestId":"req-00001","contentId":"c0ffee00c0ffee00c0ffee00","captureSessionId":null,""" +
            """"risk":${json.encodeToString(PreliminaryRisk.serializer(), okRisk)},""" +
            """"usage":{"inputTokens":120,"outputTokens":0,"estimatedCostUsd":0.00000504,"priceSource":"config"},"contractVersion":"2.4.0"}"""
        val decoded = ContractJson.decodeValidated(AnalyzeResponse.serializer(), response) { it.validate() }
        assertEquals(5.04e-6, decoded.usage.estimatedCostUsd!!, 0.0)
        assertTrue(json.encodeToString(AnalyzeResponse.serializer(), decoded).contains(""""estimatedCostUsd":0.00000504"""))
        val health = json.decodeFromString(
            HealthResponse.serializer(),
            """{"status":"ok","provider":"mock","modelId":"mock-1","rubricVersion":"r1","contractVersion":"2.4.0","providerConfigured":false}""",
        )
        assertEquals(HealthProvider.MOCK, health.provider)
        val err = json.decodeFromString(ApiError.serializer(), """{"error":{"code":"replay_detected","message":"nonce reused"}}""")
        assertEquals(ApiErrorCode.REPLAY_DETECTED, err.error.code)
    }

    @Test
    fun eventsAndEffectsUseTheTypeDiscriminatorFirst() {
        assertEquals(
            """{"type":"OS_CONSENT_GRANTED","captureSessionId":"fake-a","authorization":"android_media_projection"}""",
            json.encodeToString(ProtectionEvent.serializer(), ProtectionEvent.OsConsentGranted("fake-a", SessionAuthorization.ANDROID_MEDIA_PROJECTION)),
        )
        assertEquals("""{"type":"DISCLOSURE_REVOKED"}""", json.encodeToString(ProtectionEvent.serializer(), ProtectionEvent.DisclosureRevoked))
        assertEquals("""{"type":"INVALIDATE_PENDING","epoch":3}""", json.encodeToString(ProtectionEffect.serializer(), ProtectionEffect.InvalidatePending(3)))
        assertEquals(ProtectionEvent.OsConsentDenied, json.decodeFromString(ProtectionEvent.serializer(), """{"type":"OS_CONSENT_DENIED"}"""))
        assertThrows(SerializationException::class.java) { json.decodeFromString(ProtectionEvent.serializer(), """{"reason":"cold_start"}""") }
    }

    @Test
    fun eventValidationMirrorsZodConstraints() {
        assertTrue(ProtectionEvent.AlertThresholdSet(101).validate().isNotEmpty())
        assertTrue(ProtectionEvent.DisclosureAccepted("").validate().isNotEmpty())
        assertTrue(ProtectionEvent.OsSessionRestored("").validate().isNotEmpty())
        assertEquals(emptyList<ContractIssue>(), ProtectionEvent.AlertThresholdSet(0).validate())
    }

    @Test
    fun jsNumberFormattingMatchesJavaScript() {
        val cases = mapOf(
            0.0 to "0", -0.0 to "0", 1.0 to "1", -3.0 to "-3", 0.5 to "0.5", 0.1 to "0.1", 0.9 to "0.9", 100.0 to "100",
            1.5e-7 to "1.5e-7", 5.04e-6 to "0.00000504", 1e-7 to "1e-7", 12345678.5 to "12345678.5", 1e20 to "100000000000000000000",
            1e21 to "1e+21", 1.25e22 to "1.25e+22", 123.456 to "123.456", 4.2e-8 to "4.2e-8",
        )
        for ((value, expected) in cases) assertEquals(value.toString(), expected, formatJsNumber(value))
        // Expected strings produced by `node -e "x.toString()"` for the same doubles.
        val fromNode = listOf(
            1.25e22 to "1.25e+22", 4.9e-324 to "5e-324", Double.MAX_VALUE to "1.7976931348623157e+308",
            Math.pow(2.0, -44.0) to "5.684341886080802e-14", 0.1 + 0.2 to "0.30000000000000004", 1.0 / 3 to "0.3333333333333333",
            123e-20 to "1.23e-18", 9007199254740993.0 to "9007199254740992", 4.35 to "4.35", 0.000001 to "0.000001",
            2.2250738585072014e-308 to "2.2250738585072014e-308", 1e23 to "1e+23", 9.999999999999999e22 to "1e+23", 5e-7 to "5e-7",
            123456789012345680000.0 to "123456789012345680000", 2.0 / 3 to "0.6666666666666666", Math.pow(2.0, 63.0) to "9223372036854776000",
        )
        for ((value, expected) in fromNode) assertEquals(value.toString(), expected, formatJsNumber(value))
        // Random doubles: the output always parses back to the identical value.
        val rng = java.util.Random(42)
        repeat(20_000) {
            val d = java.lang.Double.longBitsToDouble(rng.nextLong())
            if (!d.isFinite()) return@repeat
            val s = formatJsNumber(d)
            assertEquals(s, d, s.toDouble(), 0.0)
        }
    }

    @Test
    fun isoTimeMatchesZodAndDateParse() {
        assertTrue(IsoTime.isDateTimeWithOffset("2026-10-15T12:00:00.000Z"))
        assertTrue(IsoTime.isDateTimeWithOffset("2026-10-15T12:00:00+05:30"))
        assertTrue(IsoTime.isDateTimeWithOffset("2024-02-29T00:00:00Z"))
        assertFalse(IsoTime.isDateTimeWithOffset("2026-02-29T00:00:00Z"))
        assertFalse(IsoTime.isDateTimeWithOffset("2026-10-15T12:00Z")) // zod requires seconds
        assertFalse(IsoTime.isDateTimeWithOffset("2026-10-15T12:00:00"))
        assertFalse(IsoTime.isDateTimeWithOffset("2026-10-15T12:00:00Z\n"))
        // Values from `node -e "Date.parse(...)"`
        assertEquals(1792065600000L, IsoTime.parseMillis("2026-10-15T12:00:00.000Z"))
        assertEquals(1792065600000L, IsoTime.parseMillis("2026-10-15T12:00:00.0005Z"))
        assertEquals(1792065600123L, IsoTime.parseMillis("2026-10-15T12:00:00.123456789123Z"))
        assertEquals(1792045800000L, IsoTime.parseMillis("2026-10-15T12:00:00+05:30"))
        assertEquals(1792022400000L, IsoTime.parseMillis("2026-10-15"))
        assertEquals(null, IsoTime.parseMillis("yesterday"))
        assertEquals(null, IsoTime.parseMillis("2026-02-30T00:00:00Z")) // V8 rolls over; we fail closed
        assertEquals("2026-10-15T12:00:00.000Z", IsoTime.formatMillis(1792065600000L))
    }

    @Test
    fun snapshotValidation() {
        val s = com.cognitivefirewall.android.core.session.initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.SUPPORTED)
        assertEquals(emptyList<ContractIssue>(), s.validate())
        assertTrue(s.copy(disclosureAcceptedVersion = "").validate().isNotEmpty())
        assertTrue(s.copy(settings = s.settings.copy(alertThreshold = 101)).validate().isNotEmpty())
    }

    @Test
    fun appGrantValidation() {
        val g = AppGrant(Platform.ANDROID, "com.reddit.frontpage", AppGrantStatus.ALLOWED, AppGrantSource.EXPLICIT_USER_ACTION, "2026-10-15T12:00:00.000Z")
        assertTrue(g.isValid())
        assertFalse(g.copy(updatedAt = "yesterday").isValid())
        assertFalse(g.copy(appId = "").isValid())
    }
}
