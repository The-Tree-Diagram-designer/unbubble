package com.cognitivefirewall.android.platform.accessibility

/*
 * WHICH accessibility nodes are on screen, and which of them the device judges. Pure Kotlin with no Android types
 * and no imports, so the rule is JVM-tested with fake trees (ScreenTextWalkTest) and the debug-only testbed's E7
 * probe compiles this same file. The only production adapter ([ScreenNodes] over AccessibilityNodeInfo) lives in
 * AccessibilityNodeAccess.kt, which is reachable only through NodeReadGuard.
 *
 * What it defends against: off-screen web nodes reported as isVisibleToUser = true. Chromium (Chrome and every Android
 * WebView) marks a scrolled-off node with the Bundle extra "AccessibilityNodeInfo.offscreen" and clips its
 * boundsInScreen to the viewport edge (zero height); per its source it leaves visibleToUser set, and the platform
 * clears visibleToUser only when another window is listed above the app's (e.g. the system bars). Where that happens a
 * walk that trusts visibleToUser alone (depth-first from the document top, 400 nodes / 4,000 chars) spends its caps on
 * the page top, its item key stops changing and later screens are skipped as duplicates. That case is modelled in JVM
 * tests; on API 37 / WebView 145 the testbed's E7 probe in an immersive run (no system bar listed) shows whether it
 * reproduces.
 *
 * The rule, for both the structure read (before the dwell: bounds and text LENGTHS only, the text itself is never
 * kept) and the text read (after it):
 *  1. A node is TAKEN only when it is visible to the user, its bounds share area with the visible bounds that apply to
 *     it, and it has no offscreen extra. Visible bounds: the window (root bounds) for native nodes; for web nodes the
 *     bounds of the nearest native ancestor (the WebView host) intersected with its native ancestors' and the window's,
 *     so web content outside the WebView's own visible bounds (a WebView taller than its native scroll container, or
 *     laid out beside a bar) is not on screen. A native bar drawn OVER the WebView as a sibling does not clip those
 *     bounds: web text under it still counts as on screen (known gap; Chromium does not flag it either).
 *  2. Pruning (the subtree is not descended): invisible nodes; web nodes whose bounds share no area with
 *     those visible bounds; the text read also prunes password and editable fields. A web node that has
 *     the offscreen extra but does share area (Chromium also flags zero-size containers) is not taken, but its
 *     children are judged on their own. A visible native node with no area is not taken, and its children are still
 *     visited (native pruning is by visibility only).
 *  3. Excluded web regions: chromeRole navigation, complementary (aside), header / banner (the page header; headers
 *     inside an article are sectionHeader), contentInfo / footer / sectionFooter, comment; or a web container whose
 *     HTML id marks comments, ads, a sidebar or related links ([excludedRegion]: the first id word, the last word for
 *     ad / comment ids, or an ad-frame prefix; generated hex tokens are not words; never for document roots, main /
 *     article or text-level nodes; inside main / article a section or region is excluded only by an ad-frame prefix,
 *     its last word or an exact comments id, so slug ids like "related-work" stay readable). The text read prunes
 *     them; the structure read descends them only to report their input fields (0 chars, never read), so the overlay
 *     chip still avoids a search box in a nav or a comment box.
 *  4. Scope, per web DOCUMENT (the page, and separately the document inside each iframe, which starts at the iframe
 *     node): a document that has a main landmark (on screen or not: the role of a skipped child is still read, and
 *     when none was seen, a role-only landmark probe of at most [LANDMARK_PROBE_FETCHES] getChild calls looks for one
 *     in the web subtrees and wide-container children the walk did not enter, at most [LANDMARK_PROBE_DEPTH] levels
 *     down) keeps only the nodes inside main; else one with an article container on screen keeps only the nodes
 *     inside articles; else, when the walk stopped early in it (fetch, node or depth cap) it keeps only article nodes
 *     too (none); else it keeps every taken node. An iframe document is kept only when its host iframe is in scope of
 *     the page around it. So a screen that shows nothing of a page's main yields no web text from that page
 *     (comments or "more stories" below the article). Native nodes are not scoped.
 *  5. Order and cost: children are fetched lazily in document order. Inside web containers, a container with more
 *     than [SKIP_MIN_CHILDREN] children is entered by a binary search for the first child not above the visible bounds
 *     (then scanned from [SKIP_BACK] children earlier; a full scan if that start is not above after all; when every
 *     probe was above, child 0 decides: above means the whole container is above the screen, else the list is in
 *     reverse order (CSS column-reverse) and is scanned in full), and a container stops after [BELOW_RUN_STOP]
 *     consecutive children below the visible bounds once one of its children was on screen. One walk makes at most
 *     [MAX_FETCHES] getChild calls (plus the landmark probe) and takes at most [MAX_ADMITTED] nodes, so it reaches the
 *     on-screen part of long pages and wide lists in document order within that budget.
 *  6. The callers' node and char caps apply to the kept on-screen nodes, in document order ([joinText]).
 *  7. The own text of a document node (rootWebArea = the page <title>, iframe) is not taken: it is not on the page.
 * Off-screen NODES of the same article are NOT read or kept. A node partly on
 * screen is read whole, so one long text node at the screen edge (a <pre> block, a page that is one paragraph)
 * contributes its off-screen part too, up to the callers' char cap. contentDescription is still never read: Chromium
 * exposes a link's text as the text of the link's child nodes (observed for nav / aside links and for links inside
 * article paragraphs).
 * Native views: the node cap counts kept nodes (not every node popped), children of an editable node report 0 chars,
 * and a visible native node with no area in the window is not taken (its children still are). Not device-verified.
 */

/** Read-only access to one node for [ScreenTextWalk]. Production: AndroidScreenNodes (AccessibilityNodeAccess.kt). */
interface ScreenNodes<N> {
    fun visibleToUser(node: N): Boolean

    fun passwordField(node: N): Boolean

    fun editableField(node: N): Boolean

    /** Bounds in screen pixels, written as left, top, right, bottom into [out] (size 4). */
    fun boundsInScreen(node: N, out: IntArray)

    /** Chromium's `AccessibilityNodeInfo.offscreen` extra (a web node scrolled off screen, or a zero-size container). */
    fun offscreen(node: N): Boolean

    /** Chromium's `AccessibilityNodeInfo.chromeRole` extra ("main", "navigation", ...); null for native views. */
    fun chromeRole(node: N): String?

    /** viewIdResourceName (a web node's HTML id). Matched against the word lists here and hashed into media-region
     *  identities (RegionNode); never logged. */
    fun viewId(node: N): String?

    fun className(node: N): String?

    fun childCount(node: N): Int

    /** Child [index] (one getChild call); null when gone. Every non-null result lands in [ScreenWalk.fetched]. */
    fun childAt(node: N, index: Int): N?

    /** Length of the node's text. The structure read uses only this, never [text]. */
    fun textLength(node: N): Int

    /** The node's text. Only the text read (after the coordinator's dwell) calls this. */
    fun text(node: N): CharSequence?
}

/** One on-screen node the walk took, in document order. Bounds are the node's own screen bounds. */
class ScreenNode<N>(
    val node: N,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /** A password or editable field, or inside one (structure walk only; the text walk skips them). */
    val sensitive: Boolean,
    val editable: Boolean,
    /** False for document nodes (rootWebArea, iframe): their text is the page title, not shown on the page. */
    val ownText: Boolean,
    /** Index of the web content this node belongs to (outermost chromeRole ancestor-or-self); -1 = native. */
    val webContent: Int,
    /** Index of the web document (the page, or the document inside an iframe) this node belongs to; -1 = native. */
    val doc: Int,
    /** Inside (or is) a main landmark of its own document. */
    val inMain: Boolean,
    /** Inside (or is) an article container of its own document. */
    val inArticle: Boolean,
    /** Structure walk only: an input field inside an excluded region, kept for the chip's avoid list (0 chars). */
    val excluded: Boolean,
    /**
     * Web nodes: a non-negative hash of the child-index path from the nearest main (else the outermost article, else
     * the web root) down to this node (SplitMix64 per level, so two different paths collide only by chance, ~2^-63):
     * document position, never content. -1 for native nodes.
     */
    val position: Long,
) {
    override fun toString(): String = "ScreenNode(${right - left}x${bottom - top}, doc=$doc, main=$inMain, article=$inArticle)"
}

/** Content-free counts of one walk (the E7 probe reports these; production ignores them). */
data class ScreenWalkStats(
    /** getChild calls, the landmark probe's included. */
    val fetches: Int,
    val admitted: Int,
    val invisibleSkipped: Int,
    /** Web nodes pruned because their bounds share no area with the visible bounds (with or without the extra). */
    val offscreenSkipped: Int,
    /** Web nodes with the offscreen extra that do share area: not taken, their children judged on their own. */
    val offscreenFlagPassed: Int,
    /** Visible native nodes with no area in the window: not taken, their children visited. */
    val nativeNoAreaPassed: Int,
    val sensitiveSkipped: Int,
    val excludedSkipped: Int,
    val outOfScope: Int,
    val documents: Int,
    val skipSearches: Int,
    val skipFallbacks: Int,
    val belowStops: Int,
    val fetchBudgetHit: Boolean,
    val admittedCapHit: Boolean,
    /** getChild calls of the role-only landmark probe (rule 4), at most [ScreenTextWalk.LANDMARK_PROBE_FETCHES]. */
    val probeFetches: Int = 0,
    /** Mains the landmark probe found (documents whose main the walk itself never reached). */
    val probeMains: Int = 0,
    /** Documents the walk left early (fetch, node or depth cap): scoped to their articles only. */
    val incompleteDocs: Int = 0,
)

class ScreenWalk<N>(
    /** Kept on-screen nodes in document order, after the per-document main / article scope. */
    val kept: List<ScreenNode<N>>,
    /** Every node fetched by [ScreenNodes.childAt] (not the root): the caller releases them after use. */
    val fetched: List<N>,
    val stats: ScreenWalkStats,
    /**
     * The visible bounds (left, top, right, bottom) of each web content the walk entered: its root's host bounds,
     * clipped to the native ancestors and the window. Web pixels can be anywhere inside them, also where no web node is
     * kept (out of scope or excluded): no window-screenshot region may overlap them (ReadingCompanion).
     */
    val webHosts: List<IntArray> = emptyList(),
)

object ScreenTextWalk {
    /** getChild calls per walk (battery bound), not counting the landmark probe. */
    const val MAX_FETCHES: Int = 2_000

    /** On-screen nodes collected per walk, before the main / article scope and the callers' caps. */
    const val MAX_ADMITTED: Int = 800

    /** Same depth bound as NodeTraversalBudget. */
    const val MAX_DEPTH: Int = 48

    /** Web containers with more children than this are entered by a binary search (rule 5). */
    const val SKIP_MIN_CHILDREN: Int = 64

    /** After that search, the scan starts this many children before the first child not above the visible bounds. */
    const val SKIP_BACK: Int = 8

    /** A web container stops after this many consecutive children below the visible bounds (once one was on screen). */
    const val BELOW_RUN_STOP: Int = 32

    /** Rule 4: extra getChild calls per walk of the role-only landmark probe (roles only, never text). */
    const val LANDMARK_PROBE_FETCHES: Int = 64

    /** Rule 4: how many levels below a node the walk did not enter the landmark probe looks. */
    const val LANDMARK_PROBE_DEPTH: Int = 6

    enum class Mode {
        /** Before the dwell: bounds and text lengths; sensitive fields are reported (0 chars), never read. */
        STRUCTURE,

        /** After the dwell: password and editable fields are skipped with their subtrees. */
        TEXT,
    }

    const val MAIN_ROLE: String = "main"
    const val ARTICLE_ROLE: String = "article"

    /** chromeRole values (lowercase) of the containers whose text is the article. */
    val MAIN_ROLES: Set<String> = setOf(MAIN_ROLE, ARTICLE_ROLE)

    /** chromeRole values (lowercase) of web regions never read: nav, aside, the page header, footers, comments. */
    val EXCLUDED_ROLES: Set<String> = setOf(
        "navigation", "complementary", "header", "banner", "contentinfo", "footer", "sectionfooter", "comment",
    )

    /** Document nodes whose own text is the page / frame title, which is not shown on the page. */
    val DOCUMENT_ROLES: Set<String> = setOf("rootwebarea", "webview", "iframe", "iframepresentational", "pdfroot")

    /** Roles that start a web document of their own (the page; the document inside an iframe). */
    val DOCUMENT_ROOT_ROLES: Set<String> = setOf("rootwebarea", "pdfroot")

    /**
     * Iframe hosts: the document inside starts at the iframe node itself (also when a Chromium build exposes
     * the frame's content without a rootWebArea under it); a rootWebArea right under one does not start a second one.
     */
    val FRAME_ROLES: Set<String> = setOf("iframe", "iframepresentational")

    /** Roles the id rule never applies to: document roots, the article containers and text-level nodes (slugs). */
    val ID_RULE_EXEMPT_ROLES: Set<String> = setOf(
        "rootwebarea", "webview", "pdfroot", "main", "article", "heading", "paragraph", "statictext", "link",
    )

    /**
     * Sectioning roles that, inside main or an article, skip the first-word id rule (Pandoc / Quarto section
     * slugs like "related-work" or "ad-hoc-routing"); an ad-frame prefix, the last word and [EXCLUDED_SECTION_IDS] still
     * apply. Generic containers keep the first-word rule (an in-article "ad-slot-mid" stays excluded).
     */
    val SECTION_ROLES: Set<String> = setOf("section", "sectionwithoutname", "region")

    /** Exact (lowercase) ids of a comments section, excluded inside main / article too. */
    val EXCLUDED_SECTION_IDS: Set<String> = setOf("comments", "comment", "disqus_thread", "respond")

    /** FIRST words of a web container's HTML id that mark a comments, ads, sidebar, aside or related-links region. */
    val EXCLUDED_ID_WORDS: Set<String> = setOf(
        "comment", "comments", "disqus", "respond",
        "ad", "ads", "advert", "adverts", "advertisement", "advertising", "adsbygoogle", "aswift", "sponsor", "sponsored",
        "promo", "promoted", "outbrain", "taboola",
        "sidebar", "aside", "related",
    )

    /** LAST words of an id that mark an ad or comments region on their own ("top-ad", "article-comments"). */
    val EXCLUDED_ID_LAST_WORDS: Set<String> = setOf("ad", "ads", "comment", "comments")

    /** Lowercase id prefixes of ad frames whose first word is generic ("google_ads_iframe_…", "div-gpt-ad-…"). */
    val EXCLUDED_ID_PREFIXES: List<String> = listOf("google_ads", "div-gpt-ad", "gpt-ad", "dfp-ad")

    /** Splits an id into tokens at everything that is not a letter or a digit (as [idWords] does). */
    private val NON_ALNUM = Regex("""[^\p{L}\p{Nd}]+""")

    /** A UUID anywhere in an id: generated, never words. */
    private val UUID = Regex("""[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}""")

    /** Where a child lies relative to its parent's visible bounds. */
    const val ABOVE: Int = -1
    const val ON: Int = 0
    const val BELOW: Int = 1

    private const val POSITION_SEED: Long = 17L

    private class Frame<N>(
        val node: N,
        val depth: Int,
        val web: Int,
        val doc: Int,
        val inMain: Boolean,
        val inArticle: Boolean,
        val sensitive: Boolean,
        val excluded: Boolean,
        val pos: Long,
        /** Visible bounds for this node's web children (the nearest native ancestor-or-self's clipped bounds). */
        val clip: IntArray,
        val count: Int,
        val isWeb: Boolean,
        /** An iframe whose document starts at it: a rootWebArea right under it does not start another one. */
        val frameDoc: Boolean,
    ) {
        var next: Int = 0
        var searched: Boolean = false
        var verifyAt: Int = -1
        var sawOnScreen: Boolean = false
        var belowRun: Int = 0

        /** Children [0, skipTo) were skipped by the binary search (all of them when skipTo = count). */
        var skipTo: Int = 0

        /** Children [stopFrom, count) were left after the run below the screen; -1 = none. */
        var stopFrom: Int = -1

        /** Whether the landmark probe may look into what this node's scan skipped: web, never sensitive or excluded. */
        val probeable: Boolean get() = isWeb && doc >= 0 && !sensitive && !excluded
    }

    private class Doc(val parent: Int, val hostInMain: Boolean, val hostInArticle: Boolean) {
        var hasMain: Boolean = false
        var articleOnScreen: Boolean = false

        /** The walk stopped early inside it (fetch, node or depth cap): some of its nodes were never reached. */
        var incomplete: Boolean = false
    }

    /** Children [from, to) of [node] the walk did not enter: where the landmark probe looks for a main (rule 4). */
    private class Unseen<N>(val node: N, val from: Int, val to: Int, val doc: Int, val inArticle: Boolean, val depth: Int)

    /** True when a and b share a non-empty area (a zero-height Chromium edge rect shares none). */
    fun overlaps(a: IntArray, b: IntArray): Boolean =
        maxOf(a[0], b[0]) < minOf(a[2], b[2]) && maxOf(a[1], b[1]) < minOf(a[3], b[3])

    /** The intersection of a and b; an empty intersection stays empty (never a larger rect). */
    fun intersect(a: IntArray, b: IntArray): IntArray {
        val l = maxOf(a[0], b[0])
        val t = maxOf(a[1], b[1])
        return intArrayOf(l, t, maxOf(l, minOf(a[2], b[2])), maxOf(t, minOf(a[3], b[3])))
    }

    /**
     * [ABOVE], [ON] or [BELOW] the visible bounds [clip]. A Chromium edge rect (zero height) counts as above when it lies
     * in the upper half of [clip] and as below otherwise.
     */
    fun where(box: IntArray, clip: IntArray): Int {
        val flat = box[1] == box[3]
        val twiceMid = clip[1].toLong() + clip[3].toLong()
        return when {
            box[3] <= clip[1] || (flat && box[1] * 2L < twiceMid) -> ABOVE
            box[1] >= clip[3] || flat -> BELOW
            else -> ON
        }
    }

    /** Lowercase words of an id in order: split at non-alphanumerics, lower-to-upper case and letter/digit changes. */
    fun idWords(id: String): List<String> {
        val out = ArrayList<String>()
        val word = StringBuilder()
        var prev: Char? = null
        fun flush() {
            if (word.isNotEmpty()) out += word.toString()
            word.setLength(0)
        }
        for (ch in id) {
            if (!ch.isLetterOrDigit()) {
                flush()
                prev = null
                continue
            }
            val p = prev
            if (p != null && ((p.isLowerCase() && ch.isUpperCase()) || (p.isDigit() != ch.isDigit()))) flush()
            word.append(ch.lowercaseChar())
            prev = ch
        }
        flush()
        return out
    }

    /**
     * A generated hash token ("ad3f9e1c", "c9e1f3ad", a UUID group): hex digits only, at least 6 chars, with a letter
     * after its first digit. Not words (split at letter / digit changes, about 1 in 200 random hex ids would begin
     * or end with "ad"). "ad300x250", "ad123456", "facade" and "added" are not generated.
     */
    fun looksGenerated(token: String): Boolean {
        if (token.length < 6 || !token.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return false
        val d = token.indexOfFirst(Char::isDigit)
        return d >= 0 && token.substring(d).any(Char::isLetter)
    }

    /** The words of [viewId] that the id rule matches: UUIDs and generated tokens dropped. */
    fun idRuleWords(viewId: String): List<String> =
        viewId.replace(UUID, "-").split(NON_ALNUM).filter { it.isNotEmpty() && !looksGenerated(it) }.flatMap(::idWords)

    /**
     * An excluded web region (only for nodes that carry a chromeRole, i.e. web nodes). [role] is lowercase. [inContent]:
     * the node is inside a main or an article container of its document (sectioning roles then skip the first-word rule).
     */
    fun excludedRegion(role: String, viewId: String?, inContent: Boolean = false): Boolean {
        if (role in EXCLUDED_ROLES) return true
        if (viewId.isNullOrEmpty() || role in ID_RULE_EXEMPT_ROLES) return false
        val lower = viewId.lowercase()
        if (EXCLUDED_ID_PREFIXES.any { lower.startsWith(it) }) return true
        val section = inContent && role in SECTION_ROLES
        if (section && lower in EXCLUDED_SECTION_IDS) return true
        val words = idRuleWords(viewId)
        if (words.isEmpty()) return false
        if (words.last() in EXCLUDED_ID_LAST_WORDS) return true
        return !section && words.first() in EXCLUDED_ID_WORDS
    }

    /** SplitMix64 finalizer over (parent path, child index): position collisions are random (~2^-63), not structural. */
    fun mixPosition(parent: Long, index: Int): Long {
        var z = parent * -7046029254386353131L + index + 1L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun <N> walk(
        root: N,
        nodes: ScreenNodes<N>,
        mode: Mode,
        maxFetches: Int = MAX_FETCHES,
        maxDepth: Int = MAX_DEPTH,
        maxAdmitted: Int = MAX_ADMITTED,
    ): ScreenWalk<N> {
        val window = IntArray(4)
        nodes.boundsInScreen(root, window)
        val box = IntArray(4)
        val visits = ArrayList<ScreenNode<N>>()
        val fetched = ArrayList<N>()
        val stack = ArrayDeque<Frame<N>>()
        val docs = ArrayList<Doc>()
        val unseen = ArrayList<Unseen<N>>()
        val webHosts = ArrayList<IntArray>()
        var webContents = 0
        var fetches = 0
        var invisible = 0
        var offscreen = 0
        var flagPassed = 0
        var nativeNoArea = 0
        var sensitiveSkipped = 0
        var excluded = 0
        var skipSearches = 0
        var skipFallbacks = 0
        var belowStops = 0
        var budgetHit = false
        var admittedCapHit = false
        val windowHasArea = window[0] < window[2] && window[1] < window[3]

        /** Judges one node ([p] = its parent's frame, null for the root); returns where it lies for [p]'s scan. */
        fun admit(n: N, index: Int, p: Frame<N>?): Int {
            nodes.boundsInScreen(n, box)
            val clip = p?.clip ?: window
            val place = where(box, clip)
            val role = nodes.chromeRole(n)?.lowercase()
            val parentWeb = p?.web ?: -1
            val isWeb = parentWeb >= 0 || role != null
            val parentDoc = p?.doc ?: -1
            val parentExcluded = p?.excluded ?: false
            val parentSensitive = p?.sensitive ?: false
            val parentInMain = p?.inMain ?: false
            val parentInArticle = p?.inArticle ?: false
            // A main landmark of the parent's document, even when it is not on screen (rule 4).
            fun noteSkippedMain() {
                if (role == MAIN_ROLE && !parentExcluded && !parentSensitive && parentDoc >= 0) docs[parentDoc].hasMain = true
            }

            // A web subtree the walk does not enter: the landmark probe may look for a main in it (rule 4), unless it
            // cannot hold one of this document's (another document, an excluded region, a sensitive field).
            fun noteUnseen() {
                if (p == null || !p.probeable || role == MAIN_ROLE) return
                if (role != null && (role in DOCUMENT_ROOT_ROLES || role in FRAME_ROLES || excludedRegion(role, nodes.viewId(n), parentInMain || parentInArticle))) return
                if (nodes.editableField(n) || nodes.passwordField(n)) return
                val count = nodes.childCount(n)
                if (count > 0) unseen += Unseen(n, 0, count, parentDoc, parentInArticle || role == ARTICLE_ROLE, 1)
            }
            if (!nodes.visibleToUser(n)) {
                noteSkippedMain()
                noteUnseen()
                invisible++
                return place
            }
            val area = overlaps(box, if (isWeb) clip else window)
            if (isWeb && !area) {
                noteSkippedMain()
                noteUnseen()
                offscreen++
                return place
            }
            if (isWeb && parentWeb < 0) webHosts += clip.copyOf()
            val take = area && !nodes.offscreen(n)
            val editable = nodes.editableField(n)
            val ownSensitive = editable || nodes.passwordField(n)
            if (mode == Mode.TEXT && ownSensitive) {
                noteSkippedMain() // an editable main still scopes its document, as in the structure read
                sensitiveSkipped++
                return place
            }
            var inExcluded = parentExcluded
            if (role != null && !parentExcluded && excludedRegion(role, nodes.viewId(n), parentInMain || parentInArticle)) {
                excluded++
                if (mode == Mode.TEXT) return place
                inExcluded = true // structure: descend only to report input fields (rule 3)
            }
            val frameRole = role != null && role in FRAME_ROLES
            val startsDoc = role != null && (parentWeb < 0 || frameRole || (role in DOCUMENT_ROOT_ROLES && p?.frameDoc != true))
            val web = when {
                parentWeb >= 0 -> parentWeb
                role != null -> webContents++
                else -> -1
            }
            val doc = if (startsDoc) {
                docs += Doc(parentDoc, parentInMain, parentInArticle)
                docs.size - 1
            } else {
                parentDoc
            }
            val inMain = (!startsDoc && parentInMain) || role == MAIN_ROLE
            val inArticle = (!startsDoc && parentInArticle) || role == ARTICLE_ROLE
            if (role == MAIN_ROLE && !inExcluded && !parentSensitive && doc >= 0) docs[doc].hasMain = true
            val pos = when {
                !isWeb -> 0L
                parentWeb < 0 -> POSITION_SEED
                role == MAIN_ROLE -> POSITION_SEED
                role == ARTICLE_ROLE && !parentInMain && !parentInArticle -> POSITION_SEED
                else -> mixPosition(p?.pos ?: 0L, index)
            }
            val sensitive = parentSensitive || ownSensitive
            if (take && (!inExcluded || ownSensitive)) {
                visits += ScreenNode(
                    node = n,
                    left = box[0],
                    top = box[1],
                    right = box[2],
                    bottom = box[3],
                    sensitive = sensitive,
                    editable = editable,
                    ownText = role == null || role !in DOCUMENT_ROLES,
                    webContent = web,
                    doc = doc,
                    inMain = inMain,
                    inArticle = inArticle,
                    excluded = inExcluded,
                    position = if (isWeb) pos and Long.MAX_VALUE else -1L,
                )
            } else if (!take) {
                if (isWeb) flagPassed++ else nativeNoArea++
            }
            val depth = if (p == null) 0 else p.depth + 1
            if (depth < maxDepth) {
                // A native node's clip is its bounds within its parents' (and the window's), never larger.
                val childClip = if (isWeb) clip else intersect(box, clip)
                stack.addLast(Frame(n, depth, web, doc, inMain, inArticle, sensitive, inExcluded, pos, childClip, nodes.childCount(n), isWeb, startsDoc && frameRole))
            } else if (isWeb && doc >= 0 && nodes.childCount(n) > 0) {
                docs[doc].incomplete = true // its children are never judged (rule 4)
            }
            return place
        }

        /** A frame is done: the children it skipped are where the landmark probe may look (rule 4). */
        fun leave(f: Frame<N>) {
            if (!f.probeable) return
            if (f.skipTo > 0) unseen += Unseen(f.node, 0, f.skipTo, f.doc, f.inArticle, 0)
            if (f.stopFrom in 0 until f.count) unseen += Unseen(f.node, f.stopFrom, f.count, f.doc, f.inArticle, 0)
        }

        if (windowHasArea) admit(root, index = -1, p = null)
        while (stack.isNotEmpty()) {
            val f = stack.last()
            if (f.next >= f.count) {
                stack.removeLast()
                leave(f)
                continue
            }
            if (fetches >= maxFetches) {
                budgetHit = true
                break
            }
            if (visits.size >= maxAdmitted) {
                admittedCapHit = true
                break
            }
            if (f.isWeb && !f.searched) {
                f.searched = true
                if (f.count > SKIP_MIN_CHILDREN) {
                    // Binary search for the first child not above the visible bounds (rule 5); probes count as fetches.
                    var lo = 0
                    var hi = f.count
                    var ok = true
                    while (lo < hi) {
                        if (fetches >= maxFetches) {
                            ok = false
                            break
                        }
                        val mid = (lo + hi) ushr 1
                        val c = nodes.childAt(f.node, mid)
                        fetches++
                        if (c == null) {
                            ok = false
                            break
                        }
                        fetched += c
                        nodes.boundsInScreen(c, box)
                        if (where(box, f.clip) == ABOVE) lo = mid + 1 else hi = mid
                    }
                    skipSearches++
                    if (ok && lo >= f.count) {
                        // Every probe was above: either all children are, or the order is reversed (CSS column-reverse:
                        // DOM child 0 is the lowest). Child 0 decides: above -> nothing in here is on screen; else full scan.
                        val first = if (fetches < maxFetches) nodes.childAt(f.node, 0).also { fetches++ } else null
                        if (first != null) {
                            fetched += first
                            nodes.boundsInScreen(first, box)
                            if (where(box, f.clip) == ABOVE) {
                                f.next = f.count
                                f.skipTo = f.count
                            } else {
                                skipFallbacks++
                            }
                        }
                    } else {
                        val start = if (ok) maxOf(0, lo - SKIP_BACK) else 0
                        if (start > 0) {
                            f.next = start
                            f.verifyAt = start
                            f.skipTo = start
                        }
                    }
                }
                continue
            }
            val index = f.next++
            val child = nodes.childAt(f.node, index)
            fetches++
            if (child == null) continue
            fetched += child
            if (index == f.verifyAt) {
                f.verifyAt = -1
                nodes.boundsInScreen(child, box)
                if (where(box, f.clip) != ABOVE) {
                    // Not monotonic after all: scan this container from its first child.
                    f.next = 0
                    f.skipTo = 0
                    skipFallbacks++
                    continue
                }
            }
            val place = admit(child, index, f)
            if (f.isWeb) {
                when (place) {
                    ON -> {
                        f.sawOnScreen = true
                        f.belowRun = 0
                    }
                    BELOW -> {
                        f.belowRun++
                        if (f.sawOnScreen && f.belowRun >= BELOW_RUN_STOP && f.next < f.count) {
                            f.stopFrom = f.next
                            f.next = f.count
                            belowStops++
                        }
                    }
                    else -> f.belowRun = 0
                }
            }
        }
        // Stopped by a cap: every document still being walked has nodes that were never reached (rule 4).
        if (budgetHit || admittedCapHit) for (f in stack) if (f.doc >= 0) docs[f.doc].incomplete = true

        // Rule 4: scope per web document.
        for (v in visits) if (v.inArticle && v.doc >= 0 && !v.excluded && !v.sensitive) docs[v.doc].articleOnScreen = true

        // The landmark probe (rule 4): for a document with on-screen text whose main the walk never reached, look for one
        // where the walk did not go (pruned subtrees, skipped children): roles only, breadth first, bounded. Where it
        // would change nothing (a main already seen; a document left early with no article on screen) it does not run.
        val wanted = BooleanArray(docs.size)
        for (v in visits) {
            if (v.doc < 0 || v.excluded || v.sensitive || !v.ownText) continue
            var d = v.doc
            while (d >= 0 && !wanted[d]) {
                wanted[d] = true
                d = docs[d].parent
            }
        }
        fun probeWanted(d: Int): Boolean = wanted[d] && docs[d].let { !it.hasMain && (it.articleOnScreen || !it.incomplete) }
        var probeFetches = 0
        var probeMains = 0
        val queue = ArrayDeque<Unseen<N>>()
        for (u in unseen.sortedBy { it.depth }) if (probeWanted(u.doc)) queue.addLast(u) // skipped siblings first
        probe@ while (queue.isNotEmpty()) {
            val u = queue.removeFirst()
            if (!probeWanted(u.doc)) continue
            for (i in u.from until u.to) {
                if (probeFetches >= LANDMARK_PROBE_FETCHES) break@probe
                val k = nodes.childAt(u.node, i)
                probeFetches++
                fetches++
                if (k == null) continue
                fetched += k
                val role = nodes.chromeRole(k)?.lowercase()
                if (role == MAIN_ROLE) {
                    docs[u.doc].hasMain = true
                    probeMains++
                    break
                }
                if (u.depth >= LANDMARK_PROBE_DEPTH) continue
                if (role != null && (role in DOCUMENT_ROOT_ROLES || role in FRAME_ROLES || excludedRegion(role, nodes.viewId(k), u.inArticle))) continue
                if (nodes.editableField(k) || nodes.passwordField(k)) continue
                val count = nodes.childCount(k)
                if (count > 0) queue.addLast(Unseen(k, 0, count, u.doc, u.inArticle || role == ARTICLE_ROLE, u.depth + 1))
            }
        }

        fun accepts(d: Int, inMain: Boolean, inArticle: Boolean): Boolean {
            val x = docs[d]
            return when {
                x.hasMain -> inMain
                x.articleOnScreen || x.incomplete -> inArticle
                else -> true
            }
        }
        val docKept = BooleanArray(docs.size)
        for (d in docs.indices) {
            val x = docs[d]
            docKept[d] = x.parent < 0 || (docKept[x.parent] && accepts(x.parent, x.hostInMain, x.hostInArticle))
        }
        val kept = visits.filter { v ->
            when {
                mode == Mode.STRUCTURE && v.editable -> true
                v.excluded -> false
                v.doc < 0 -> true
                else -> docKept[v.doc] && accepts(v.doc, v.inMain, v.inArticle)
            }
        }
        val stats = ScreenWalkStats(
            fetches = fetches,
            admitted = visits.size,
            invisibleSkipped = invisible,
            offscreenSkipped = offscreen,
            offscreenFlagPassed = flagPassed,
            nativeNoAreaPassed = nativeNoArea,
            sensitiveSkipped = sensitiveSkipped,
            excludedSkipped = excluded,
            outOfScope = visits.size - kept.size,
            documents = docs.size,
            skipSearches = skipSearches,
            skipFallbacks = skipFallbacks,
            belowStops = belowStops,
            fetchBudgetHit = budgetHit,
            admittedCapHit = admittedCapHit,
            probeFetches = probeFetches,
            probeMains = probeMains,
            incompleteDocs = docs.count { it.incomplete },
        )
        return ScreenWalk(kept, fetched, stats, webHosts)
    }

    /**
     * The judged text of a TEXT walk: the kept nodes' own text in document order, one node per line, at most
     * [maxNodes] kept nodes examined and [maxChars] characters (the caps apply to on-screen nodes only).
     * UNREDACTED: it goes straight into the pipeline's redaction step and is never logged, stored or sent as is.
     */
    fun <N> joinText(walk: ScreenWalk<N>, nodes: ScreenNodes<N>, maxNodes: Int, maxChars: Int, mediaMinSidePx: Int = 0): String? {
        val out = StringBuilder()
        var examined = 0
        var images = 0
        fun line(s: CharSequence) {
            if (out.length >= maxChars) return
            if (out.isNotEmpty()) out.append('\n')
            out.append(s, 0, minOf(s.length, maxChars - out.length))
        }
        fun flushImages() {
            if (images > 0) line(MediaMarks.images(images))
            images = 0
        }
        for (v in walk.kept) {
            if (examined >= maxNodes || out.length >= maxChars) break
            examined++
            if (!v.ownText || v.sensitive || v.excluded) continue
            // An on-screen image / video gets the collection side's placeholder at its place (MediaMarks).
            if (mediaMinSidePx > 0) {
                when (MediaMarks.kindOf(nodes.className(v.node), nodes.chromeRole(v.node), nodes.textLength(v.node), v.right - v.left, v.bottom - v.top, mediaMinSidePx)) {
                    MediaMarks.Kind.IMAGE -> { images++; continue }
                    MediaMarks.Kind.VIDEO -> { flushImages(); line(MediaMarks.VIDEO); continue }
                    null -> Unit
                }
            }
            val text = nodes.text(v.node)
            if (!text.isNullOrBlank()) {
                flushImages()
                line(text)
            }
        }
        flushImages()
        return out.toString().ifBlank { null }
    }
}

/**
 * The media placeholders the training data has, written where an image or a video is on screen, so the model's F1
 * "missing media" signal survives on the phone. The rule follows the data-collection side, which marks attachments
 * "[image]", "[images:N]" (more than one) and "[video]", and writes "[image]" where a markdown image was. Here: a kept
 * node with no text whose class or web role is an image (not an image button) or a video, at least [kindOf]'s size
 * (icons and avatars are not media), at its place in document order; consecutive images become one "[images:N]".
 * contentDescription / alt text is never read.
 * Lives in ScreenTextWalk.kt because the testbed copies this one file, which may not import anything, into its own
 * sources (testbed CopyScreenTextWalk); so the video class hints are here too, and VideoSurfaces uses them.
 */
object MediaMarks {
    const val IMAGE: String = "[image]"
    const val VIDEO: String = "[video]"

    /** Below this the window-relative minimum is not trusted (a tiny or unknown window). */
    const val MIN_SIDE_FLOOR_PX: Int = 96

    enum class Kind { IMAGE, VIDEO }

    private val IMAGE_ROLES = setOf("image", "img", "graphics-document", "graphicsdocument", "canvas")
    private val VIDEO_ROLES = setOf("video")

    /** Class-name hints of a video surface (also VideoSurfaces.looksLikeVideo). */
    private val VIDEO_CLASS_HINTS = listOf("SurfaceView", "TextureView", "VideoView", "PlayerView", "VideoSurface")

    fun looksLikeVideo(className: String?): Boolean = className != null && VIDEO_CLASS_HINTS.any { className.contains(it) }

    fun images(n: Int): String = if (n > 1) "[images:$n]" else IMAGE

    /** The window-relative minimum width of a media node: a third of the window width (at least [MIN_SIDE_FLOOR_PX]). */
    fun minSideFor(windowWidth: Int): Int = maxOf(windowWidth / 3, MIN_SIDE_FLOOR_PX)

    /**
     * The placeholder kind of one node, or null: no text, an image / video class or web role, at least [minSidePx] wide and
     * half of that high.
     */
    fun kindOf(className: String?, chromeRole: String?, textLength: Int, width: Int, height: Int, minSidePx: Int): Kind? {
        if (textLength > 0 || minSidePx <= 0 || width < minSidePx || height < minSidePx / 2) return null
        val role = chromeRole?.lowercase()
        val cls = className.orEmpty()
        if (role in VIDEO_ROLES || looksLikeVideo(cls)) return Kind.VIDEO
        if (cls.contains("Button")) return null
        if (role in IMAGE_ROLES || cls.endsWith("ImageView") || cls.endsWith(".Image")) return Kind.IMAGE
        return null
    }
}
