package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.ui.reminder.ConsequenceKey
import com.cognitivefirewall.android.ui.reminder.LookUpKey
import com.cognitivefirewall.android.ui.reminder.ReasonKey
import com.cognitivefirewall.android.ui.reminder.ReminderClaimUi
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.ReminderSettings
import com.cognitivefirewall.android.ui.reminder.DeliveryMode
import com.cognitivefirewall.android.ui.reminder.TextSpan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reminder record: kept as stored, newest first, per-item and full delete, damaged entries dropped one by one. Memory persistence (MOCK). */
class ReminderRecordStoreTest {
    private companion object { const val NOW = 100_000L }

    private class Memory(var text: String? = null) : ReminderRecordPersistence {
        var clears = 0

        override suspend fun load(): String? = text

        override suspend fun save(json: String) {
            text = json
        }

        override suspend fun clear() {
            clears++
            text = null
        }
    }

    private fun nudge(id: String) = ReminderClaimUi(id, ReminderKind.NUDGE, "Sentence $id.", TextSpan(0, 5), level = 5, consequence = ConsequenceKey.C1, reason = ReasonKey.R1H)

    private fun look(id: String) = ReminderClaimUi(id, ReminderKind.LOOK_UP, "Trace $id.", lookUp = LookUpKey.T3, consequence = ConsequenceKey.C8, searchTerms = "city council")

    private fun post(id: String, at: Long, vararg claims: ReminderClaimUi) = ReminderPostUi(id, "com.example", "Example", at, claims.toList())

    @Test
    fun roundTripNewestFirstAndDeleteOneItemThenThePost() = runTest {
        val memory = Memory()
        val store = ReminderRecordStore(memory, wallClock = { NOW })
        store.load()
        store.add(post("old", 1_000, nudge("a")))
        store.add(post("new", 2_000, nudge("b"), look("c")))
        assertEquals(listOf("new", "old"), store.posts.value.map { it.id })
        val reloaded = ReminderRecordStore(memory, wallClock = { NOW }).apply { load() }
        assertEquals(store.posts.value, reloaded.posts.value)
        store.deleteItem("new", "c")
        assertEquals(listOf("b"), store.posts.value.first().claims.map { it.id })
        store.deleteItem("new", "b")
        assertEquals(listOf("old"), store.posts.value.map { it.id })
        assertEquals(listOf("old"), ReminderRecordStore(memory, wallClock = { NOW }).apply { load() }.posts.value.map { it.id })
    }

    @Test
    fun deleteAllEmptiesMemoryAndStorage() = runTest {
        val memory = Memory()
        val store = ReminderRecordStore(memory, wallClock = { NOW }).apply { load() }
        store.add(post("p", 1_000, nudge("a")))
        store.clear()
        assertTrue(store.posts.value.isEmpty())
        assertNull(memory.text)
        assertTrue(ReminderRecordStore(memory, wallClock = { NOW }).apply { load() }.posts.value.isEmpty())
    }

    @Test
    fun aDamagedEntryIsDroppedAloneAndTheCapHolds() = runTest {
        val good = ReminderRecordCodec.encode(listOf(post("ok", 1_000, nudge("a"))))
        val damaged = good.removeSuffix("]") + ",{\"id\":\"bad\",\"seenAtMs\":1,\"claims\":[]}]"
        val store = ReminderRecordStore(Memory(damaged), wallClock = { NOW }).apply { load() }
        assertEquals(listOf("ok"), store.posts.value.map { it.id })
        assertTrue(ReminderRecordStore(Memory("not json"), wallClock = { NOW }).apply { load() }.posts.value.isEmpty())
        val capped = ReminderRecordStore(Memory(), maxPosts = 2, wallClock = { NOW }).apply { load() }
        for (i in 1..4) capped.add(post("p$i", i * 1_000L, nudge("a")))
        assertEquals(listOf("p4", "p3"), capped.posts.value.map { it.id })
        assertFalse(capped.toString().contains("Sentence"))
    }

    @Test
    fun settingsDefaultsAreTheConfirmedRecommendations() {
        val d = ReminderSettingsCodec.decode(null, null, null, null, null, null)
        assertEquals(ReminderSettings(), d)
        assertEquals(DeliveryMode.ALL, d.deliveryMode)
        assertFalse("to-check items never one by one by default", d.lookUpPerItem || d.payCheckPerItem)
        assertFalse("the daily digest is off until the user turns it on", d.digestNotification)
        assertNull("no engine until the user picks one", d.searchEngine)
        assertFalse("ephemeral off by default", d.ephemeralSearch)
        assertEquals(DeliveryMode.QUIET, ReminderSettingsCodec.decode("QUIET", null, null, null, "unknown", null).deliveryMode)
        assertEquals(DeliveryMode.ALL, ReminderSettingsCodec.decode("bogus", null, null, null, null, null).deliveryMode)
    }

    /** Entries older than the retention period (90 days) are dropped. */
    @Test
    fun entriesOlderThanTheRetentionPeriodAreDropped() = kotlinx.coroutines.test.runTest {
        val day = ReminderRecordStore.DAY_MS
        var now = 200 * day
        val memory = Memory()
        val store = ReminderRecordStore(memory, wallClock = { now })
        store.add(post("old", now - 91 * day, nudge("a")))
        assertTrue("an entry already past the period is not kept", store.posts.value.isEmpty())
        store.add(post("recent", now - 10 * day, nudge("b")))
        store.add(post("today", now, nudge("c")))
        now += 85 * day
        assertEquals(listOf("recent"), store.prune())
        assertEquals(listOf("today"), store.posts.value.map { it.id })
        now += 100 * day
        assertTrue(ReminderRecordStore(memory, wallClock = { now }).apply { load() }.posts.value.isEmpty())
        assertEquals(90L, ReminderRecordStore.RETENTION_DAYS)
    }
}
