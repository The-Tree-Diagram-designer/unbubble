package com.cognitivefirewall.android.debug.reminder

import com.cognitivefirewall.android.ui.reminder.ClaimJudgment
import com.cognitivefirewall.android.ui.reminder.LawReminderMapper
import com.cognitivefirewall.android.ui.reminder.PayCheckJudgment
import com.cognitivefirewall.android.ui.reminder.PostJudgment
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.TextSpan

/*
 * SAMPLE DATA, DEBUG BUILDS ONLY (not real reading, never in a release build). Invented posts for the reminder screens, built
 * as the law program WOULD judge them and passed through the real mapper (LawReminderMapper). Every post is marked
 * sample = true and the screens say so. The texts are invented examples; no real person, post or account. Phone numbers are
 * fake test values.
 */
object SampleReminders {
    private const val MIN = 60_000L

    private fun span(post: String, sentence: String): TextSpan? = post.indexOf(sentence).takeIf { it >= 0 }?.let { TextSpan(it, it + sentence.length) }

    private fun nudge(post: String, s: String, order: Int, level: Int, impact: String, f7: String? = "L_none", f9: String? = null, f2: String? = null, own: Boolean = false) =
        ClaimJudgment("nudge", s, span(post, s), order, level, impact, f2 = f2, f7 = f7, f9 = f9, authorOwnSide = own)

    private fun trace(post: String, s: String, order: Int, level: Int, impact: String, f8: String, clue: String? = null) =
        ClaimJudgment("needs_trace", s, span(post, s), order, level, impact, f7 = "L_none", f8 = f8, clue = clue)

    /** The invented posts for [lang] ("zh" or "en"), newest first, timed relative to [nowMs]. */
    fun judgments(lang: String, nowMs: Long): List<PostJudgment> = if (lang == "zh") zh(nowMs) else en(nowMs)

    fun posts(lang: String, nowMs: Long): List<ReminderPostUi> = judgments(lang, nowMs).mapNotNull(LawReminderMapper::map)

    /**
     * Wording review only (`--es cmd load_lookups`): extra invented posts that reach the look-up lines the main samples do not
     * (T1n, T2, T4, T5, T6) and a nudge on an incidental level-5 sentence the F10 pointer located.
     */
    fun extraJudgments(lang: String, nowMs: Long): List<PostJudgment> = if (lang == "zh") zhExtra(nowMs) else enExtra(nowMs)

    fun extraPosts(lang: String, nowMs: Long): List<ReminderPostUi> = extraJudgments(lang, nowMs).mapNotNull(LawReminderMapper::map)

    private fun lookUp(post: String, s: String, order: Int, f7: String = "L_none", f8: String = "not_specific", clue: String? = null, report: Boolean = false, quotes: Boolean = false) =
        ClaimJudgment("needs_trace", s, span(post, s), order, 4, "act_on_rules_or_vote", f7 = f7, f8 = f8, clue = clue, clueIsReport = report, quotesOriginal = quotes)

    private fun incidental(post: String, s: String, order: Int) =
        ClaimJudgment("nudge", s, span(post, s), order, 5, "ordinary_choice", incidental = true)

    private fun zhExtra(now: Long): List<PostJudgment> {
        val f = "有人说青石镇要拆老桥。镇上的研究报告说桥已经撑不过今年。青石镇日报报道，拆桥的钱已经批下来了。视频里能看到桥墩裂了。"
        val g = "这条消息是从别的群转来的：镇长已经辞职。公告原文写着“即日起停止一切渡船服务”。顺便说一句，镇东头那口井的水喝了会中毒。"
        return listOf(
            PostJudgment(
                "sample_zh_f", "com.sina.weibo", "微博", now - 8 * MIN,
                listOf(
                    lookUp(f, "镇上的研究报告说桥已经撑不过今年。", 1, f8 = "named_primary_source"),
                    lookUp(f, "青石镇日报报道，拆桥的钱已经批下来了。", 2, clue = "青石镇日报", report = true),
                    lookUp(f, "视频里能看到桥墩裂了。", 3, f7 = "L_unseen_media", clue = "桥墩视频"),
                ),
                sample = true,
            ),
            PostJudgment(
                "sample_zh_g", "com.zhihu.android", "知乎", now - 12 * MIN,
                listOf(
                    lookUp(g, "这条消息是从别的群转来的：镇长已经辞职。", 1, f8 = "attribution_doubt"),
                    lookUp(g, "公告原文写着“即日起停止一切渡船服务”。", 2, quotes = true),
                    incidental(g, "顺便说一句，镇东头那口井的水喝了会中毒。", 3),
                ),
                sample = true,
            ),
        )
    }

    private fun enExtra(now: Long): List<PostJudgment> {
        val f = "People say Bluestone will tear down the old bridge. A town study says the bridge won't last the year. " +
            "The Bluestone Daily reports the money for it is already approved. A video shows the piers are cracked."
        val g = "Forwarded from another group: the mayor has resigned. The notice says \"all ferry service ends today\". " +
            "By the way, the water from the well on the east side is poisonous."
        return listOf(
            PostJudgment(
                "sample_en_f", "com.reddit.frontpage", "Reddit", now - 8 * MIN,
                listOf(
                    lookUp(f, "A town study says the bridge won't last the year.", 1, f8 = "named_primary_source"),
                    lookUp(f, "The Bluestone Daily reports the money for it is already approved.", 2, clue = "the Bluestone Daily", report = true),
                    lookUp(f, "A video shows the piers are cracked.", 3, f7 = "L_unseen_media", clue = "bridge pier video"),
                ),
                sample = true,
            ),
            PostJudgment(
                "sample_en_g", "com.facebook.katana", "Facebook", now - 12 * MIN,
                listOf(
                    lookUp(g, "Forwarded from another group: the mayor has resigned.", 1, f8 = "attribution_doubt"),
                    lookUp(g, "The notice says \"all ferry service ends today\".", 2, quotes = true),
                    incidental(g, "By the way, the water from the well on the east side is poisonous.", 3),
                ),
                sample = true,
            ),
        )
    }

    private fun zh(now: Long): List<PostJudgment> {
        val a = "家里老人都在问。降压药血压正常了就停掉，没关系。国家卫健委2024年3月印发的《高血压防治指南》里也这么写。现在药店都在抢购这种药，晚了就买不到了。"
        val b = "我说降压药吃到血压正常就能停，我爸说不能停，谁对？"
        val c = "某某爱心基金会正在为山区儿童募捐，点开链接就能捐款，也可以打 13800138000 联系。"
        val d = "我遇到的几个外地人都不讲理，那个地方的人全是这样。"
        val e = "市政府上周已经决定取消所有公交补贴。"
        return listOf(
            PostJudgment(
                "sample_zh_a", "com.sina.weibo", "微博", now - 5 * MIN,
                listOf(
                    nudge(a, "降压药血压正常了就停掉，没关系。", 1, 5, "med_drugs"),
                    trace(a, "国家卫健委2024年3月印发的《高血压防治指南》里也这么写。", 2, 5, "med_drugs", "named_primary_source", clue = "国家卫健委《高血压防治指南》"),
                    nudge(a, "现在药店都在抢购这种药，晚了就买不到了。", 3, 4, "panic_or_target", f7 = "L_hearsay"),
                ),
                sample = true,
            ),
            PostJudgment("sample_zh_b", "com.zhihu.android", "知乎", now - 42 * MIN, listOf(nudge(b, "我说降压药吃到血压正常就能停", 1, 5, "med_drugs", own = true)), whoRight = true, sample = true),
            PostJudgment(
                "sample_zh_c", "com.tencent.mm", "微信", now - 95 * MIN, emptyList(),
                payCheck = PayCheckJudgment(c, span(c, c), 1, name = "某某爱心基金会"), sample = true,
            ),
            PostJudgment("sample_zh_d", "com.baidu.tieba", "贴吧", now - 3 * 60 * MIN, listOf(nudge(d, "那个地方的人全是这样。", 1, 4, "hostility", f9 = "generalised")), sample = true),
            PostJudgment("sample_zh_e", "com.sina.weibo", "微博", now - 26 * 60 * MIN, listOf(trace(e, e, 1, 4, "act_on_rules_or_vote", "public_record_expected")), sample = true),
        )
    }

    private fun en(now: Long): List<PostJudgment> {
        val a = "My aunt asked about this. Once your blood pressure is normal, just stop the pills. It's fine. " +
            "The American Heart Association's 2024 guideline says the same. Pharmacies are running out, so stock up now."
        val b = "I say you can stop blood pressure pills once your numbers are normal, my dad says no. Who's right?"
        val c = "Help the sick kids! DM me to donate, or call 555-201-7788 and pay by Venmo."
        val d = "Studies show this tea reverses diabetes in two weeks."
        val e = "The city council voted last week to end all bus subsidies."
        return listOf(
            PostJudgment(
                "sample_en_a", "com.reddit.frontpage", "Reddit", now - 5 * MIN,
                listOf(
                    nudge(a, "Once your blood pressure is normal, just stop the pills. It's fine.", 1, 5, "med_drugs"),
                    trace(a, "The American Heart Association's 2024 guideline says the same.", 2, 5, "med_drugs", "named_primary_source", clue = "American Heart Association 2024 guideline"),
                    nudge(a, "Pharmacies are running out, so stock up now.", 3, 4, "panic_or_target", f7 = "L_hearsay"),
                ),
                sample = true,
            ),
            PostJudgment(
                "sample_en_b", "com.facebook.katana", "Facebook", now - 42 * MIN,
                listOf(nudge(b, "I say you can stop blood pressure pills once your numbers are normal", 1, 5, "med_drugs", own = true)),
                whoRight = true, sample = true,
            ),
            PostJudgment(
                "sample_en_c", "com.instagram.android", "Instagram", now - 95 * MIN, emptyList(),
                payCheck = PayCheckJudgment(c, span(c, c), 1, contactOnly = true), sample = true,
            ),
            PostJudgment("sample_en_d", "com.reddit.frontpage", "Reddit", now - 3 * 60 * MIN, listOf(nudge(d, d, 1, 4, "health_habits", f7 = "L_vague_study")), sample = true),
            PostJudgment("sample_en_e", "com.twitter.android", "X", now - 26 * 60 * MIN, listOf(trace(e, e, 1, 4, "act_on_rules_or_vote", "public_record_expected")), sample = true),
        )
    }
}
