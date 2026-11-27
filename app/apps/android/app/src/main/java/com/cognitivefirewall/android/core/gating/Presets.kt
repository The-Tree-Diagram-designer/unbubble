package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.UiLocale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference presets: the recommended app preset for the onboarding app
 * picker. Conformance: packages/contracts/vectors/app-presets.v1.json (`groups` = ids and order,
 * `selectionCases` = buildPresetSelection results).
 *
 * - The picker lists installed launcher apps only (`<queries>` MAIN/LAUNCHER intent, no QUERY_ALL_PACKAGES).
 *   [buildPresetSelection] returns the preset apps that are installed: they are shown PRE-CHECKED.
 * - Pre-checking grants nothing. A selection takes effect only when the user confirms the picker, a separate
 *   explicit action: the platform then calls `applyGrantAction(allow, source ONBOARDING)` for each app still
 *   checked. A WARN-tier app the user checks by hand also needs the confirmation sheet
 *   (EXPLICIT_USER_ACTION + `confirmSensitive`); a BLOCKED-tier app cannot be checked at all.
 * - Curated: only package ids the TS reference is confident are the real store ids. Messengers are never in
 *   the preset, and every entry is NORMAL tier (checked by tests and, defensively, again at selection time).
 */

@Serializable
enum class PresetGroupId {
    @SerialName("news") NEWS,
    @SerialName("social") SOCIAL,
    @SerialName("short_video") SHORT_VIDEO,
    @SerialName("browsers") BROWSERS,
}

/** Reference name only; the picker shows the OS label (PackageManager.getApplicationLabel). */
@Serializable
data class PresetApp(val packageId: String, val displayName: Map<UiLocale, String>)

@Serializable
data class PresetGroup(val group: PresetGroupId, val displayName: Map<UiLocale, String>, val apps: List<PresetApp>)

private fun names(en: String, zh: String): Map<UiLocale, String> = linkedMapOf(UiLocale.EN_US to en, UiLocale.ZH_CN to zh)

private fun app(packageId: String, en: String, zh: String): PresetApp = PresetApp(packageId, names(en, zh))

/** Group order, then entry order, is the normative pre-check order. */
val RECOMMENDED_PRESETS: List<PresetGroup> = listOf(
    PresetGroup(
        PresetGroupId.NEWS,
        names("News", "新闻"),
        listOf(
            app("com.ss.android.article.news", "Toutiao", "今日头条"),
            app("com.tencent.news", "Tencent News", "腾讯新闻"),
            app("com.netease.newsreader.activity", "NetEase News", "网易新闻"),
            app("com.wondertek.paper", "The Paper", "澎湃新闻"),
        ),
    ),
    PresetGroup(
        PresetGroupId.SOCIAL,
        names("Social", "社交"),
        listOf(
            app("com.sina.weibo", "Weibo", "微博"),
            app("com.xingin.xhs", "Xiaohongshu (RED)", "小红书"),
            app("com.zhihu.android", "Zhihu", "知乎"),
            app("com.douban.frodo", "Douban", "豆瓣"),
            app("com.twitter.android", "X", "X"),
            app("com.facebook.katana", "Facebook", "Facebook"),
            app("com.reddit.frontpage", "Reddit", "Reddit"),
        ),
    ),
    PresetGroup(
        PresetGroupId.SHORT_VIDEO,
        names("Short video", "短视频"),
        listOf(
            app("com.ss.android.ugc.aweme", "Douyin", "抖音"),
            app("com.smile.gifmaker", "Kuaishou", "快手"),
            app("tv.danmaku.bili", "Bilibili", "哔哩哔哩"),
            app("com.google.android.youtube", "YouTube", "YouTube"),
            app("com.zhiliaoapp.musically", "TikTok", "TikTok"),
        ),
    ),
    PresetGroup(
        PresetGroupId.BROWSERS,
        names("Browsers", "浏览器"),
        listOf(
            app("com.android.chrome", "Chrome", "Chrome"),
            app("com.quark.browser", "Quark", "夸克"),
            app("com.UCMobile", "UC Browser", "UC浏览器"),
        ),
    ),
)

/** Every preset package id, in pre-check order. */
val RECOMMENDED_PRESET_PACKAGES: List<String> = RECOMMENDED_PRESETS.flatMap { g -> g.apps.map { it.packageId } }

/**
 * The pre-checked set for the onboarding picker: installed ∩ preset, in preset order, each id once. Exact,
 * case-sensitive package-id match (Android ids are case-sensitive: `com.UCMobile`). An entry the current
 * classification does not rate NORMAL (e.g. the user added it to their own sensitive list, or a runtime
 * never-scan surface) is never pre-checked. Pure: grants nothing.
 */
fun buildPresetSelection(installedPackages: Iterable<String?>, config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG): List<String> {
    val installed = HashSet<String>()
    for (id in installedPackages) if (id != null) installed += id
    return RECOMMENDED_PRESET_PACKAGES.filter { it in installed && classifyAppSensitivity(it, config).tier == AppSensitivityTier.NORMAL }
}
