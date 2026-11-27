package com.cognitivefirewall.android.core.gating

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * Novels are never analysed: characters' and narrators' lines are not the author's
 * factual claims, and reading a novel is private (the flagged sentence goes into notifications). The frozen law v3.33
 * has no fiction class, so the block lives in the ENTRY GATES, before anything reaches the model or the law:
 *  1. APPS (hardest; not one character read): reading / novel / comic apps are never selectable and never read in any scope.
 *     They are added to the never-scan surfaces ([applyTo] -> SelectiveAppsConfig.extraNeverScanPackages), the existing
 *     BLOCKED-tier mechanism that decideForeground, the node-read guard, window screenshots and the recording-mode frame gate
 *     all obey. The vector-pinned sensitive catalogs (Packages.kt) are not touched. Apps that only LOOK like reading apps
 *     (package / label words) get a picker hint, never a block ([looksLikeReadingApp]).
 *  2. SITES: a browser page whose address-bar host is a fiction site ([siteMatch]) is not analysed at all.
 *  3. TEXT: core/text FictionText (the prefilter's fiction score).
 * The lists are DATA: src/main/resources/cf/fiction-blocklist.json (a Java resource, so pure JVM code and tests read it without
 * an Android Context). Pure Kotlin; no text is kept.
 */
class FictionBlocklist private constructor(root: JsonObject) {
    /** One listed app. [packageName] null = listed but its id is unknown. [labels]: OS labels that also identify it when
     *  [matchLabel] (blocked by label at the foreground gate, so an unknown id is still blocked). */
    class App(val packageName: String?, val nameZh: String, val nameEn: String, val kind: String, val status: String,
        val matchLabel: Boolean = false, val labels: List<String> = emptyList()) {
        val needsCheck: Boolean get() = status != "known"
    }

    /** Why a host matched: a listed domain, or a mirror keyword rule. */
    sealed class SiteMatch {
        data class Domain(val domain: String) : SiteMatch()
        data class Keyword(val keyword: String) : SiteMatch()
    }

    val version: String = root.str("version")
    val apps: List<App> = root.arr("apps").map { e ->
        val o = e.jsonObject
        App((o["package"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content, o.str("name_zh"), o.str("name_en"), o.str("kind"), o.str("status"),
            (o["match_label"] as? JsonPrimitive)?.content == "true", (o["labels"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList())
    }
    /** Mixed platforms (简书, LOFTER: much literature, many ordinary posts): a picker hint, never a block. */
    val literaturePlatforms: List<App> = (root["literature_platforms"]?.jsonObject?.arr("apps") ?: JsonArray(emptyList())).map { e ->
        val o = e.jsonObject
        App((o["package"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content, o.str("name_zh"), o.str("name_en"), "literature_platform", o.str("status"),
            true, (o["labels"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList())
    }
    private val litHint = root["literature_hint"]?.jsonObject
    private val litPackageWords: Set<String> = litHint?.strs("package_words")?.toSet() ?: emptySet()
    private val litPackageContains: List<String> = litHint?.strs("package_word_contains") ?: emptyList()
    private val litLabelWords: List<String> = litHint?.strs("label_words")?.map { it.lowercase() } ?: emptyList()
    private val hint = root["app_hint"]!!.jsonObject
    private val packageWords: Set<String> = hint.strs("package_words").toSet()
    private val packageWordSuffixes: List<String> = hint.strs("package_word_suffixes")
    private val packageWordContains: List<String> = hint.strs("package_word_contains")
    private val labelWords: List<String> = hint.strs("label_words").map { it.lowercase() }
    private val excludeWords: List<String> = hint.strs("exclude_words").map { it.lowercase() }
    private val sites = root["sites"]!!.jsonObject
    val domains: List<String> = sites.strs("domains").map { it.lowercase() }
    private val hostKeywords: List<String> = sites.strs("host_keywords").map { it.lowercase() }
    private val hostKeywordExclude: List<String> = sites.strs("host_keyword_exclude").map { it.lowercase() }
    /** View-id suffixes of browser address bars (":id/url_bar", …). */
    val addressBarIdSuffixes: List<String> = root.arr("browser_address_bar_ids").map { it.jsonObject.str("suffix") }

    /** Every listed package with a known id: never selectable, never read. */
    val blockedPackages: List<String> = apps.mapNotNull { it.packageName }.distinct()
    private val byPackage: Map<String, App> = apps.filter { it.packageName != null }.associateBy { it.packageName!! }
    private val byLabel: Map<String, App> = apps.filter { it.matchLabel }.flatMap { a -> a.labels.map { labelKey(it) to a } }.toMap()

    init {
        require(version == "fiction-blocklist-2") { "unsupported fiction blocklist $version" }
        require(byLabel.keys.none { it.length < 2 }) { "fiction blocklist: label too short to match" }
        for (p in blockedPackages) require(isWellFormedPackageName(p)) { "fiction blocklist: malformed package id" }
        require(blockedPackages.size <= 256) { "fiction blocklist too long for extraNeverScanPackages" }
    }

    /** The listed app for [packageName] (null when not listed). */
    fun listedApp(packageName: String): App? = byPackage[packageName]

    fun isBlockedApp(packageName: String): Boolean = packageName in byPackage

    /** The listed app whose OS label is [label] (entries with match_label; exact after lower-casing and dropping spaces and
     *  punctuation), or null. */
    fun listedByLabel(label: String?): App? = label?.let { byLabel[labelKey(it)] }

    /** Blocked by package id or by OS label. */
    fun isBlocked(packageName: String?, label: String?): Boolean = (packageName != null && isBlockedApp(packageName)) || listedByLabel(label) != null

    /** Among installed (package, OS label) pairs, every package to block: listed ids plus apps listed by their label. */
    fun blockedPackagesAmong(installed: Iterable<Pair<String, String?>>): List<String> =
        (blockedPackages + installed.filter { (p, l) -> isWellFormedPackageName(p) && listedByLabel(l) != null }.map { it.first }).distinct()

    /** A mixed literature platform (简书, LOFTER): hint only. */
    fun literaturePlatform(packageName: String, label: String?): App? =
        literaturePlatforms.firstOrNull { it.packageName == packageName || (label != null && it.labels.any { l -> labelKey(l) == labelKey(label) }) }

    /** Picker hint "looks like a literature app" (poetry / prose words, or a mixed literature platform); never a block. */
    fun looksLikeLiteratureApp(packageName: String, label: String?): Boolean {
        if (isBlocked(packageName, label)) return false
        if (literaturePlatform(packageName, label) != null) return true
        val words = packageWordsOf(packageName)
        if (words.any { w -> w in litPackageWords || litPackageContains.any { w.contains(it) } }) return true
        val l = label?.lowercase() ?: return false
        val tokens = l.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return litLabelWords.any { w -> if (w.all { it.code < 128 }) w in tokens else l.contains(w) }
    }

    /**
     * Picker hint for an app NOT on the list: its package words (split on '.', '_', digits and camel case) or its OS label
     * contain a reading word, and nothing excludes it (PDF / RSS / news readers, Facebook, bookmarks …). Never a block.
     */
    fun looksLikeReadingApp(packageName: String, label: String?): Boolean {
        if (isBlocked(packageName, label)) return false
        val lowerAll = (packageName + " " + (label ?: "")).lowercase()
        if (excludeWords.any { lowerAll.contains(it) }) return false
        val words = packageWordsOf(packageName)
        if (words.any { w -> w in packageWords || packageWordSuffixes.any { w.length > it.length && w.endsWith(it) } || packageWordContains.any { w.contains(it) } }) return true
        val l = label?.lowercase() ?: return false
        val labelTokens = l.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return labelWords.any { w -> if (w.all { it.code < 128 }) w in labelTokens else l.contains(w) }
    }

    /** Whether a browser page with this host is a fiction site; null = not. [host] may be a URL or a bare host. */
    fun siteMatch(hostOrUrl: String): SiteMatch? {
        val host = hostOf(hostOrUrl) ?: return null
        domains.firstOrNull { host == it || host.endsWith(".$it") }?.let { return SiteMatch.Domain(it) }
        // Address bars show internationalised hosts in Unicode (小说网.example), so the Chinese keywords match as shown; a host
        // still in punycode (xn--…) only meets the Latin keywords (no IDN decoding here: java.net is off limits, ManifestPolicyTest).
        val labels = host.split('.').filter { it.isNotEmpty() }
        for (k in hostKeywords) {
            if (labels.any { lab -> lab.contains(k) && hostKeywordExclude.none { lab.contains(it) } }) return SiteMatch.Keyword(k)
        }
        return null
    }

    /** A config whose never-scan surfaces also hold every blocked reading app (only ever narrows what may be read). */
    fun applyTo(config: SelectiveAppsConfig): SelectiveAppsConfig =
        if (blockedPackages.all { it in config.extraNeverScanPackages }) config else config.withRuntimeSurfaces(emptyList(), blockedPackages)

    companion object {
        const val RESOURCE: String = "/cf/fiction-blocklist.json"

        fun parse(json: String): FictionBlocklist = FictionBlocklist(Json.parseToJsonElement(json).jsonObject)

        /** The bundled list (the Java resource). Throws if it is missing or invalid: a build without it must not ship. */
        val bundled: FictionBlocklist by lazy {
            val text = FictionBlocklist::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("fiction blocklist resource $RESOURCE missing")
            parse(text)
        }

        /** The host of a URL or address-bar text ("https://m.Example.com:8080/a?b" -> "m.example.com"); null when it is not one
         *  (spaces: a search query being typed; no dot). A leading "www." is dropped. */
        fun hostOf(text: String): String? {
            var t = text.trim().lowercase()
            if (t.isEmpty() || t.any { it.isWhitespace() }) return null
            t = t.substringAfter("://", t)
            t = t.substringBefore('/').substringBefore('?').substringBefore('#')
            t = t.substringAfter('@').substringBefore(':').trimEnd('.')
            if (t.startsWith("www.")) t = t.removePrefix("www.")
            if (!t.contains('.') || t.startsWith('.') || t.length > 253) return null
            return t
        }

        /** Package id -> lower-case words: segments split on '.', '_', '-', digits and camel case ("com.qidian.QDReader" ->
         *  com, qidian, qd, reader). */
        fun packageWordsOf(packageName: String): List<String> = packageName.split('.', '_', '-').flatMap { seg ->
            seg.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2").replace(Regex("[0-9]+"), " ")
                .split(' ').filter { it.isNotEmpty() }.map { it.lowercase() }
        }

        /** Label comparison key: lower case, letters and digits only. */
        fun labelKey(label: String): String = label.lowercase().filter { it.isLetterOrDigit() }

        private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.content ?: error("fiction blocklist: $k missing")
        private fun JsonObject.arr(k: String): JsonArray = this[k]?.jsonArray ?: error("fiction blocklist: $k missing")
        private fun JsonObject.strs(k: String): List<String> = arr(k).map { it.jsonPrimitive.content }
    }
}
