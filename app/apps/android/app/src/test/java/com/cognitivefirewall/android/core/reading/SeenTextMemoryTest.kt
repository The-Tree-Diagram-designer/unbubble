package com.cognitivefirewall.android.core.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The seen-before memory keeps digests only and reuses results for identical text. Fictional texts. */
class SeenTextMemoryTest {
    private val salt = "test-salt-0123456789abcdef"
    private var now = 1_000_000L
    private fun memory(max: Int = 2_048) = SeenTextMemory<String>(salt, { now }, maxEntries = max)

    private val long = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时，居民需要提前储水，具体安排请见镇政府的告示栏。" +
        "告示还说，东街和西街轮流供水，单号日东街，双号日西街，学校和卫生站不受影响。镇上的老人可以到村委会登记，" +
        "由志愿者帮忙挑水。这份公告是虚构的测试文字，不对应任何真实的地方、机构或人物，只用来检查指纹是否稳定。"

    @Test fun identicalTextIsReusedEvenWithFormattingDifferences() {
        val m = memory()
        m.remember("Fictional Town: the Mill closes Monday!", "result-A")
        val hit = m.lookup("fictional town   the mill closes monday")
        assertNotNull(hit); assertTrue(hit!!.exact); assertEquals("result-A", hit.result)
        assertTrue(m.contains("ＦＩＣＴＩＯＮＡＬ town: the mill closes Monday."))
    }

    @Test fun nearIdenticalTextIsReportedButNotReused() {
        val m = memory()
        m.remember(long, "result-B")
        now += 8 * SeenTextMemory.DAY_MS
        val near = m.lookup(long.replace("六个小时", "七个小时"))
        assertNotNull(near); assertFalse(near!!.exact); assertNull("a changed word is a new text: analyse again", near.result)
        assertEquals(8L, near.daysSince(now))
    }

    @Test fun shortTextHasNoNearMatchingAndOtherTextNoHit() {
        val m = memory()
        m.remember("虚构镇停水", "r")
        assertNull(m.lookup("虚构镇停电"))
        assertEquals(0L, ReadingFingerprint.simHash("虚构镇停水", salt))
        assertNull(m.lookup("完全不同的另一段虚构文字，讲的是山里的一条小路如何修好，以及修路花了多少天和多少人工。"))
    }

    @Test fun reSeenTextKeepsItsFirstSeenTime() {
        val m = memory()
        m.remember(long, null)
        val first = now
        now += 5_000
        m.remember(long, "later")
        val hit = m.lookup(long)!!
        assertEquals(first, hit.firstSeenAt); assertEquals("later", hit.result)
    }

    @Test fun boundedLruAndAge() {
        val m = memory(max = 3)
        for (i in 1..4) m.remember("虚构条目 $i 号", "r$i")
        assertEquals(3, m.size)
        assertFalse("eldest evicted", m.contains("虚构条目 1 号"))
        assertTrue(m.contains("虚构条目 4 号"))
        now += 31L * SeenTextMemory.DAY_MS
        assertFalse("older than 30 days is forgotten", m.contains("虚构条目 4 号"))
        assertEquals(0, m.size)
    }

    @Test fun snapshotIsTextFreeAndRestores() {
        val m = memory()
        m.remember(long, "result")
        val saved = m.entries()
        assertEquals(1, saved.size)
        val e = saved[0]
        assertFalse(e.key.contains("水车")); assertNull(e.result)
        assertFalse("no field carries text", e.toString().contains("水车"))
        val m2 = memory(); m2.restore(saved)
        assertTrue(m2.contains(long))
        assertNull("results are not persisted", m2.lookup(long)!!.result)
        m2.clear(); assertEquals(0, m2.size)
    }

    @Test fun keysDependOnTheSalt() {
        val a = ReadingFingerprint.seenKey(long, salt)
        val b = ReadingFingerprint.seenKey(long, "another-test-salt-000000")
        assertNotEquals(a, b)
        assertNotEquals(ReadingFingerprint.simHash(long, salt), ReadingFingerprint.simHash(long, "another-test-salt-000000"))
        assertNotEquals(a, ReadingFingerprint.sentenceKey(long, salt))
    }
}
