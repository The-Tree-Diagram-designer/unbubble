package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureMethod

import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.platform.accessibility.RestrictedSettings
import com.cognitivefirewall.android.platform.wake.WakeRateLimiter
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DataLayerTest {
    private val now = IsoTime.formatMillis(1_760_000_000_000L)

    @Test
    fun persistedProtectionCodecFailsClosed() {
        assertNull(PersistedProtectionCodec.decode(PersistedProtectionCodec.Raw(null, null, null, null, null, null)))
        val corrupted = PersistedProtectionCodec.decode(PersistedProtectionCodec.Raw("global_everything", "", true, null, null, 900))!!
        assertEquals(PrivacyMode.UNSELECTED, corrupted.mode)
        assertNull(corrupted.disclosureAcceptedVersion)
        assertEquals(80, corrupted.settings.alertThreshold)
        assertTrue(corrupted.settings.autoScan)
        // A pre-v2.5 store (no always-on, no last user action): always-on stays off, nothing recorded.
        assertFalse(corrupted.settings.alwaysOn)
        assertNull(corrupted.lastUserAction)
        for (last in listOf(null) + com.cognitivefirewall.android.core.contracts.UserProtectionAction.entries) {
            for (alwaysOn in listOf(false, true)) {
                val value = PersistedProtection(PrivacyMode.GLOBAL_PROTECTION, "consent-x", true, ProtectionSettings(false, true, 42, alwaysOn), last)
                assertEquals(value, PersistedProtectionCodec.decode(PersistedProtectionCodec.encode(value)))
            }
        }
        // An unreadable last user action fails closed as a user Stop (it can only block an auto-start).
        val unknown = PersistedProtectionCodec.decode(PersistedProtectionCodec.Raw("global_protection", "consent-x", true, true, true, 80, true, "resume?"))!!
        assertEquals(com.cognitivefirewall.android.core.contracts.UserProtectionAction.STOP, unknown.lastUserAction)
        assertEquals("start", PersistedProtectionCodec.encode(unknown.copy(lastUserAction = com.cognitivefirewall.android.core.contracts.UserProtectionAction.START)).lastUserAction)
    }

    @Test
    fun grantCodecDropsCorruptedRowsAndFiles() {
        val g = mapOf(
            "com.example.video" to com.cognitivefirewall.android.core.gating.StoredAppGrant(
                com.cognitivefirewall.android.core.contracts.Platform.ANDROID,
                "com.example.video",
                AppGrantStatus.ALLOWED,
                AppGrantSource.EXPLICIT_USER_ACTION,
                now,
            ),
        )
        assertEquals(g, GrantCodec.decodeGrants(GrantCodec.encodeGrants(g)))
        assertEquals(emptyMap<String, Any>(), GrantCodec.decodeGrants("{not json"))
        assertEquals(emptyMap<String, Any>(), GrantCodec.decodeGrants("[]"))
        val oneBad = "{\"com.example.video\":{\"platform\":\"android\",\"appId\":\"com.example.video\",\"status\":\"allowed\",\"source\":\"explicit_user_action\",\"updatedAt\":\"$now\"}," +
            "\"com.example.x\":{\"platform\":\"android\",\"status\":\"allowed\"}}"
        assertEquals(setOf("com.example.video"), GrantCodec.decodeGrants(oneBad).keys)
        val history = listOf(PromptRecord("com.example.video", now))
        assertEquals(history, GrantCodec.decodeHistory(GrantCodec.encodeHistory(history)))
        assertEquals(emptyList<PromptRecord>(), GrantCodec.decodeHistory("garbage"))
    }

    private class MemoryGrants(var stored: Pair<GrantMap, List<PromptRecord>> = emptyMap<String, com.cognitivefirewall.android.core.gating.StoredAppGrant>() to emptyList()) : GrantPersistence {
        var saves = 0

        override suspend fun load() = stored

        override suspend fun save(grants: GrantMap, history: List<PromptRecord>) {
            saves++
            stored = grants to history
        }
    }

    @Test
    fun grantStoreRefusesWritesBeforeLoadThenPersists() = runTest {
        val existing = GrantCodec.decodeGrants(
            "{\"com.example.news\":{\"platform\":\"android\",\"appId\":\"com.example.news\",\"status\":\"denied\",\"source\":\"explicit_user_action\",\"updatedAt\":\"$now\"}}",
        )
        val persistence = MemoryGrants(existing to emptyList())
        val store = GrantStore(persistence, backgroundScope)
        val allow = GrantActionRequest("com.example.video", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION)
        assertNull(store.applyAction(allow, now))
        store.recordPromptShown("com.example.video", now)
        runCurrent()
        assertEquals(0, persistence.saves)

        store.load()
        assertTrue(store.applyAction(allow, now) is GrantActionResult.Ok)
        store.recordPromptShown("com.example.video", now)
        runCurrent()
        assertEquals(setOf("com.example.news", "com.example.video"), persistence.stored.first.keys)
        assertEquals(1, persistence.stored.second.size)
        // WARN-tier packages are never allowed without explicit confirmation.
        val messenger = store.applyAction(GrantActionRequest("com.whatsapp", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION), now)
        assertTrue(messenger is GrantActionResult.Err)
        val confirmed = store.applyAction(GrantActionRequest("com.whatsapp", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = true), now)
        assertTrue(confirmed is GrantActionResult.Ok)
        // BLOCKED-tier packages are never allowed, confirmed or not, and nothing is written.
        val bank = store.applyAction(GrantActionRequest("com.chase.sig.android", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = true), now)
        assertEquals(com.cognitivefirewall.android.core.gating.GrantActionError.APP_NOT_SELECTABLE, (bank as GrantActionResult.Err).error)
        runCurrent()
        assertFalse("com.chase.sig.android" in persistence.stored.first.keys)
    }

    private fun row(id: String = "row-00000001", label: String = "android:com.example.video", origin: HistoryOrigin = HistoryOrigin.AUTOMATIC) = HistoryRow(
        id = id,
        at = now,
        origin = origin,
        contentId = "abcdefghijklmnop0123",
        sourceLabel = label,
        suspicionScore = 86,
        categories = listOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST),
        alertKind = AlertKind.POSSIBLE_SCAM,
        abstainReason = null,
        modelId = "jev-1.13.0",
        rubricVersion = "suspicion-rubric-2026-10-15.v1",
        userFeedback = null,
    )

    @Test
    fun historyRowsCannotCarryText() {
        assertTrue(row().validate().isEmpty())
        assertFalse(row(label = "Your OTP is 482913").validate().isEmpty())
        assertFalse(row(label = "manual").validate().isEmpty()) // automatic rows need a capture label
        assertFalse(row(origin = HistoryOrigin.MANUAL).validate().isEmpty())
        assertFalse(row(id = "has spaces in it").validate().isEmpty())
        assertFalse(row().copy(modelId = "a sentence with spaces").validate().isEmpty())
        assertFalse(row().copy(suspicionScore = null).validate().isEmpty()) // null score needs abstainReason
        assertFalse(row().copy(suspicionScore = null, abstainReason = AbstainReason.INSUFFICIENT_TEXT).validate().isEmpty()) // abstained rows carry no alert
        assertTrue(row().copy(suspicionScore = null, abstainReason = AbstainReason.INSUFFICIENT_TEXT, alertKind = null, categories = emptyList()).validate().isEmpty())
    }

    private class MemoryHistory : HistoryPersistence {
        var rows: List<HistoryRow> = emptyList()

        override suspend fun load() = rows

        override suspend fun save(rows: List<HistoryRow>) {
            this.rows = rows
        }
    }

    @Test
    fun historyStoreIsBoundedNewestFirstAndDeletable() = runTest {
        val p = MemoryHistory()
        val store = HistoryStore(p, backgroundScope, maxRows = 2)
        store.load()
        assertTrue(store.record(row("row-00000001")))
        assertTrue(store.record(row("row-00000002")))
        assertTrue(store.record(row("row-00000003")))
        assertFalse(store.record(row("row-00000003"))) // duplicate id
        assertFalse(store.record(row(label = "free text")))
        assertEquals(listOf("row-00000003", "row-00000002"), store.rows.value.map { it.id })
        assertTrue(store.setFeedback("row-00000002", UserFeedback.HELPFUL))
        runCurrent()
        assertEquals(UserFeedback.HELPFUL, p.rows.last().userFeedback)
        store.clear()
        runCurrent()
        assertTrue(store.rows.value.isEmpty())
        assertTrue(p.rows.isEmpty())
    }

    /**
     * No relay any more. A test device that once enrolled had the relay URL and its Keystore-encrypted token in
     * DataStore "cf_api"; LegacyRelayCredential deletes exactly that file (and nothing next to it) and never throws.
     */
    @Test
    fun legacyRelayCredentialFileIsDeletedAndNothingElse() {
        val files = kotlin.io.path.createTempDirectory("cf-legacy").toFile()
        try {
            val stores = File(files, "datastore").apply { mkdirs() }
            val relay = File(stores, "cf_api.preferences_pb").apply { writeText("fake-relay-settings") } // obviously fake
            val kept = listOf("cf_protection", "cf_grants", "cf_identity", "cf_history", "cf_digest", "cf_history_excerpts")
                .map { File(stores, "$it.preferences_pb").apply { writeText("x") } }
            assertTrue(LegacyRelayCredential.purgeFile(files))
            assertFalse(relay.exists())
            assertTrue("only the relay file is deleted", kept.all { it.isFile })
            assertTrue("idempotent", LegacyRelayCredential.purgeFile(files))
            assertEquals("datastore/cf_api.preferences_pb", LegacyRelayCredential.PREFS_FILE)
            // The DataStore delegate for the old file is gone, so nothing can recreate it.
            val dataStores = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
                .first { it.isDirectory }.resolve("com/cognitivefirewall/android/data/DataStores.kt").readText()
            assertFalse(dataStores.contains("name = \"cf_api\""))
        } finally {
            files.deleteRecursively()
        }
    }

    @Test
    fun captureFeaturesDefaultToReadingCompanionWithScreenshotsAndCaptionsOff() {
        assertEquals(CaptureFeatures(CaptureMethod.READING_COMPANION, windowScreenshots = true, liveCaptions = false), CaptureFeaturesCodec.decode(null, null, null))
        assertEquals(CaptureMethod.READING_COMPANION, CaptureFeaturesCodec.decode("garbage", null, null).method)
        assertEquals(CaptureMethod.SCREEN_RECORDING, CaptureFeaturesCodec.decode("screen_recording", false, true).method)
        assertTrue(CaptureFeaturesCodec.decode(null, null, true).liveCaptions)
        assertFalse(CaptureFeaturesCodec.decode(null, false, null).windowScreenshots)
    }

    @Test
    fun secureIdsAreUrlSafeAndUnique() {
        val ids = (1..50).map { SecureIds.opaqueId() }.toSet()
        assertEquals(50, ids.size)
        assertTrue(ids.all { Regex("[A-Za-z0-9_-]{22}").matches(it) })
        assertFalse(InstallIdentity("install-id-000000001", "salt-should-not-print").toString().contains("salt-should"))
    }

    @Test
    fun restrictedSettingsHelpForSideloadedAndroid13Plus() {
        assertTrue(RestrictedSettings.showHelp(33, null, enabled = false))
        assertTrue(RestrictedSettings.showHelp(36, "com.example.filemanager", enabled = false))
        assertFalse(RestrictedSettings.showHelp(36, "com.android.vending", enabled = false))
        assertFalse(RestrictedSettings.showHelp(32, null, enabled = false))
        assertFalse(RestrictedSettings.showHelp(36, null, enabled = true))
    }

    @Test
    fun wakeRateLimiter() {
        val l = WakeRateLimiter(perAppIntervalMs = 30_000, globalIntervalMs = 5_000)
        assertTrue(l.tryAcquire("com.example.a", 0))
        assertFalse(l.tryAcquire("com.example.b", 1_000)) // global
        assertTrue(l.tryAcquire("com.example.b", 6_000))
        assertFalse(l.tryAcquire("com.example.a", 12_000)) // per app
        assertTrue(l.tryAcquire("com.example.a", 30_000))
    }
}
