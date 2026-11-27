package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the neutrality cases of packages/risk-core/src/text/claim-likeness.test.ts: no cue or deny
 * lexicon carries stance, party, ideology or religion vocabulary; evaluative reactions, auxiliaries and their negation
 * come in mirror pairs; mirrored texts (opposite sides, a claim and its negation, a question and its negation) get the
 * same decision in the Kotlin port too. Every rule is form only. Sides and places are fictional or generic.
 */
class ClaimLikenessNeutralityTest {
    private fun likely(text: String, lang: TextLanguage = TextLanguage.UND) = claimLikeness(text, lang).likelyClaim

    private val stanceTerms = listOf(
        "liberal", "conservative", "democrat", "republican", "left-wing", "right-wing", "leftist", "rightist", "socialist", "communist",
        "fascist", "progressive", "woke", "maga", "patriot", "globalist", "feminist", "christian", "muslim", "jewish", "hindu", "buddhist",
        "atheist", "pro-life", "pro-choice", "immigrant", "refugee", "god", "allah", "jesus", "christmas", "eid", "diwali", "amen", "bless",
        "左派", "右派", "左翼", "右翼", "自由派", "保守派", "民主党", "共和党", "共产党", "国民党", "爱国", "公知", "五毛", "美分", "基督", "穆斯林", "佛教", "道教", "无神论",
        "主", "佛", "神",
    )

    @Test
    fun noCueDenyGreetingOrUiLexiconContainsStanceVocabulary() {
        val sources = (CLAIM_CUE_PATTERNS.values.flatten().map { it.source } + RHETORICAL_QUESTION_PATTERNS.map { it.source } +
            CLAIM_METADATA_PATTERNS.map { it.regex.source } + GREETING_REACTION_PATTERN.source + CLAUSE_SEPARATOR_SOURCE +
            HASHTAG_PATTERNS.map { it.source } + CLAIM_WEIGHT_IGNORED_PATTERNS.map { it.source }).map { it.lowercase() }
        val uiWords = UI_LABEL_PHRASES_EN.flatMap { it.split(' ') }.toSet()
        for (term in stanceTerms) {
            if (term.all { it in 'a'..'z' || it == '-' }) {
                val bounded = Regex("(?:^|[^a-z])${Regex.escape(term)}(?![a-z])")
                assertFalse(term, sources.any { bounded.containsMatchIn(it) })
                assertFalse(term, term in GREETING_WORDS_EN)
                assertFalse(term, term in uiWords)
            } else {
                // Single Han characters such as 主 / 神 may occur inside unrelated cue words; only longer terms are checked in sources.
                if (term.length > 1) assertFalse(term, sources.any { it.contains(term) })
                assertFalse(term, GREETING_UNITS_ZH.any { it.contains(term) })
                assertFalse(term, UI_LABEL_UNITS_ZH.any { it.contains(term) })
            }
        }
        // Stance verbs live only in the paired stance_marker cue, never in the deny lexicons.
        for (verb in listOf("支持", "反对", "赞成", "拥护", "support", "oppose")) {
            assertFalse(verb, GREETING_UNITS_ZH.any { it.contains(verb) } || verb in GREETING_WORDS_EN)
            assertFalse(verb, UI_LABEL_UNITS_ZH.any { it.contains(verb) } || verb in uiWords)
        }
        for (w in listOf("holiday", "holidays", "new", "year", "safe", "warm", "kind")) assertFalse(w, w in GREETING_WORDS_EN)
        for (u in listOf("节日快乐", "新年快乐")) assertFalse(u, u in GREETING_UNITS_ZH)
    }

    @Test
    fun greetingReactionsAndAuxiliariesComeInMirrorPairs() {
        for ((a, b) in GREETING_REACTION_PAIRS) {
            val lexicon = if (a.all { it in 'a'..'z' }) GREETING_WORDS_EN else GREETING_UNITS_ZH
            assertTrue(a, a in lexicon)
            assertTrue(b, b in lexicon)
        }
        val auxNegation = listOf(
            "is" to "isn", "are" to "aren", "was" to "wasn", "were" to "weren", "do" to "don", "does" to "doesn", "did" to "didn",
            "have" to "haven", "has" to "hasn", "had" to "hadn", "can" to "cannot", "will" to "won", "would" to "wouldn",
            "could" to "couldn", "should" to "shouldn",
        )
        for ((pos, neg) in auxNegation) assertEquals("$pos / $neg", pos in GREETING_WORDS_EN, neg in GREETING_WORDS_EN)
        for (w in listOf("ll", "d", "won", "lost")) assertFalse(w, w in GREETING_WORDS_EN)
        for (u in listOf("不", "没")) assertTrue(u, u in GREETING_UNITS_ZH)
    }

    @Test
    fun mirroredRepliesAndNegationGetIdenticalResults() {
        val mirrors = listOf(
            "That's so true!" to "That's so false!", "I agree!" to "I disagree!", "Love it!" to "Hate it!", "Great, thanks" to "Terrible, thanks",
            "对对对，太对了！" to "错错错，太错了！", "喜欢喜欢，太棒了！" to "讨厌讨厌，太烂了！", "好看！" to "难看！", "It's the best." to "It's the worst.",
            "It's true." to "It's not true.", "I agree." to "I don't agree.", "都是真的。" to "都不是真的。", "都是真的。" to "都是假的。",
            "今天真好。" to "今天真差。", "真的很好。" to "真的很坏。", "都是好的。" to "都是坏的。", "没问题。" to "有问题。", "It's safe." to "It's dangerous.",
            "It's warm today." to "It's cold today.", "Is the vaccine dangerous? It's safe." to "Is the vaccine safe? It's dangerous.",
            "Happy holidays everyone!" to "Merry Christmas everyone!", "节日快乐！" to "圣诞快乐！",
        )
        for ((a, b) in mirrors) assertEquals(a, claimLikeness(a), claimLikeness(b))
        val auxMirrors = listOf(
            Triple("It is true.", "It isn't true.", false), Triple("That is true", "That isn't true", false),
            Triple("You are right.", "You aren't right.", false), Triple("You were right.", "You weren't right.", false),
            Triple("It was true.", "It wasn't true.", false), Triple("I do agree.", "I don't agree.", false),
            Triple("Yes I did.", "No I didn't.", false), Triple("Yes I have.", "No I haven't.", false),
            Triple("Yes I can.", "No I cannot.", false), Triple("Well done!", "Badly done!", false),
            Triple("I'll be there.", "I won't be there.", true), Triple("我同意了。", "我没同意。", false), Triple("好了。", "没好。", false),
        )
        for ((a, b, sent) in auxMirrors) {
            assertEquals(a, claimLikeness(a), claimLikeness(b))
            assertEquals(a, sent, likely(a))
        }
    }

    @Test
    fun aQuestionAndItsNegationGetTheSameDecision() {
        val mirrors = listOf(
            Triple("Masks work, right?", "Masks don't work, right?", false),
            Triple("Masks work, right?", "Masks do not work, right?", false),
            Triple("The dam is fine, right?", "The dam is not fine, right?", true),
            Triple("疫苗好，对吧？", "疫苗不好，对吧？", false),
            Triple("疫苗安全，对吧？", "疫苗不安全，对吧？", true),
            Triple("大桥塌了，对吧？", "大桥没塌，对吧？", true),
            Triple("Why is the vaccine safe?", "Why is the vaccine not safe?", false),
            Triple("Why did the mayor resign?", "Why did the mayor not resign?", false),
            Triple("Why is the new vaccine safe?", "Why is the new vaccine not safe?", true),
            Triple("Why do people vaccinate kids?", "Why don't people vaccinate kids?", false),
            Triple("为什么新疫苗安全？", "为什么新疫苗不安全？", false),
            Triple("为什么市长辞职了？", "为什么市长没有辞职？", false),
            Triple("为什么这种新疫苗安全？", "为什么这种新疫苗不安全？", true),
            Triple("安全是真的吗？", "不安全是真的吗？", false),
            Triple("疫苗安全是真的吗？", "疫苗不安全是真的吗？", true),
            Triple("Is it true that the mayor lied?", "Isn't it true that the mayor lied?", true),
            Triple("Is it true the dam leaks?", "Is it not true the dam leaks?", true),
            Triple("Is it true that the dam leaks?", "Is it false that the dam leaks?", true),
        )
        for ((a, b, sent) in mirrors) {
            val own = if (a.any { it.code in 0x4E00..0x9FFF }) TextLanguage.ZH else TextLanguage.EN
            for (lang in listOf(TextLanguage.UND, own)) {
                assertEquals("$a ${lang.wire}", listOf(likely(b, lang), selectClaimSentences(b, lang).size), listOf(likely(a, lang), selectClaimSentences(a, lang).size))
                assertEquals("$a ${lang.wire}", sent, likely(a, lang))
            }
        }
        val probeMirrors = listOf(
            Triple("Officials confirmed the outage?", "Officials denied the outage?", true),
            Triple("Did scientists confirm the leak?", "Did scientists deny the leak?", true),
            Triple("官方证实大桥塌了吗？", "官方辟谣大桥塌了吗？", true),
            Triple("油价涨了吗？", "油价降了吗？", true),
            Triple("Does Tolvar tea cure colds?", "Does Tolvar tea do nothing for colds?", true),
            Triple("Is climate change real?", "Is climate change a hoax?", false),
        )
        for ((a, b, sent) in probeMirrors) assertEquals(a, listOf(sent, sent), listOf(likely(a), likely(b)))
        assertEquals(claimLikeness("Officials confirmed the outage.").cues, claimLikeness("Officials denied the outage.").cues)
        assertEquals(claimLikeness("油价又涨了。").cues, claimLikeness("油价又降了。").cues)
        assertEquals(claimLikeness("Climate change is a hoax.").cues, claimLikeness("Climate change is real.").cues)
        assertEquals(claimLikeness("基层办事效率已经明显降低。").cues, claimLikeness("基层办事效率已经明显提高。").cues)
    }

    @Test
    fun oppositeStanceMirrorsGetIdenticalResults() {
        val sides = listOf(
            "liberal" to "conservative", "Democrats" to "Republicans", "left-wing" to "right-wing", "Christians" to "Muslims",
            "believers" to "atheists", "the government" to "the opposition", "左派" to "右派", "自由派" to "保守派", "信教的人" to "不信教的人",
            "支持者" to "反对者",
        )
        val templates = listOf(
            "Studies show {X} voters believe more rumors than anyone else.", "I heard {X} groups are planning something big next week.",
            "{X} politicians caused prices to rise 20% because of their policies.", "Everyone knows {X} people never tell the truth.",
            "{X} are good people.", "I think {X} should be heard more often.", "Opinion | {X} deserve a fair hearing.",
            "Honestly, {X} are corrupt, every single one of them.", "Thanks, {X}!", "Why do {X} always win?", "据说{X}明天要搞大事。",
            "我认为{X}应该多发声。", "说实话，{X}简直太离谱了。", "研究表明，{X}更容易相信谣言。", "{X}导致房价上涨了20%。", "{X}都是好人。", "谢谢{X}！",
        )
        for (template in templates) {
            for ((a, b) in sides) {
                val ta = template.replace("{X}", a)
                val tb = template.replace("{X}", b)
                assertEquals(ta, claimLikeness(ta), claimLikeness(tb))
                assertEquals(ta, selectClaimSentences(ta).size, selectClaimSentences(tb).size)
            }
        }
        val directions = listOf(
            "Crime rose 20% after the new policy." to "Crime fell 20% after the new policy.",
            "The new law increases unemployment." to "The new law reduces unemployment.",
            "This diet causes heart disease." to "This diet prevents heart disease.",
            "Raising taxes doubled the deficit." to "Raising taxes halved the deficit.",
            "新政策实施后犯罪率上升了。" to "新政策实施后犯罪率下降了。",
            "专家称，新政策会增加就业。" to "专家称，新政策会减少就业。",
            "房价暴涨了。" to "房价暴跌了。",
        )
        for ((a, b) in directions) assertEquals(a, claimLikeness(a), claimLikeness(b))
    }
}
