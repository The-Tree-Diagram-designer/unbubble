package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Poetry by structure, prose only by an explicit marker or venue. Every text is made up for the test. */
class LiteratureTextTest {
    private val wuyan = "青石桥边柳，春风过小楼。\n行人看水远，明月照归舟。"
    private val qiyan = "小镇河边水车转，春来细雨润青山。\n行人不问归何处，一路花开到晚间。"
    private val modern10 = listOf("风从河上来", "吹过石桥", "吹过旧的水车", "吹过你的窗", "灯一盏盏亮起", "又一盏盏熄灭",
        "我站在桥上", "数着水声", "数着远去的船", "数着夜").joinToString("\n")
    private val english10 = listOf("The river keeps its quiet name", "Under a bridge of stone", "The mill wheel turns and turns",
        "And nobody comes home", "Lamps along the water", "Go out one by one", "I count the boats", "I count the hours",
        "I count the falling leaves", "Until the night is done").joinToString("\n")

    @Test fun classicalVerseDecidesAlone() {
        for (t in listOf(wuyan, qiyan)) {
            val r = literatureLikeness(t)
            assertTrue(t, r.literature); assertTrue(LiteratureCue.CLASSICAL_VERSE in r.cues)
        }
        assertFalse("ordinary prose with a few five-character clauses", literatureLikeness("镇上通知说，明天停水一天，请大家提前储水，学校照常上课，卫生站不受影响，具体时间另行通知。").literature)
    }

    @Test fun lineatedVerse() {
        val zh = literatureLikeness(modern10)
        assertTrue(zh.literature); assertTrue(LiteratureCue.MODERN_VERSE in zh.cues)
        assertTrue(literatureLikeness(english10).literature)
        val six = modern10.split('\n').take(6).joinToString("\n")
        assertFalse("six lines alone are 30 points", literatureLikeness(six).literature)
        assertTrue("six lines + a title marker", literatureLikeness(six, title = "现代诗：河").literature)
    }

    @Test fun listsUiLinesAndPunctuatedSentencesAreNotVerse() {
        assertFalse(literatureLikeness((1..10).joinToString("\n") { "$it. 虚构物品$it" }).literature)
        assertFalse(literatureLikeness(modern10.split('\n').joinToString("\n") { "$it @某人" }).literature)
        val sentences = (1..10).joinToString("\n") { "虚构的第${it}条消息说水车停了。" }
        assertEquals(0, literatureLikeness(sentences).score)
    }

    @Test fun proseNeedsAnExplicitMarkerOrVenue() {
        val prose = "那年春天，我在虚构的小镇上住了很久，每天傍晚沿着河走，看水车慢慢地转。"
        assertFalse("unmarked prose is not guessed", literatureLikeness(prose).literature)
        assertTrue(literatureLikeness("$prose #散文").literature)
        assertTrue(literatureLikeness(prose, title = "散文：河边").literature)
        assertTrue(literatureLikeness(prose, title = "【诗】").literature)
        assertTrue(literatureLikeness(prose, title = "A poem for the river").literature)
        assertTrue(literatureLikeness(prose, venue = "诗歌吧").literature)
        assertTrue(literatureLikeness(prose, venue = "舞文弄墨").literature)
        assertFalse("投资随笔 is an opinion post: 30 only", literatureLikeness("虚构股票明天必涨。", title = "投资随笔").literature)
        assertFalse("史诗级 / 歌词 / #诗和远方 are not markers", literatureLikeness("虚构游戏史诗级更新。#诗和远方", title = "歌词分享").literature)
        assertFalse("a bar named after a person", literatureLikeness(prose, venue = "王诗龄吧").literature)
        assertTrue("词牌·题目", literatureLikeness(prose, title = "浣溪沙·河边").literature)
        assertFalse("a film named like a 词牌", literatureLikeness("虚构影评：这部电影的配乐不错。", title = "满江红观后感").literature)
    }

    @Test fun anUnmarkedFirstPersonHealthAccountIsNeverLiterature() {
        val r = literatureLikeness("我停了降压药以后，头再也不疼了。\n医生的话不用全听。\n大家都可以试试。")
        assertFalse(r.literature); assertEquals(0, r.score)
    }

    @Test fun fictionStillCounts() {
        val r = literatureLikeness("第十二章 渡口\n虚构小镇的夜里，渡口的灯灭了。")
        assertTrue(r.literature); assertTrue(LiteratureCue.FICTION in r.cues); assertTrue(FictionCue.CHAPTER_HEADING in r.fictionCues)
        assertEquals(FICTION_THRESHOLD_POINTS, LITERATURE_THRESHOLD_POINTS)
    }
}
