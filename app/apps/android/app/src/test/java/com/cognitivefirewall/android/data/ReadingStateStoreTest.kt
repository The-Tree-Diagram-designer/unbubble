package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.core.pipeline.ReadingMemorySnapshot
import com.cognitivefirewall.android.core.reading.SeenTextMemory
import com.cognitivefirewall.android.platform.notifications.HeldReminder
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The reading flow's state (seen digests, already-reminded keys, held notification ids) round-trips without text, a clear wins
 * over a queued save, malformed rows are dropped alone, and the file is app-private and never backed up or transferred.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadingStateStoreTest {
    private class Memory : ReadingStatePersistence {
        val map = LinkedHashMap<String, String>()
        override suspend fun read(): Map<String, String> = LinkedHashMap(map)
        override suspend fun write(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
        override suspend fun clear(keys: Set<String>) { keys.forEach { map.remove(it) } }
    }

    private val salt = "test-salt-0123456789abcdef"

    /** backgroundScope work is not run by advanceUntilIdle: advance the clock past the coalescing delay instead. */
    private fun TestScope.settle() { advanceTimeBy(10_000); runCurrent() }

    private fun snapshot(): ReadingMemorySnapshot {
        val seen = SeenTextMemory<String>(salt, { 1_000L })
        seen.remember("虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。", "r")
        return ReadingMemorySnapshot(seen.entries(), listOf("NUDGE:abcdefghijklmnop0123"))
    }

    @Test fun theStateRoundTripsWithoutText() = runTest {
        val memory = Memory()
        val store = ReadingStateStore(memory, backgroundScope, saveDelayMs = 10)
        store.memory.save(snapshot())
        store.holds.save(listOf(HeldReminder("rd_p1s2_100_0", 5_000)))
        settle()
        val all = memory.map.values.joinToString("\n")
        assertFalse("no text is stored", all.contains("水车") || all.contains("青石镇"))
        val loaded = ReadingStateStore(memory, backgroundScope).load()
        assertEquals(1, loaded.memory!!.seen.size); assertEquals(listOf("NUDGE:abcdefghijklmnop0123"), loaded.memory!!.delivered)
        assertEquals(listOf(HeldReminder("rd_p1s2_100_0", 5_000)), loaded.held)
    }

    @Test fun clearWinsOverAPendingSaveAndRemovesEverything() = runTest {
        val memory = Memory()
        val store = ReadingStateStore(memory, backgroundScope, saveDelayMs = 1_000)
        store.memory.save(snapshot())
        store.holds.save(listOf(HeldReminder("rd_x", 5_000)))
        store.clearAll()
        settle()
        assertTrue(memory.map.isEmpty())
        assertNull(ReadingStateStore(memory, backgroundScope).load().memory)
    }

    @Test fun flowClearKeepsNothingOfTheMemoryAndHeldClearOnlyTheHeld() = runTest {
        val memory = Memory()
        val store = ReadingStateStore(memory, backgroundScope, saveDelayMs = 10)
        store.memory.save(snapshot()); store.holds.save(listOf(HeldReminder("rd_x", 5_000)))
        settle()
        store.holds.clear(); settle()
        assertTrue(memory.map.keys == setOf(ReadingStateStore.KEY_SEEN, ReadingStateStore.KEY_DELIVERED))
        store.memory.clear(); settle()
        assertTrue(memory.map.isEmpty())
    }

    @Test fun malformedRowsAreDroppedAlone() {
        val seen = ReadingStateCodec.decodeSeen("""[["abcdefghijklmnop0123",5,1,2],["bad"],"x",[1,2]]""")
        assertEquals(1, seen.size)
        assertEquals(listOf("k1"), ReadingStateCodec.decodeKeys("""["k1",{"a":1}]"""))
        assertTrue(ReadingStateCodec.decodeHeld("not json").isEmpty())
    }

    @Test fun theFileIsAppPrivateAndNeverBackedUp() {
        val appDir = sequenceOf(File("."), File("app"), File("apps/android/app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val src = File(appDir, "src/main/java/com/cognitivefirewall/android/data/ReadingStateStore.kt").readText()
        assertTrue(src.contains("preferencesDataStore(name = READING_STATE_FILE)")); assertEquals("cf_reading_state", READING_STATE_FILE)
        assertFalse(src.contains("import android.util.Log") || src.contains("println(") || src.contains("getExternalFilesDir"))
        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\"") && manifest.contains("android:fullBackupContent=\"false\""))
        val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(appDir, "src/main/res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val el = rules.getElementsByTagName(section).item(0) as Element
            val excluded = (0 until el.getElementsByTagName("exclude").length).map { el.getElementsByTagName("exclude").item(it) as Element }
                .filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
            assertTrue("$section excludes the files dir where DataStore keeps cf_reading_state", "file" in excluded)
            assertEquals(0, el.getElementsByTagName("include").length)
        }
    }
}
