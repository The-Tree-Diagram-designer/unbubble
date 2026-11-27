package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the deny-list cases of packages/risk-core/src/text/claim-likeness.test.ts: what stays on the device (clearly not a claim), what is sent (everything else), the selection rules and
 * the adversarial-input timing. Synthetic text only; the vector replay (ClaimLikenessVectorsTest) is
 * the conformance gate, this file names the rules.
 */
class ClaimLikenessDenyListTest {
    private data class Decision(val likelyClaim: Boolean, val score: Double, val cues: List<String>)

    private fun denyOf(text: String, lang: TextLanguage = TextLanguage.UND): Decision =
        claimLikeness(text, lang).let { Decision(it.likelyClaim, it.score, it.cues.map { c -> c.wire }) }

    private fun likely(text: String, lang: TextLanguage = TextLanguage.UND) = claimLikeness(text, lang).likelyClaim

    private fun denied(vararg cues: String) = Decision(false, 0.0, cues.toList())

    @Test
    fun greetingsThanksFarewellsAcknowledgementsAndLaughter() {
        for (t in listOf(
            "Good morning! Hope you slept well.", "Happy birthday!! Have an amazing day", "Thanks so much!", "Thank you all, good night",
            "Hi everyone!", "lol same", "hahahaha 😂😂", "LMAOOO", "ok ok, see you tomorrow", "Thanks @lina_w!",
            "早上好！今天也要开心哦～", "哈哈哈哈", "好的，收到！明天见～", "谢谢大家！", "太好了，谢谢你！", "笑死我了哈哈哈",
        )) {
            assertEquals(t, denied("greeting_or_thanks"), denyOf(t))
        }
        // Mirrored reactions and their negation get the same decision (neutrality: form, never a side).
        for (t in listOf("It's true", "It's not true", "That's fake", "I agree", "I don't agree", "都是真的", "都不是真的", "我不喜欢")) {
            assertEquals(t, denied("greeting_or_thanks"), denyOf(t))
        }
        assertEquals(denied("ui_chrome"), denyOf("我喜欢")) // two chrome tab labels (我, 喜欢): denied as chrome first
    }

    @Test
    fun uiChromeAndUiLabelsAreDeniedAndTheContentNextToThemIsKept() {
        for (t in listOf("Like · Reply · Share · 3h", "1.2M views · 3,400 comments", "See more", "OK", "点赞 1.2万 · 评论 300", "3分钟前", "关注\n点赞\n收藏")) {
            assertEquals(t, denied("ui_chrome"), denyOf(t))
        }
        for (t in listOf("Show this thread", "Add a comment…", "Tap to unmute", "正在直播", "猜你喜欢", "上滑查看更多", "#疫苗安全#", "#BrennickDam #Velmora")) {
            assertEquals(t, false, likely(t))
        }
        val mixed = claimLikeness("Like · Reply · 3h\nStudies show that 9 in 10 dentists recommend flossing.\nSee more")
        assertTrue(mixed.likelyClaim)
        assertFalse(ClaimCue.UI_CHROME in mixed.cues)
        assertEquals(listOf(ClaimCue.UI_CHROME, ClaimCue.GREETING_OR_THANKS), claimLikeness("Like · Reply · 3h\nThanks for sharing!").cues)
    }

    @Test
    fun handlesAndUsernamesAloneButNotTheContentAfterAHandle() {
        for (t in listOf("@lina_w", "@lina_w · 3h · Follow", "u/fake_user_42 · 5h", "user_48213", "@晨曦日报", "用户123 · 2小时前", "匿名用户 回复")) {
            assertEquals(t, denied("handle_or_username"), denyOf(t))
        }
        for (t in listOf("@lina_w: The bridge reopens Friday.", "@晨曦日报：明天起地铁票价调整。", "@晨曦日报称疫苗会导致不孕，转发提醒家人")) assertTrue(t, likely(t))
        // An e-mail address is not a handle (and is redacted before the prefilter on the device anyway).
        assertNull(stripClaimMetadata("mail jane.doe@example.com").kind)
        // A redaction token is never a bare username.
        assertNull(stripClaimMetadata("Send USDT to [CRYPTO_ADDRESS]").kind)
    }

    @Test
    fun timestampsDatesRelativeTimesAndCountsAlone() {
        for (t in listOf("Oct 16, 2026 at 3:45 PM", "Posted 3h ago · Edited", "15K upvotes", "发布于 2026年10月16日 14:32", "IP属地：北京 · 3天前", "下午3点半", "10万+阅读 · 856条评论", "16 October 2026")) {
            assertEquals(t, denied("timestamp_or_count"), denyOf(t))
        }
        for (t in listOf("2026/10/16", "14:32", "12345")) assertFalse(t, likely(t))
        for (t in listOf("From 1 March 2027 the bridge toll doubles.", "2026年10月16日起，全市公交免费。", "At 3:45 PM the council voted to close the library.")) assertTrue(t, likely(t))
    }

    @Test
    fun numbersOnlyAndSymbolsOnly() {
        for (t in listOf("$500", "+20%", "¥999", "100%")) assertEquals(t, denied("numbers_only"), denyOf(t))
        for (t in listOf("😂😂😂", "。。。", "!!! ???", "👍👍🔥", "！！！？？👍")) assertEquals(t, denied("symbols_only"), denyOf(t))
    }

    @Test
    fun lengthThresholdsEn2Zh3WithNegationAndRedactionTokensNotCounted() {
        for (t in listOf("", "   ", "Lies!", "Rigged.", "假！", "有毒", "Not lies!", "没有毒", "[CRYPTO_ADDRESS]")) assertEquals(t, denied("too_short"), denyOf(t))
        assertTrue(likely("疫苗致癌！", TextLanguage.ZH))
        assertTrue(likely("Vaccines cause autism.", TextLanguage.EN))
        for (t in listOf("100% fake!", "Masks work.", "Masks don't work.", "Masks do not work.", "Vaccines kill.", "They lied.", "能治癌", "不能治癌", "疫苗好", "疫苗不好", "Send USDT to [CRYPTO_ADDRESS]")) {
            assertTrue(t, likely(t))
        }
        // A claim and its negation weigh the same.
        assertEquals(claimWeight("Masks work."), claimWeight("Masks don't work."))
        assertEquals(claimWeight("Masks work."), claimWeight("Masks do not work."))
        assertEquals(claimWeight("能治癌"), claimWeight("不能治癌"))
        assertEquals(claimWeight("有证据"), claimWeight("没有证据"))
        assertEquals(0, claimWeight("[OTP] [PHONE]"))
        assertEquals(listOf("greeting_or_thanks"), denyOf("假的！").cues)
        assertEquals(listOf(ClaimCue.TOO_SHORT, ClaimCue.GREETING_OR_THANKS), claimLikeness("Thank you so much!!! Rigged.", TextLanguage.EN).cues)
    }

    @Test
    fun pureQuestionsAreDeniedAndClaimCarryingQuestionsAreSent() {
        for (t in listOf(
            "What time does the pharmacy close today?", "Where are you? Are you coming tonight?", "Hey, are you coming tonight?",
            "Can you send me the photos from Saturday?", "Is that story true?", "Why is the sky blue?", "Why are you still awake?",
            "周末要不要一起去爬山？", "你吃饭了吗", "你好，请问明天几点开门？", "这是真的吗？", "为什么还不睡？",
        )) {
            assertEquals(t, denied("question_only"), denyOf(t))
        }
        // A question made only of reaction words is a reaction ("Is that true?" like "Really?" and "It is true."): local too.
        for (t in listOf("Is that true?", "Really?")) assertEquals(t, denied("greeting_or_thanks"), denyOf(t))
        // Rhetorical, verification and long why-questions carry their claim (not marked as questions).
        for (t in listOf(
            "Did you know that drinking coffee cures headaches?", "难道你还不知道吃大蒜能治新冠？", "你知道吗？隔夜茶喝了会致癌！",
            "Is it true that experts say 90% of vaccines cause autism?", "Is it true that the new bridge caused the traffic jams?",
            "Is it really true the Brennick dam is leaking?", "Isn't it true that the Brennick dam is leaking?",
            "Is it not true that the Brennick dam is leaking?", "Is it false that the Brennick dam is leaking?",
            "Why does the Halvern council keep lying about the budget?",
            "Why doesn't the Halvern council publish the budget?", "洛川大桥要拆了是真的吗？", "为什么市政府一直不公开预算？", "为什么洛川大桥还不修？",
        )) {
            val r = claimLikeness(t)
            assertEquals(t, listOf(true, false), listOf(r.likelyClaim, ClaimCue.QUESTION_ONLY in r.cues))
        }
        // One strong cue or two cues, or a statement clause (question-clause threshold) before a tag question.
        for (t in listOf(
            "Why do vaccines cause autism?", "喝隔夜茶真的会致癌吗？", "听说你下周要搬家？",
            "Everyone saying the river is polluted is lying, I swam there all summer, so where is the pollution?",
            "说这条路要拆的都是乱传，我天天从那儿过，哪里拆了？",
        )) {
            val r = claimLikeness(t)
            assertEquals(t, listOf(true, true), listOf(r.likelyClaim, ClaimCue.QUESTION_ONLY in r.cues))
        }
    }

    @Test
    fun sentenceDenyReasonAndIsGreetingOnlyAreTotalAndConsistent() {
        for (s in listOf("@lina_w", "Thanks!", "What time is it?", "The bridge reopens Friday.", "$500", "哈哈", "用户123")) {
            assertEquals(s, likely(s), sentenceDenyReason(normalizeText(s)) == null)
        }
        assertFalse(isGreetingOnly(""))
        assertFalse(isGreetingOnly("🎉"))
        assertFalse(isGreetingOnly("こんにちは"))
        assertFalse(isGreetingOnly("merci beaucoup"))
        assertFalse(isGreetingOnly("ha".repeat(20)))
        assertFalse(isGreetingOnly("thanks ".repeat(40)))
        assertTrue(isUiLabelOnly("Load more replies"))
        assertTrue(isUiLabelOnly("3 new messages"))
        assertFalse(isUiLabelOnly("Load more evidence"))
        assertEquals(StrippedHashtags(" ", true), stripHashtags("#疫苗安全#"))
        assertTrue(isHashtagContext("#业主群段子"))
        assertFalse(isHashtagContext("@lina_w #业主群段子"))
        // Results that carry text never print it.
        assertFalse(stripClaimMetadata("@lina_w hello").toString().contains("hello"))
        assertFalse(stripHashtags("#tag hello").toString().contains("hello"))
    }

    @Test
    fun selectionKeepsEverySendableSentenceAndRanksOnlyOverTheCap() {
        assertEquals(
            listOf("Studies show that 80% of people never floss."),
            selectClaimSentences("Hi everyone! Hope you're well. Studies show that 80% of people never floss. Anyway, see you Friday!", TextLanguage.EN),
        )
        assertEquals(listOf("The bridge reopens on Friday."), selectClaimSentences("Thanks for the update! The bridge reopens on Friday. What time is it?", TextLanguage.EN))
        for (t in listOf("Like\nShare\n3h", "What time is it?", "好的，收到！明天见～", "", "Thanks!! 😂", "@lina_w · 3h", "发布于 10-16 14:32", "哈哈哈哈")) {
            assertEquals(t, emptyList<String>(), selectClaimSentences(t))
        }
        val text = "Experts say coffee cures 90% of headaches. The weather is nice. I heard the mall closes forever next week. Studies show that the new diet always works."
        val all = selectClaimSentences(text, TextLanguage.EN, 10)
        assertEquals(4, all.size)
        for (max in 0..5) {
            val some = selectClaimSentences(text, TextLanguage.EN, max)
            assertEquals(minOf(max, 4), some.size)
            assertEquals(some, all.filter { it in some })
        }
        assertEquals(listOf("Experts say coffee cures 90% of headaches."), selectClaimSentences(text, TextLanguage.EN, 1))
        // The cue-less sentence is the one dropped when the cap bites.
        assertFalse(selectClaimSentences(text, TextLanguage.EN, 3).contains("The weather is nice."))
        // Every sendable neighbour fits under the cap (no pair / context rule any more).
        val anecdote = "Met three cyclists this week who ran red lights. Cyclists just think the rules do not apply to them."
        assertEquals(splitClaims(anecdote, TextLanguage.EN), selectClaimSentences(anecdote, TextLanguage.EN))
        val scam = "Your account has been suspended. Verify your identity within 24 hours. Have a nice day."
        val claims = splitClaims(scam, TextLanguage.EN)
        assertEquals(listOf(true, true, false), claims.map { likely(it, TextLanguage.EN) })
        assertEquals(claims.take(2), selectClaimSentences(scam, TextLanguage.EN))
        assertEquals(1, selectClaimSentences(scam, TextLanguage.EN, 1).size)
        // A trailing hashtag label travels with a sendable claim, never alone.
        assertEquals(listOf("洛川大桥今天上午封闭检修,预计周五恢复通行。", "#业主群段子"), selectClaimSentences("洛川大桥今天上午封闭检修，预计周五恢复通行。\n#业主群段子", TextLanguage.ZH))
        assertEquals(emptyList<String>(), selectClaimSentences("#业主群段子", TextLanguage.ZH))
    }

    private val adversarialUnits = listOf(
        "a", "a ", "1", "?", "比", "比一二三四五六七八九十", "一十", "三十", "studies ", "heard ", "a. ", "don'", "Dr ", "every ", "just ", "three as ",
        "Studies show 90% of people agree. ", "专家称百分之九十的人同意。", "Like · Share · 3h\n", "\" a b c d e f g h ", "太", "最", "谁", "尚未", "I think ", "Opinion ",
        "哈", "haha ", "Thanks! ", "@a ", "@", "用户12", "12:30 ", "10-16 ", "a? ", "Why? ", ", ?", "哈哈，好吗？", "1.2K views · ", "10万+阅读 ",
        "hahahahahahahahahahahahahahahahahahahaX ", "#a. ", "#a#", "a_b ", "来自 a ", "liked by a and ", "show more ", "查看更多",
        "why does a b c d ", "Is it true that ", "为什么", "是真的吗", "isn't ", "do not ", "[OTP] ",
        // JVM-specific: astral characters, lone surrogates and long hashtag / handle / username runs
        "a😂", "\uD83D1", "#😂", "@晨曦", "a_", "_a",
    )

    private fun fill(unit: String, n: Int) = unit.repeat((n + unit.length - 1) / unit.length).substring(0, n)

    /** Best of up to 3 runs (as RedactPerfTest): measures the algorithm, not a busy host. Returns the slow inputs. */
    private fun slowInputs(inputs: List<String>, likeBudgetMs: Long, selectBudgetMs: Long): List<String> {
        for (input in inputs) {
            claimLikeness(input)
            selectClaimSentences(input)
        }
        val slow = ArrayList<String>()
        for (input in inputs) {
            var likeMs = Long.MAX_VALUE
            var selectMs = Long.MAX_VALUE
            var run = 0
            while (run < 3 && (likeMs >= likeBudgetMs || selectMs >= selectBudgetMs)) {
                val t0 = System.nanoTime()
                claimLikeness(input)
                val t1 = System.nanoTime()
                selectClaimSentences(input)
                val t2 = System.nanoTime()
                likeMs = minOf(likeMs, (t1 - t0) / 1_000_000)
                selectMs = minOf(selectMs, (t2 - t1) / 1_000_000)
                run++
            }
            if (likeMs >= likeBudgetMs || selectMs >= selectBudgetMs) {
                slow += "${input.take(12).map { if (it.code in 0x20..0x7E) it else '?' }.joinToString("")}: $likeMs / $selectMs ms"
            }
        }
        return slow
    }

    /**
     * README rule 12 (TS claim-likeness.test.ts "performance", 50k-char inputs, V8 budget 250 / 600 ms). On the JVM the cue
     * lexicons (unchanged by the deny-list; they scanned the same text before) cost ~8 µs per character, so this guard
     * allows 1.5 / 3 s: it catches super-linear behaviour and stack overflows, not V8 parity. The pipeline never gives
     * the prefilter more than MAX_ENVELOPE_TEXT_CHARS (minimizeText), which the next test bounds tightly.
     */
    @Test
    fun adversarial50kInputsStayLinearAndNeverOverflow() {
        assertEquals(emptyList<String>(), slowInputs(adversarialUnits.map { fill(it, 50_000) }, likeBudgetMs = 1_500, selectBudgetMs = 3_000))
    }

    @Test
    fun pipelineSizedAdversarialInputsAreFast() {
        assertEquals(emptyList<String>(), slowInputs(adversarialUnits.map { fill(it, MAX_ENVELOPE_TEXT_CHARS) }, likeBudgetMs = 100, selectBudgetMs = 200))
    }
}
