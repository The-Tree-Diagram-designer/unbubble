package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.text.claimLikeness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sessions, stitching, the 4,000 budget, re-judging, session end. Fictional texts only. */
class ReadingSessionTest {
    private val salt = "test-salt-0123456789abcdef"
    private val app = "org.example.news"
    private val title = "虚构青石镇水车停转的说明"
    private fun tracker(cfg: StitchConfig = StitchConfig()) = ReadingSessionTracker(cfg, salt)
    private fun read(text: String, at: Long, t: String? = title, full: String? = null, appId: String = app, container: String? = "w7:list", chat: Boolean = false) =
        ScreenRead(appId, t, text, full, container, chat = chat, at = at)

    private val claim1 = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val claim2 = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"
    private val claim3 = "镇长认为，这个办法能让全镇的用水量减少一半。"
    private val chatter = "谢谢大家！"

    @Test fun theTestSentencesAreWhatTheyClaimToBe() {
        assertTrue(claimLikeness(claim1).likelyClaim); assertTrue(claimLikeness(claim2).likelyClaim)
        assertFalse("thanks are clearly not a claim", claimLikeness(chatter).likelyClaim)
    }

    @Test fun nothingBeforeTheDwellAndAnUntitledScreenIsJudgedAlone() {
        val t = tracker()
        assertEquals(StitchSkip.NOT_DWELLED, t.onRead(read(claim1, 0, t = null), dwellQualified = false, settled = true).skip)
        val s = t.onRead(read("$claim1\n$claim2", 1_500, t = null), dwellQualified = true, settled = true)
        val u = s.unit!!
        assertTrue(u.single); assertNull(u.title); assertNull(s.sessionId); assertNull(t.active)
        assertTrue("every sentence of a single screen was on screen", u.sentences.all { it.onScreen })
        assertEquals("$claim1\n$claim2", u.text)
    }

    @Test fun aChatThreadNeverOpensASessionAndNeverSendsItsTitle() {
        val t = tracker()
        val s = t.onRead(read(claim1, 1_500, t = "某位联系人", chat = true), dwellQualified = true, settled = true)
        val u = s.unit!!
        assertNull(t.active); assertNull(u.title); assertTrue(u.single)
    }

    @Test fun aTitledPageOpensASessionAndLaterSettledScreensStitchWithoutANewDwell() {
        val t = tracker()
        val a = t.onRead(read(claim1, 1_500), dwellQualified = true, settled = true)
        assertTrue(a.opened); assertNotNull(a.unit); assertEquals(title, a.unit!!.title)
        assertEquals(StitchSkip.NOT_SETTLED, t.onRead(read(claim2, 2_000), dwellQualified = false, settled = false).skip)
        assertEquals(1, t.active!!.sentenceCount)
        val b = t.onRead(read(claim2, 2_700), dwellQualified = false, settled = true)
        assertEquals(1, b.appended); assertNotNull("new claim text: re-judge", b.unit)
        assertEquals("$claim1\n$claim2", b.unit!!.text)
        assertEquals(a.sessionId, b.sessionId)
    }

    @Test fun reJudgeOnlyWhenNewTextCarriesAClaimOrAStance() {
        val t = tracker()
        t.onRead(read(claim1, 1_500), true, true)
        assertEquals(StitchSkip.NO_NEW_TEXT, t.onRead(read(claim1, 2_500), false, true).skip)
        val c = t.onRead(read("$claim1\n$chatter", 3_500), false, true)
        assertEquals(1, c.appended); assertEquals(StitchSkip.NO_NEW_CLAIM, c.skip)
        assertNotNull(t.onRead(read(claim3, 4_500), false, true).unit)
    }

    @Test fun atMostFiveJudgmentsPerSession() {
        val t = tracker()
        var judged = 0
        for (i in 1..8) {
            val s = t.onRead(read("虚构第${i}号告示称，第${i}口井的水位下降了${i}0厘米。", 1_500L + i * 1_000), dwellQualified = i == 1, settled = true)
            if (s.unit != null) judged++ else assertEquals(StitchSkip.CAP, s.skip)
        }
        assertEquals(5, judged)
    }

    @Test fun aSessionWithoutAnyClaimIsNotJudgedUntilOneArrives() {
        val t = tracker()
        val s = t.onRead(read(chatter, 1_500), true, true)
        assertEquals(StitchSkip.NO_CLAIM, s.skip); assertNotNull(t.active)
        assertNotNull(t.onRead(read(claim1, 2_500), false, true).unit)
    }

    @Test fun sessionEnds() {
        val t = tracker()
        t.onRead(read(claim1, 1_500), true, true)
        val other = t.onRead(read(claim2, 2_000, appId = "org.example.other"), false, true)
        assertEquals(SessionEndReason.APP_CHANGED, other.ended); assertNull(t.active)
        assertEquals("a new session needs its own dwell", StitchSkip.NOT_DWELLED, other.skip)

        t.onRead(read(claim1, 3_000), true, true)
        assertEquals(SessionEndReason.TITLE_CHANGED, t.onRead(read(claim2, 4_000, t = "另一篇虚构文章"), false, true).ended)

        t.onRead(read(claim1, 5_000), true, true)
        assertNull("title scrolled off, same page: still the session", t.onRead(read(claim2, 6_000, t = null), false, true).ended)
        assertEquals(SessionEndReason.TITLE_CHANGED, t.onRead(read(claim3, 7_000, t = null, container = "w9:other"), false, true).ended)

        t.onRead(read(claim1, 8_000), true, true)
        assertEquals(SessionEndReason.TIMEOUT, t.onRead(read(claim2, 8_000 + 10 * 60_000 + 1), false, true).ended)

        t.onRead(read(claim1, 9_000_000), true, true)
        assertEquals(SessionEndReason.LEFT, t.leave()); assertNull(t.active); assertNull(t.leave())
    }

    @Test fun screensMergeInReadingOrderIncludingScrollingBackUp() {
        val t = tracker()
        val a = "虚构甲句说水车很旧了。"; val b = "虚构乙句说水车要修三个月。"; val c = "虚构丙句说修理费要二十万元。"
        val d = "虚构丁句说钱由镇财政出。"; val x = "虚构序句说这是第二次停转。"
        t.onRead(read("$b\n$c", 1_500), true, true)
        t.onRead(read("$c\n$d", 2_500), false, true)
        val s = t.onRead(read("$x\n$a\n$b", 3_500), false, true)
        val text = s.unit?.text ?: t.onRead(read("$x\n$a\n$b", 4_500), false, true).unit?.text
        assertEquals(listOf(x, a, b, c, d).joinToString("\n"), text)
    }

    @Test fun theBudgetKeepsTitleOpeningAndWhatIsOnScreenAndNeverCutsASentence() {
        val t = tracker(StitchConfig(maxJudgmentsPerSession = 100))
        val all = (1..300).map { "虚构第${it}号告示称，镇上第${it}口井的水位比去年下降了百分之${it % 90 + 5}。" }
        t.onRead(read(all.take(10).joinToString("\n"), 1_500), true, true)
        var last: ReadingUnit? = null
        for (k in 1 until 30) {
            val s = t.onRead(read(all.subList(k * 10, k * 10 + 10).joinToString("\n"), 1_500L + k * 1_000), false, true)
            s.unit?.let { last = it }
        }
        val unit = last!!
        val cps = (unit.title!! + "\n" + unit.text).let { it.codePointCount(0, it.length) }
        assertTrue("within 4,000 code points: $cps", cps <= 4_000)
        assertTrue(unit.truncated)
        val lines = unit.text.split('\n')
        assertEquals("the opening stays", all[0], lines[0]); assertEquals(all[1], lines[1])
        assertTrue("every unit sentence is a whole buffered sentence", lines.all { it in all })
        assertEquals("reading order", lines.map { all.indexOf(it) }.sorted(), lines.map { all.indexOf(it) })
        for (s in unit.sentences) assertTrue(unit.text.substring(s.start, s.end) in all)
    }

    @Test fun onScreenSentencesAreAlwaysInTheUnit() {
        val t = tracker(StitchConfig(maxJudgmentsPerSession = 100))
        val all = (1..300).map { "虚构第${it}号告示称，镇上第${it}口井的水位比去年下降了百分之${it % 90 + 5}。" }
        t.onRead(read(all.take(10).joinToString("\n"), 1_500), true, true)
        for (k in 1 until 30) {
            val screen = all.subList(k * 10, k * 10 + 10)
            val u = t.onRead(read(screen.joinToString("\n"), 1_500L + k * 1_000), false, true).unit!!
            val lines = u.text.split('\n').toSet()
            assertTrue("screen $k on screen and in the unit", screen.all { it in lines })
            assertTrue(u.sentences.filter { u.text.substring(it.start, it.end) in screen }.all { it.onScreen })
        }
    }

    @Test fun aPageReadableInFullIsReadOnceAndLaterReadsOnlyMarkWhatIsOnScreen() {
        val t = tracker()
        val body = listOf(claim1, claim2, claim3).joinToString("\n")
        val a = t.onRead(read(claim1, 1_500, full = body), true, true)
        val u = a.unit!!
        assertTrue(u.wholeText); assertEquals(3, a.appended); assertEquals(body, u.text)
        assertEquals(listOf(true, false, false), u.sentences.map { it.onScreen })
        val b = t.onRead(read(claim3, 2_500, full = body), false, true)
        assertEquals(0, b.appended); assertEquals(StitchSkip.NO_NEW_TEXT, b.skip)
        assertTrue(b.onScreenKeys.contains(ReadingFingerprint.sentenceKey(claim3, salt)))
    }

    @Test fun toStringNeverPrintsText() {
        val r = read(claim1, 1)
        assertFalse(r.toString().contains("水车"))
        val u = tracker().onRead(read(claim1, 1_500), true, true).unit!!
        assertFalse(u.toString().contains("水车"))
    }
}
