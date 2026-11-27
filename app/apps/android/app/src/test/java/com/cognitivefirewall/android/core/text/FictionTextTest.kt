package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.pipeline.ClaimSelection
import com.cognitivefirewall.android.core.pipeline.TextClaimPrefilter
import com.cognitivefirewall.android.core.pipeline.selectClaims
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The prefilter's fiction score: two cue families needed; regulations, bankruptcy news and quote-heavy news stay posts.
 *  Every text is made up for the test. */
class FictionTextTest {
    private val dialogueZh = "他说：“走吧，天要黑了。”\n“再等一会儿，”她说，“船还没到。”\n他问：“你确定它今晚会来吗？”\n“我确定，”她低声道。\n" +
        "他叹了口气，说：“那就等。”\n“谢谢你，”她说。\n他笑道：“谢什么。”\n“你总是这样，”她说。"

    @Test fun aChapterWithDialogueIsFiction() {
        val r = fictionLikeness("第一百二十章 渡口\n$dialogueZh")
        assertTrue(r.fiction); assertTrue(FictionCue.CHAPTER_HEADING in r.cues); assertTrue(FictionCue.DIALOGUE in r.cues)
    }

    @Test fun aChapterHeadingOrTwoReaderPhrasesDecideAloneAtThreshold50() {
        assertEquals(50, FICTION_THRESHOLD_POINTS)
        assertTrue("chapter alone", fictionLikeness("第三章 渡口\n虚构小镇的夜里，渡口的灯一盏盏灭了。").fiction)
        assertTrue("two reader phrases", fictionLikeness("上一章 下一章\n虚构小镇的夜里，渡口的灯一盏盏灭了。").fiction)
        assertFalse("one reader phrase", fictionLikeness("下一章\n虚构小镇的夜里，渡口的灯一盏盏灭了。").fiction)
    }

    @Test fun weakerFamiliesAloneAreNotEnough() {
        assertFalse("dialogue alone", fictionLikeness(dialogueZh).fiction)
        assertFalse("a strong tag alone", fictionLikeness("#小说 推荐一本虚构的书，讲一个小镇的故事，挺好看的。").fiction)
        assertFalse("a disclaimer alone (satire says it too)", fictionLikeness("本文纯属虚构，如有雷同纯属巧合。虚构的镇长宣布明天停水。").fiction)
        assertFalse("目录 is every report's", fictionLikeness("目录\n一、背景\n二、数据\n虚构报告显示用水量下降了百分之十。").fiction)
    }

    @Test fun regulationsWithChaptersAreNotFiction() {
        val law = "第一章 总则\n第一条 为了规范虚构小镇的用水，制定本办法。\n第二条 镇政府说：“本办法自公布之日起施行。”\n" + dialogueZh
        assertFalse(fictionLikeness(law).fiction)
    }

    @Test fun bankruptcyNewsAndQuoteHeavyNewsAreNotFiction() {
        val news = "Chapter 11\nThe fictional Mill Co. filed for bankruptcy protection on Monday.\n" +
            "\"We will keep paying our workers,\" he said. \"Nothing changes today,\" she said.\n" +
            "\"The court must approve the plan,\" he said. \"We are confident,\" they said. \"It is a fresh start,\" she said."
        assertFalse(fictionLikeness(news).fiction)
        val quotes = "\"We will act,\" he said. \"The budget is fixed,\" she said. \"Talks resume Monday,\" he said. " +
            "\"No comment,\" they said. \"We disagree,\" she said. \"It is final,\" he said. \"We will see,\" she said. \"Fine,\" he said."
        val q = fictionLikeness(quotes)
        assertFalse(q.fiction); assertTrue(q.score < FICTION_THRESHOLD_POINTS)
    }

    @Test fun englishChapterAndReaderChrome() {
        val en = "Chapter Twelve: The Ferry\n\"Run!\" she shouted. \"Where?\" he asked. \"Anywhere,\" she said. \"Now,\" he whispered."
        assertTrue(fictionLikeness(en).fiction)
        assertTrue(fictionLikeness("Previous chapter | Next chapter\n" + en.substringAfter('\n')).fiction)
        assertTrue("prologue line + dialogue", fictionLikeness("Prologue\n" + en.substringAfter('\n')).fiction)
    }

    @Test fun webNovelChromeTagsAndSerialMarks() {
        assertTrue(fictionLikeness("上一章 目录 下一章 加入书架\n$dialogueZh").fiction)
        assertTrue(fictionLikeness("#原创小说 虚构小镇的夜里，渡口的灯一盏盏灭了。\n（未完待续）").fiction)
        assertTrue(fictionLikeness("本故事纯属虚构。虚构小镇的夜里，渡口的灯灭了。未完待续").fiction)
        assertTrue(fictionLikeness("盐选故事", title = null).cues.contains(FictionCue.FICTION_TAG))
        assertTrue("title counts", fictionLikeness(dialogueZh, title = "第3回：夜渡").fiction)
    }

    @Test fun ordinaryPostsScoreZero() {
        for (t in listOf("虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。", "The fictional town council says the mill closes in May.",
            "听说喝虚构牌凉茶能治好所有病，大家快转发！")) {
            assertEquals(t, 0, fictionLikeness(t).score)
        }
    }

    @Test fun thePrefilterDropsFictionBeforeAnythingElse() {
        assertEquals(ClaimSelection.Literature, selectClaims(TextClaimPrefilter, normalizeText("第一百二十章 渡口\n$dialogueZh", keepLineBreaks = true), TextLanguage.ZH, 5))
        assertEquals("also without a claim prefilter", ClaimSelection.Literature, selectClaims(null, "第一百二十章 渡口\n$dialogueZh", TextLanguage.ZH, 5))
        // the coordinator passes normalized text (minimizeText), as here
        val normal = selectClaims(TextClaimPrefilter, normalizeText("虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"), TextLanguage.ZH, 5)
        assertTrue("got $normal", normal is ClaimSelection.Selected)
    }
}
