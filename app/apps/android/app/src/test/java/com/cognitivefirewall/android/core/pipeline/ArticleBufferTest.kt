package com.cognitivefirewall.android.core.pipeline

import org.junit.Assert.*
import org.junit.Test

class ArticleBufferTest {
    @Test fun sourceFoldMarkersSurviveAsMetadata() {
        assertTrue(com.cognitivefirewall.android.core.gating.hasFoldMarker("虚构正文。\n展开全文\n评论"))
        assertTrue(com.cognitivefirewall.android.core.gating.hasFoldMarker("Fictional body.\nRead more"))
        assertFalse(com.cognitivefirewall.android.core.gating.hasFoldMarker("作者已经给出了完整结论。"))
    }
    @Test fun openingAndSecondScreenStanceSurviveAndOverlapIsDeduped() {
        val b = ArticleBuffer("虚构水车试验")
        val first = "有人说所有家庭都能减少九成电费。这份报告还没有介绍作者的回应。"
        b.append(first, false)
        val later = "作者反对这个说法，因为实验只有一个摊位一天的记录，不能证明每个家庭都能省钱。"
        val result = b.append("$first\n$later", false)
        assertTrue(result.text.contains(first.substringBefore('。')))
        assertTrue(result.text.contains(com.cognitivefirewall.android.core.text.normalizeText(later)))
        assertEquals(1, Regex("有人说").findAll(result.text).count())
        assertEquals(result.text, b.append(later, false).text)
    }

    @Test fun budgetIs4000AndTitleAndOpeningStay() {
        val b = ArticleBuffer("虚构标题")
        b.append("开头记录需要保留。这份报道介绍虚构城镇。", false)
        repeat(120) { b.append("第${it}组测量记录显示这个摊位的结果与其他摊位不一样，需要进一步公开数据。", false) }
        val c = b.append("作者反对全镇推广，因为测量没有对照组。", false)
        assertTrue(c.text.length <= 4000)
        assertTrue(c.text.contains("虚构标题"))
        assertTrue(c.text.contains("开头记录需要保留"))
        assertTrue(c.text.contains("作者反对全镇推广"))
    }

    @Test fun clickableAfterBodyConfirmsBeforePageBottomButSubheadingDoesNot() {
        val body = ArticleRow(100, false, false, true)
        assertTrue(detectArticleEnd(listOf(body, ArticleRow(8, false, true, true)), true).confirmed)
        assertFalse(detectArticleEnd(listOf(body, ArticleRow(8, true, false, true)), true).confirmed)
        assertTrue(detectArticleEnd(listOf(body), false).confirmed)
        assertFalse(detectArticleEnd(listOf(body.copy(fullyVisible = false)), false).confirmed)
        assertFalse(detectArticleEnd(listOf(ArticleRow(8, false, true, true)), false).confirmed)
    }
}
