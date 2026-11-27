package com.cognitivefirewall.android.ui.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** First-version search terms: clue first, then titles / document numbers / quotes / dates, then key words. */
class SearchTermsTest {
    @Test
    fun aNamedSourceUsesTheClueAndTheSentencesDate() {
        assertEquals("国家卫健委 高血压防治指南 2024年3月", SearchTerms.build("国家卫健委2024年3月印发的《高血压防治指南》里也这么写。", "国家卫健委《高血压防治指南》"))
        assertEquals("American Heart Association 2024 guideline", SearchTerms.build("The AHA guideline says so.", "American Heart Association 2024 guideline"))
    }

    @Test
    fun withoutAClueTitlesDocumentNumbersAndDatesAreUsed() {
        assertEquals("关于调整退休年龄的通知 11月3日", SearchTerms.build("11月3日人社部发布《关于调整退休年龄的通知》，明年起执行。"))
        assertEquals("国办发〔2024〕12号", SearchTerms.build("这条规定出自国办发〔2024〕12号文件。"))
        assertEquals("国发〔2023〕5号", SearchTerms.build("依据国发〔2023〕5号，补贴取消。"))
        assertEquals("市政府 上周", SearchTerms.build("市政府上周已经决定取消所有公交补贴。", body = "市政府", date = "上周"))
    }

    @Test
    fun otherwiseTheLeadingKeyWordsInThePostsLanguage() {
        assertEquals("city council voted last week", SearchTerms.build("The city council voted last week to end all bus subsidies."))
        val zh = SearchTerms.build("网传：市政府上周已经决定取消所有公交补贴。")!!
        assertTrue(zh.startsWith("市政府上周"))
        assertTrue(zh.length <= SearchTerms.MAX_CHARS)
    }

    @Test
    fun neverAddsTruthWordsAndStaysShort() {
        val t = SearchTerms.build("Fact check: is this rumor true or false? The vaccine causes autism, a hoax says.")!!
        for (w in listOf("fact check", "rumor", "true or false", "hoax")) assertFalse(t, t.contains(w, ignoreCase = true))
        assertTrue(t.split(' ').size <= SearchTerms.MAX_WORDS)
        assertFalse(SearchTerms.build("这个谣言要辟谣：喝醋能软化血管。")!!.contains("谣"))
        assertNull(SearchTerms.build("！！！"))
    }
}
