package com.cognitivefirewall.android.platform.apps

import com.cognitivefirewall.android.core.gating.FictionBlocklist
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig

/**
 * The app layer of the novel block for the app picker (the never-selectable mechanism). Data:
 * src/main/resources/cf/fiction-blocklist.json via core/gating FictionBlocklist. Pure Kotlin (unit-testable); the picker UI
 * (ui package) decides how to show it:
 *  - [Status.BLOCKED_READING_APP]: a listed reading / novel / comic app. Never selectable, never read in any scope (also
 *    enforced by the foreground gate: ForegroundMonitor and the ScanCoordinator add [blockedPackages] to the never-scan
 *    surfaces). Show it disabled with its own reason ("阅读和小说类 App 不能选"), not the generic "system" reason that
 *    classifyAppSensitivity reports for never-scan surfaces.
 *  - [Status.LOOKS_LIKE_READING_APP]: not listed, but its package words or OS label look like a reading app (novel / reader /
 *    book / 小说 / 书城 / 阅读 …, PDF / RSS / news readers excluded). Selectable; show a hint "看起来是阅读类，不建议选".
 *  - [Status.LOOKS_LIKE_LITERATURE_APP]: 简书, LOFTER (mixed platforms) or poetry / prose words (诗 / 诗词 / 散文 / poem / poetry).
 *    Selectable; show a hint "看起来是文学类，不建议选".
 *  - [Status.NONE]: nothing to say.
 * Reads package ids and OS labels only, never app content; nothing is stored or logged.
 */
object ReadingApps {
    /**
     * BLOCKED_READING_APP: listed (by package id, or by OS label for entries whose id is unknown); covers reading, novel, comic,
     * poetry and literature apps. LOOKS_LIKE_READING_APP / LOOKS_LIKE_LITERATURE_APP: hints only (the latter also for
     * the mixed platforms 简书 and LOFTER, not blocked).
     */
    enum class Status { BLOCKED_READING_APP, LOOKS_LIKE_READING_APP, LOOKS_LIKE_LITERATURE_APP, NONE }

    /** [listed]: the list entry (names in zh / en, kind novel | ebook | comic | poetry | literature_platform, status known | 待核对). */
    class Verdict(val status: Status, val listed: FictionBlocklist.App?)

    fun classify(packageName: String, label: String?, list: FictionBlocklist = FictionBlocklist.bundled): Verdict {
        (list.listedApp(packageName) ?: list.listedByLabel(label))?.let { return Verdict(Status.BLOCKED_READING_APP, it) }
        list.literaturePlatform(packageName, label)?.let { return Verdict(Status.LOOKS_LIKE_LITERATURE_APP, it) }
        if (list.looksLikeReadingApp(packageName, label)) return Verdict(Status.LOOKS_LIKE_READING_APP, null)
        if (list.looksLikeLiteratureApp(packageName, label)) return Verdict(Status.LOOKS_LIKE_LITERATURE_APP, null)
        return Verdict(Status.NONE, null)
    }

    /** The listed package ids to add to the runtime never-scan surfaces (AppGraph.runtimeSelectiveConfig, so the picker's
     *  classifyAppSensitivity also reports them BLOCKED). */
    fun blockedPackages(list: FictionBlocklist = FictionBlocklist.bundled): List<String> = list.blockedPackages

    /** Listed ids plus the installed apps listed by their OS label ((package, label) pairs from the installed-apps port). */
    fun blockedPackagesAmong(installed: Iterable<Pair<String, String?>>, list: FictionBlocklist = FictionBlocklist.bundled): List<String> =
        list.blockedPackagesAmong(installed)

    /** [config] with every blocked reading app as a never-scan surface (only ever narrows). */
    fun applyTo(config: SelectiveAppsConfig, list: FictionBlocklist = FictionBlocklist.bundled): SelectiveAppsConfig = list.applyTo(config)
}
