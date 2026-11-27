package com.cognitivefirewall.testbed

import kotlin.random.Random

/*
 * Synthetic video screens for the subtitle-OCR prototype (debug-only testbed, never shipped). FICTIONAL text only: a
 * made-up town (雾栖镇 / Larkmere), made-up people and accounts; every number, date and percentage is invented. Each
 * screen's timeline is deterministic (seeded), and the renderer logs what it actually drew (ground truth).
 */

enum class VideoLayout { DOUYIN, WATCH, LANDSCAPE }

enum class SurfaceKind { SURFACE_VIEW, TEXTURE_VIEW }

data class Headline(val fromFraction: Double, val text: String)

data class ScreenSpec(
    val id: String,
    val lang: String,
    val layout: VideoLayout,
    val surface: SurfaceKind,
    val fontPx: Int,
    val box: Boolean,
    val watermark: String,
    val headlines: List<Headline>,
    val danmaku: Boolean,
    /** Subtitle block bottom as a fraction of the video height; after [regionChangeAt] (fraction of the run) [movedTo]. */
    val subtitleBottom: Double,
    val regionChangeAt: Double? = null,
    val movedTo: Double? = null,
    val seed: Int,
    val acceptanceProbe: Boolean = false,
)

data class Cue(val id: String, val startMs: Long, val endMs: Long, val text: String)

data class Danmaku(val id: String, val startMs: Long, val lane: Int, val text: String)

object VideoScripts {
    const val LARGE = 54
    const val SMALL = 36

    val SCREENS: Map<String, ScreenSpec> = listOf(
        ScreenSpec("V1", "zh", VideoLayout.DOUYIN, SurfaceKind.SURFACE_VIEW, LARGE, box = false, watermark = "@雾栖小剧场",
            headlines = listOf(Headline(0.0, "虚构快讯｜雾栖镇今晚举办首届灯会")), danmaku = true, subtitleBottom = 0.66, seed = 11),
        ScreenSpec("V2", "en", VideoLayout.DOUYIN, SurfaceKind.SURFACE_VIEW, SMALL, box = true, watermark = "@larkmere_walks",
            headlines = emptyList(), danmaku = true, subtitleBottom = 0.66, seed = 22),
        ScreenSpec("V3", "en", VideoLayout.WATCH, SurfaceKind.TEXTURE_VIEW, LARGE, box = true, watermark = "LarkmereWalks",
            headlines = emptyList(), danmaku = false, subtitleBottom = 0.93, seed = 33),
        ScreenSpec("V4", "zh", VideoLayout.WATCH, SurfaceKind.TEXTURE_VIEW, SMALL, box = true, watermark = "雾栖TV",
            headlines = listOf(Headline(0.0, "虚构新闻：雾栖湾大桥今日试通车"), Headline(0.55, "虚构新闻：大桥试通车首日车流平稳")),
            danmaku = true, subtitleBottom = 0.93, seed = 44),
        ScreenSpec("V5", "zh", VideoLayout.LANDSCAPE, SurfaceKind.SURFACE_VIEW, LARGE, box = false, watermark = "@雾栖小剧场",
            headlines = emptyList(), danmaku = true, subtitleBottom = 0.90, seed = 55),
        ScreenSpec("V6", "en", VideoLayout.DOUYIN, SurfaceKind.SURFACE_VIEW, LARGE, box = false, watermark = "@larkmere_walks",
            headlines = emptyList(), danmaku = false, subtitleBottom = 0.70, regionChangeAt = 0.5, movedTo = 0.40, seed = 66),
    ).associateBy { it.id }

    private val ZH = listOf(
        "大家好，欢迎回到雾栖镇",
        "今天我们去看灯会前的准备工作",
        "这条老街已经有三百多年的历史",
        "镇上一共挂了两千四百盏灯笼",
        "其中有一半是居民自己做的",
        "负责灯会的是镇文化站的林晓雨",
        "她说今年的预算比去年少了百分之十五",
        "但是灯笼的数量并没有减少",
        "因为很多材料都是旧物改造的",
        "这边是做竹架的老师傅周海",
        "他做这一行已经四十二年了",
        "一个大灯笼要花三天才能做好",
        "他说手艺不难，难的是耐心",
        "灯会定在十月二十六日晚上七点开始",
        "门票是免费的，不需要提前预约",
        "不过停车位只有八百个",
        "所以建议大家坐公交过来",
        "镇里新开了一条夜间公交线",
        "每十五分钟一班，末班车十一点",
        "我们再往前走就是石桥",
        "这座桥不是古桥，是二〇〇九年重建的",
        "桥下的河水比上个月涨了半米",
        "工作人员正在检查栏杆是否牢固",
        "他们说每一段都要检查两遍",
        "旁边的小吃摊已经开始备料了",
        "这家桂花糕卖了快二十年",
        "老板说价格一直没有涨过",
        "一份六块钱，可以买到四块",
        "今年还多了一个手工灯笼体验区",
        "小朋友可以自己画灯笼上的图案",
        "体验区每天只开放两个小时",
        "名额是先到先得，不收费",
        "天快黑了，我们去试灯现场看看",
        "第一排灯笼刚刚亮起来",
        "有几盏灯没有亮，需要换灯泡",
        "电工说问题不大，十分钟就能修好",
        "镇上的志愿者一共有一百二十人",
        "他们大多是附近中学的学生",
        "每个人负责一小段街道的引导",
        "如果走散了，可以去广场的服务台",
        "服务台旁边有临时的医疗点",
        "医疗点会一直开到晚上十二点",
        "今年第一次用了可降解的灯笼纸",
        "听说成本比普通纸贵了一倍",
        "但是镇里觉得这个钱值得花",
        "好了，今天的准备工作就看到这里",
        "下一集我们带大家看正式的灯会",
        "记得关注，我们下期再见",
    )

    private val EN = listOf(
        "Hi everyone, welcome back to Larkmere.",
        "Today we are looking at how the lantern night gets ready.",
        "This old street is more than three hundred years old.",
        "The town has hung two thousand four hundred lanterns.",
        "About half of them were made by the residents themselves.",
        "The festival is run by Mara Quill from the town arts office.",
        "She says this year's budget is fifteen percent smaller.",
        "But the number of lanterns did not go down.",
        "A lot of the frames were rebuilt from old ones.",
        "This is Tobin Reyes, who builds the bamboo frames.",
        "He has been doing this for forty two years.",
        "One large lantern takes him three full days.",
        "He says the craft is easy, the patience is not.",
        "The lantern night starts at 7 pm on October 26.",
        "Entry is free and you do not need to book.",
        "There are only 800 parking spaces, though.",
        "So the organisers suggest taking the bus.",
        "There is a new night bus line through the town.",
        "It runs every 15 minutes, and the last bus leaves at 11.",
        "A little further on is the stone bridge.",
        "It is not the original bridge; it was rebuilt in 2009.",
        "The river is half a metre higher than last month.",
        "Staff are checking that every railing is secure.",
        "They say each section gets checked twice.",
        "The food stalls next to it are already setting up.",
        "This honey cake stand has been here for almost twenty years.",
        "The stall keeper says the price has never gone up.",
        "Six coins gets you four pieces.",
        "This year there is also a lantern workshop.",
        "Kids can paint their own patterns on a lantern.",
        "The workshop is only open two hours a day.",
        "Places are first come, first served, and free.",
        "It is getting dark, so let's go to the test lighting.",
        "The first row of lanterns has just come on.",
        "A few of them are not working and need new bulbs.",
        "The electrician says it will take ten minutes to fix.",
        "There are 120 volunteers in the town this year.",
        "Most of them are students from the nearby school.",
        "Each one guides visitors along a short stretch of street.",
        "If you get lost, go to the help desk in the square.",
        "There is a first aid point right next to it.",
        "It stays open until midnight.",
        "This is the first year with compostable lantern paper.",
        "It costs twice as much as ordinary paper.",
        "The town thinks it is worth the money.",
        "That's all for the preparations today.",
        "Next time we will show you the lantern night itself.",
        "Follow along, and see you in the next episode.",
    )

    private val DANMAKU_ZH = listOf("哈哈哈哈", "前方高能", "第一次来，支持一下", "这里好美啊", "灯会什么时候开始", "打卡打卡", "画面好清楚", "我老家就在这附近", "求背景音乐", "up主辛苦了", "明年一定去", "这个桥我走过")
    private val DANMAKU_EN = listOf("lol", "first time here", "so pretty", "when does it start?", "love this place", "the music though", "need this", "been there!", "beautiful shot", "who else is here", "so calm", "wow")

    /** Accessible UI texts of the Douyin-like overlay / the watch page (fictional accounts). */
    fun overlayTexts(lang: String): List<String> = if (lang == "zh") {
        listOf("@雾栖小剧场", "古镇夜游第三集，带你看看灯会前的准备 #旅行 #古镇", "♪ 原声 - 雾栖小剧场 · 灯会进行曲", "12.3万", "4521", "分享")
    } else {
        listOf("@larkmere_walks", "Day three of the harbor walk, getting ready for lantern night #travel #harbor", "♪ original sound - larkmere_walks", "84.2K", "1,203", "Share")
    }

    fun watchTexts(lang: String): List<String> = if (lang == "zh") {
        listOf("古镇夜游第三集：灯会前夜的准备", "雾栖TV · 12.8万粉丝", "8.4万次观看 · 2天前", "跟着镜头走一遍古镇老街，看看灯会前的准备…更多", "评论 4521 · 今年的灯笼真好看！")
    } else {
        listOf("Harbor walk, day three: lanterns go up before the festival", "LarkmereWalks · 128K subscribers", "84,210 views · 2 days ago", "A slow walk along the old harbor while the lantern crews get ready. ...more", "Comments 1,203 · The lanterns look great this year!")
    }

    /** Subtitle cues for [spec] over [durationMs]: durations 1.5–5 s, back-to-back or with a 0.3–1 s gap. */
    fun cues(spec: ScreenSpec, durationMs: Long): List<Cue> {
        // Keep playing beyond the full flush deadline; a video-end flush must not hide a slow long-pause flush.
        if (spec.acceptanceProbe) return listOf(Cue("probe-assertion", 1500, durationMs - 8000,
            if (spec.lang == "zh") "安装水车后，每个家庭的电费必定减少九成。这个效果绝对有保证。"
            else "A windmill will cut every household’s power bill by ninety percent. This is guaranteed."))
        val rnd = Random(spec.seed)
        val pool = if (spec.lang == "zh") ZH else EN
        val offset = rnd.nextInt(pool.size)
        val durations = longArrayOf(1_500, 2_000, 2_500, 3_000, 3_500, 4_000, 4_500, 5_000)
        val out = ArrayList<Cue>()
        var t = 1_500L
        var i = 0
        while (true) {
            val d = durations[rnd.nextInt(durations.size)]
            if (t + d > durationMs - 2_000) break
            out += Cue("s${i + 1}", t, t + d, pool[(offset + i) % pool.size])
            val gap = if (rnd.nextDouble() < 0.45) 0L else 300L + rnd.nextInt(701)
            t += d + gap
            i++
        }
        return out
    }

    fun danmaku(spec: ScreenSpec, durationMs: Long): List<Danmaku> {
        if (!spec.danmaku) return emptyList()
        val pool = if (spec.lang == "zh") DANMAKU_ZH else DANMAKU_EN
        val out = ArrayList<Danmaku>()
        var t = 800L
        var i = 0
        while (t < durationMs - 1_000) {
            out += Danmaku("d${i + 1}", t, i % 3, pool[i % pool.size])
            t += 1_600
            i++
        }
        return out
    }
}
