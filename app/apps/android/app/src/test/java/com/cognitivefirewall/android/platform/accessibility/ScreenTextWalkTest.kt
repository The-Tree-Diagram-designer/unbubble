package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.overlay.OverlayPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-screen rule of [ScreenTextWalk] on fake trees that mimic
 * Chromium (Chrome / Android WebView: scrolled-off nodes reported visibleToUser = true as in Chromium's source, marked
 * with the offscreen extra and clipped to the viewport edge; chromeRole landmarks; nested iframes) and native views
 * (unchanged behaviour, checked against a copy of the earlier walk), plus the page-top regression and the fixes
 * (main before article, per-document scope, input fields of excluded regions, wide lists, the id rule, the host's
 * visible bounds, path-hash positions) and the later fixes (the landmark probe, documents left early, reversed
 * lists, iframes without a rootWebArea, the clipped host, section slugs, generated ids, SplitMix positions). All text is
 * synthetic.
 */
class ScreenTextWalkTest {

    // ---------------------------------------------------------------- fakes

    class FakeNode(
        val bounds: IntArray,
        val text: String? = null,
        val visible: Boolean = true,
        val offscreen: Boolean = false,
        val role: String? = null,
        val id: String? = null,
        val cls: String? = "android.view.View",
        val editable: Boolean = false,
        val password: Boolean = false,
        val children: MutableList<FakeNode> = mutableListOf(),
    ) {
        override fun toString(): String = "FakeNode(${role ?: cls})"
    }

    class FakeNodes : ScreenNodes<FakeNode> {
        var textCalls = 0
        var textLengthCalls = 0
        var fetches = 0
        val textRead = HashSet<FakeNode>()

        override fun visibleToUser(node: FakeNode) = node.visible
        override fun passwordField(node: FakeNode) = node.password
        override fun editableField(node: FakeNode) = node.editable
        override fun boundsInScreen(node: FakeNode, out: IntArray) {
            node.bounds.copyInto(out)
        }
        override fun offscreen(node: FakeNode) = node.offscreen
        override fun chromeRole(node: FakeNode) = node.role
        override fun viewId(node: FakeNode) = node.id
        override fun className(node: FakeNode) = node.cls
        override fun childCount(node: FakeNode) = node.children.size
        override fun childAt(node: FakeNode, index: Int): FakeNode? {
            fetches++
            return node.children.getOrNull(index)
        }
        override fun textLength(node: FakeNode): Int {
            textLengthCalls++
            return node.text?.length ?: 0
        }
        override fun text(node: FakeNode): CharSequence? {
            textCalls++
            textRead += node
            return node.text
        }
    }

    /** The earlier walks (AccessibilityNodeAccess.kt before the on-screen rule), for the regression and native-parity tests. */
    object Legacy {
        fun text(root: FakeNode, maxNodes: Int = 400, maxChars: Int = 4_000): String? {
            val out = StringBuilder()
            val stack = ArrayDeque<FakeNode>()
            val depths = ArrayDeque<Int>()
            var visited = 0
            stack.addLast(root)
            depths.addLast(0)
            while (stack.isNotEmpty() && visited < maxNodes && out.length < maxChars) {
                val node = stack.removeLast()
                val depth = depths.removeLast()
                visited++
                if (!node.visible || node.password || node.editable) continue
                val text = node.text
                if (!text.isNullOrBlank()) {
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(text, 0, minOf(text.length, maxChars - out.length))
                }
                if (!(depth < 48 && visited + stack.size < 600)) continue
                for (i in node.children.size - 1 downTo 0) {
                    stack.addLast(node.children[i])
                    depths.addLast(depth + 1)
                }
            }
            return out.toString().ifBlank { null }
        }

        fun structure(root: FakeNode): List<RegionNode> {
            val out = ArrayList<RegionNode>()
            val stack = ArrayDeque<FakeNode>()
            val depths = ArrayDeque<Int>()
            stack.addLast(root)
            depths.addLast(0)
            while (stack.isNotEmpty() && out.size < 400) {
                val node = stack.removeLast()
                val depth = depths.removeLast()
                if (!node.visible) continue
                val b = node.bounds
                val sensitive = node.password || node.editable
                out += RegionNode(IntRect(b[0], b[1], b[2], b[3]), node.cls, node.id, if (sensitive) 0 else node.text?.length ?: 0, true, node.editable)
                if (!(depth < 48 && out.size + stack.size < 600)) continue
                for (i in node.children.size - 1 downTo 0) {
                    stack.addLast(node.children[i])
                    depths.addLast(depth + 1)
                }
            }
            return out
        }
    }

    private fun box(l: Int, t: Int, r: Int, b: Int) = intArrayOf(l, t, r, b)

    private fun native(l: Int, t: Int, r: Int, b: Int, text: String? = null, cls: String = "android.widget.TextView", vararg kids: FakeNode) =
        FakeNode(box(l, t, r, b), text, cls = cls, children = kids.toMutableList())

    private fun textOf(root: FakeNode, nodes: FakeNodes = FakeNodes()): String? =
        ScreenTextWalk.joinText(ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.TEXT), nodes, 400, 4_000)

    private fun structureOf(root: FakeNode, nodes: FakeNodes = FakeNodes()): List<RegionNode> =
        regionNodesOf(ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.STRUCTURE), nodes, 400)

    private fun lines(text: String?): List<String> = text?.split('\n').orEmpty()

    /** Synthetic paragraph text with a leading marker: "<marker>: ..." padded to [length] chars. */
    private fun para(marker: String, length: Int = 200): String {
        val filler = " the synthetic council report lists figures for the river works and the new bridge"
        val sb = StringBuilder("$marker:")
        while (sb.length < length) sb.append(filler)
        return sb.substring(0, length)
    }

    private fun markers(text: String?): List<String> = lines(text).map { it.substringBefore(':') }

    // ------------------------------------------------- a Chromium page model

    /**
     * A browser-like window: native toolbar (URL field + one native text) above a WebView whose web viewport is
     * [VIEW_TOP, VIEW_BOTTOM). Web nodes are placed at document y and converted the way Chromium's
     * AccessibilityNodeInfoBuilder.convertWebRectToAndroidCoordinates does: offset by the scroll, CLIPPED to the
     * viewport (a scrolled-off node becomes a zero-height rect at the edge) and flagged with the offscreen extra.
     */
    class WebPage(private val scrollY: Int, private val offscreenExtra: Boolean = true) {
        fun place(docTop: Int, height: Int): Pair<IntArray, Boolean> {
            val top = VIEW_TOP + docTop - scrollY
            val bottom = top + height
            val off = bottom <= VIEW_TOP || top >= VIEW_BOTTOM
            return box(0, top.coerceIn(VIEW_TOP, VIEW_BOTTOM), W, bottom.coerceIn(VIEW_TOP, VIEW_BOTTOM)) to (off && offscreenExtra)
        }

        private fun box(l: Int, t: Int, r: Int, b: Int) = intArrayOf(l, t, r, b)

        fun node(docTop: Int, height: Int, role: String, text: String? = null, id: String? = null, visible: Boolean = true, editable: Boolean = false, kids: List<FakeNode> = emptyList()): FakeNode {
            val (b, off) = place(docTop, height)
            val cls = when (role) {
                "staticText", "paragraph", "heading" -> "android.widget.TextView"
                "textField" -> "android.widget.EditText"
                else -> "android.view.View"
            }
            return FakeNode(b, text, visible = visible, offscreen = off, role = role, id = id, cls = cls, editable = editable, children = kids.toMutableList())
        }

        /** A link: its text is in contentDescription (never read; not modelled), and again in its child static text. */
        fun link(docTop: Int, height: Int, text: String, id: String? = null) =
            node(docTop, height, "link", id = id, kids = listOf(node(docTop, height, "staticText", text)))

        companion object {
            const val W = 1080
            const val VIEW_TOP = 200
            const val VIEW_BOTTOM = 2400
        }
    }

    private class Layout {
        var y = 0
        fun take(h: Int): Int = y.also { y += h }
    }

    /**
     * The E7 page shape: header (banner + nav), main > article (h1, [paragraphs] paragraphs of [paraH] px, an ad slot
     * after paragraph 18, a named aside after 20, an embedded iframe after 22), comments section, footer.
     * Marker prefixes: P = article paragraph, H1, NAV, BRAND, AD, ASIDE, EMBED, CMT, FOOT.
     */
    private fun article(scrollY: Int, paragraphs: Int = 40, paraH: Int = 300, offscreenExtra: Boolean = true, toolbarText: Boolean = true): FakeNode {
        val p = WebPage(scrollY, offscreenExtra)
        val l = Layout()
        val headerTop = l.take(0)
        val brand = p.node(l.take(80), 80, "staticText", para("BRAND", 40))
        val navTop = l.y
        val navLinks = (1..5).map { p.link(l.take(60), 60, para("NAV$it", 30)) }
        val header = p.node(headerTop, l.y - headerTop, "banner", kids = listOf(brand, p.node(navTop, l.y - navTop, "navigation", id = "site-nav", kids = navLinks)))
        val mainTop = l.y
        val articleKids = ArrayList<FakeNode>()
        articleKids += p.node(l.take(120), 120, "heading", para("H1", 80))
        for (i in 1..paragraphs) {
            articleKids += p.node(l.take(paraH), paraH, "paragraph", para("P$i"))
            if (i == 18) {
                val t = l.take(250)
                articleKids += p.node(t, 250, "genericContainer", id = "ad-slot-mid", kids = listOf(p.node(t, 250, "staticText", para("AD", 60))))
            }
            if (i == 20) {
                val t = l.take(400)
                articleKids += p.node(t, 400, "complementary", id = "related-box", kids = listOf(p.node(t, 100, "heading", para("ASIDE0", 30)), p.link(t + 100, 300, para("ASIDE1", 60))))
            }
            if (i == 22) {
                val t = l.take(300)
                val inner = p.node(t, 300, "rootWebArea", text = para("EMBEDTITLE", 40), kids = listOf(p.node(t, 300, "paragraph", para("EMBED", 120))))
                articleKids += p.node(t, 300, "iframe", id = "embed-1", kids = listOf(inner))
            }
        }
        val articleNode = p.node(mainTop, l.y - mainTop, "article", id = "story", kids = articleKids)
        val main = p.node(mainTop, l.y - mainTop, "main", id = "content", kids = listOf(articleNode))
        val cTop = l.y
        val comments = (1..4).map { p.node(l.take(200), 200, "genericContainer", kids = listOf(p.node(l.y - 200, 200, "staticText", para("CMT$it", 120)))) }
        val commentsNode = p.node(cTop, l.y - cTop, "region", id = "comments", kids = listOf(p.node(cTop, 80, "heading", para("CMT0", 20))) + comments)
        val fTop = l.y
        val footer = p.node(l.take(300), 300, "contentInfo", kids = listOf(p.node(fTop, 300, "staticText", para("FOOT", 80))))
        val docH = l.y
        val doc = FakeNode(
            box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), para("TITLE", 40), role = "rootWebArea", cls = "android.webkit.WebView",
            children = mutableListOf(header, main, commentsNode, footer),
        )
        check(docH > 0)
        val webHost = FakeNode(box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), cls = "android.webkit.WebView", children = mutableListOf(doc))
        val toolbarKids = mutableListOf(FakeNode(box(150, 40, 900, 160), "example.test/article", cls = "android.widget.EditText", editable = true))
        if (toolbarText) toolbarKids += native(950, 40, 1060, 160, "TOOLBAR: 2")
        val toolbar = FakeNode(box(0, 0, WebPage.W, WebPage.VIEW_TOP), cls = "android.widget.LinearLayout", children = toolbarKids)
        return FakeNode(box(0, 0, WebPage.W, 2400), cls = "android.widget.FrameLayout", children = mutableListOf(toolbar, webHost))
    }

    /** Document y of paragraph [i]'s top in [article] with default sizes (header 380, h1 120, 300 px paragraphs + inserts). */
    private fun paragraphTop(i: Int): Int {
        var y = 380 + 120
        for (k in 1 until i) {
            y += 300
            if (k == 18) y += 250
            if (k == 20) y += 400
            if (k == 22) y += 300
        }
        return y
    }

    /** Which article paragraphs are on screen (share area with the viewport) at [scrollY]: ground truth by geometry. */
    private fun onScreenParagraphs(scrollY: Int, paragraphs: Int = 40): List<String> = (1..paragraphs).filter {
        val top = WebPage.VIEW_TOP + paragraphTop(it) - scrollY
        top + 300 > WebPage.VIEW_TOP && top < WebPage.VIEW_BOTTOM
    }.map { "P$it" }

    // ------------------------------------------------------------- Chromium

    @Test
    fun regressionTheOldWalkReadThePageTopOfAChromiumPageTheNewOneReadsTheViewport() {
        val scrollY = paragraphTop(26) - 50 // the middle of the article: P26.. on screen
        val root = article(scrollY)
        val expected = onScreenParagraphs(scrollY)
        assertTrue("several paragraphs on screen", expected.size >= 6)

        val legacy = markers(Legacy.text(root))
        assertTrue("old walk starts at the page top (title, brand, nav)", legacy.take(3) == listOf("TOOLBAR", "TITLE", "BRAND"))
        assertTrue("old walk read nav links", legacy.any { it.startsWith("NAV") })
        assertTrue("old walk never reached the paragraphs on screen", legacy.none { it in expected })

        val now = markers(textOf(root))
        assertEquals("native toolbar text + exactly the on-screen paragraphs, in order", listOf("TOOLBAR") + expected, now)
    }

    @Test
    fun theOffscreenExtraAloneExcludesANodeEvenWithBoundsInsideTheWindow() {
        val p = WebPage(0)
        val shown = p.node(0, 300, "paragraph", para("ON"))
        val flagged = FakeNode(box(0, 600, 1080, 900), para("FLAGGED"), offscreen = true, role = "paragraph")
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = mutableListOf(shown, flagged))))
        assertEquals(listOf("ON"), markers(textOf(root)))
    }

    @Test
    fun boundsOutsideTheWindowAloneExcludeANodeWhenThereIsNoOffscreenExtra() {
        // An older WebView without the extra: the clipped zero-height edge rect still shares no area with the window.
        val scrollY = paragraphTop(10)
        val root = article(scrollY, offscreenExtra = false)
        assertEquals(listOf("TOOLBAR") + onScreenParagraphs(scrollY), markers(textOf(root)))
        // Unclipped bounds fully below the window (no extra) are excluded too.
        val below = FakeNode(box(0, 2500, 1080, 2800), para("BELOW"), role = "paragraph")
        val root2 = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 0, 1080, 2400), role = "rootWebArea", children = mutableListOf(below))))
        assertNull(textOf(root2))
    }

    @Test
    fun aPartlyVisibleParagraphIsTakenWhole() {
        val scrollY = paragraphTop(5) + 250 // only the bottom 50 px of P5 are on screen
        val nodes = FakeNodes()
        val text = textOf(article(scrollY), nodes)
        val first = lines(text)[1]
        assertTrue(first.startsWith("P5:"))
        assertEquals(200, first.length)
    }

    @Test
    fun navAsideAdsCommentsFooterAndTheDocumentTitleAreNeverTaken() {
        for (scrollY in listOf(0, paragraphTop(18), paragraphTop(21), paragraphTop(38), 1_000_000)) {
            val got = markers(textOf(article(scrollY)))
            for (bad in listOf("TITLE", "BRAND", "NAV", "AD", "ASIDE", "CMT", "FOOT", "EMBEDTITLE")) {
                assertTrue("scroll $scrollY: no $bad in $got", got.none { it == bad || (it.startsWith(bad) && it.drop(bad.length).all(Char::isDigit) && bad != "P") })
            }
        }
    }

    @Test
    fun atThePageTopTheHeadlineAndFirstParagraphsAreTakenButNotTheHeaderOrNav() {
        assertEquals(listOf("TOOLBAR", "H1") + onScreenParagraphs(0), markers(textOf(article(0))))
    }

    @Test
    fun aroundTheAsideAndTheAdOnlyArticleTextAndTheEmbeddedFrameAreTaken() {
        val scrollY = paragraphTop(19) - 100
        val got = markers(textOf(article(scrollY)))
        val expected = onScreenParagraphs(scrollY)
        assertTrue("P19..P22 region on screen", expected.containsAll(listOf("P19", "P20", "P21", "P22")))
        assertTrue("the same-page iframe inside the article is part of it", "EMBED" in got)
        assertEquals(listOf("TOOLBAR") + expected, got.filter { it != "EMBED" })
    }

    @Test
    fun belowTheArticleCommentsAndFooterOnScreenGiveNoWebText() {
        val root = article(1_000_000) // scrolled to the very end: only comments / footer remain (main off screen)
        assertEquals(listOf("TOOLBAR"), markers(textOf(root)))
    }

    @Test
    fun atTheArticleEndTheLastParagraphIsTakenAndTheCommentsBelowItAreNot() {
        val scrollY = paragraphTop(40) - 200
        val got = markers(textOf(article(scrollY)))
        assertEquals(listOf("TOOLBAR") + onScreenParagraphs(scrollY), got)
        assertTrue("P40" in got)
    }

    @Test
    fun withoutAMainOrArticleContainerOnScreenAllOnScreenWebTextExceptExcludedRegionsIsTaken() {
        val p = WebPage(0)
        val doc = FakeNode(
            box(0, 200, 1080, 2400), para("TITLE", 30), role = "rootWebArea",
            children = mutableListOf(
                p.node(0, 200, "navigation", kids = listOf(p.link(0, 100, para("NAV1", 20)))),
                p.node(200, 300, "paragraph", para("A1")),
                p.node(500, 300, "genericContainer", kids = listOf(p.node(500, 300, "staticText", para("A2")))),
                p.node(800, 300, "complementary", kids = listOf(p.node(800, 300, "staticText", para("ASIDE", 40)))),
                p.node(1100, 300, "genericContainer", id = "disqus_thread", kids = listOf(p.node(1100, 300, "staticText", para("CMT", 40)))),
                p.node(1400, 200, "comment", kids = listOf(p.node(1400, 200, "staticText", para("CMT2", 40)))),
                p.node(1600, 300, "footer", kids = listOf(p.node(1600, 300, "staticText", para("FOOT", 40)))),
                p.node(1900, 100, "paragraph", para("A3")),
                p.node(5000, 300, "paragraph", para("OFF")),
            ),
        )
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertEquals(listOf("A1", "A2", "A3"), markers(textOf(root)))
    }

    @Test
    fun linkTextInsideTheArticleComesFromTheLinksChildTextNotContentDescription() {
        val p = WebPage(0)
        val paragraph = p.node(0, 300, "paragraph", kids = listOf(p.node(0, 100, "staticText", "L1: before"), p.link(100, 100, "L2: link words"), p.node(200, 100, "staticText", "L3: after")))
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = mutableListOf(p.node(0, 300, "main", kids = listOf(paragraph))))
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertEquals(listOf("L1", "L2", "L3"), markers(textOf(root)))
    }

    @Test
    fun nestedIframesInsideTheArticleAreKeptAdFramesAndFramesInExcludedRegionsAreNot() {
        val p = WebPage(0)
        fun frame(top: Int, id: String?, marker: String, nested: FakeNode? = null) = p.node(
            top, 300, "iframe", id = id,
            kids = listOf(p.node(top, 300, "rootWebArea", text = para("FRAMETITLE", 20), kids = listOfNotNull(p.node(top, 150, "paragraph", para(marker, 60)), nested))),
        )
        val deep = frame(150, null, "DEEP") // an iframe inside an iframe inside the article
        val articleNode = p.node(
            0, 1200, "article",
            kids = listOf(
                p.node(0, 100, "paragraph", para("A1")),
                frame(100, "embed-2", "EMBED", nested = deep),
                frame(400, "google_ads_iframe_/123/news_0", "ADFRAME"),
                p.node(700, 300, "complementary", kids = listOf(frame(700, null, "ASIDEFRAME"))),
                p.node(1000, 200, "paragraph", para("A2")),
            ),
        )
        val doc = FakeNode(box(0, 200, 1080, 2400), para("TITLE", 20), role = "rootWebArea", children = mutableListOf(p.node(0, 1200, "main", kids = listOf(articleNode))))
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertEquals(listOf("A1", "EMBED", "DEEP", "A2"), markers(textOf(root)))
    }

    @Test
    fun anIframeDocumentsOwnMainScopesOnlyThatDocumentNotThePageAroundIt() {
        // Review fix: an iframe document (embedded post, comments plugin) with its own main / article no longer scopes
        // the outer page; the outer page has no landmark, so its own on-screen text is kept, and the frame's main too.
        val p = WebPage(0)
        val inner = p.node(300, 600, "rootWebArea", text = para("FRAMETITLE", 20), kids = listOf(p.node(300, 50, "paragraph", para("INOUT", 40)), p.node(350, 550, "main", kids = listOf(p.node(350, 250, "paragraph", para("IN1")), p.node(600, 300, "paragraph", para("IN2"))))))
        val doc = FakeNode(
            box(0, 200, 1080, 2400), role = "rootWebArea",
            children = mutableListOf(p.node(0, 300, "paragraph", para("OUTER")), p.node(300, 600, "iframe", kids = listOf(inner)), p.node(900, 300, "paragraph", para("AFTER"))),
        )
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(native(0, 0, 1080, 200, "NATIVE: title"), doc))
        val walk = ScreenTextWalk.walk(root, FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(2, walk.stats.documents)
        // Inside the frame, its own main scopes the frame's document (INOUT is outside the frame's main).
        assertEquals(listOf("NATIVE", "OUTER", "IN1", "IN2", "AFTER"), markers(textOf(root)))
    }

    @Test
    fun aLandmarkFreePageWithAFrameHoldingAnArticleKeepsItsOwnParagraphs() {
        val p = WebPage(0)
        val inner = p.node(300, 400, "rootWebArea", kids = listOf(p.node(300, 400, "article", kids = listOf(p.node(300, 400, "paragraph", para("POST", 80))))))
        val doc = FakeNode(
            box(0, 200, 1080, 2400), role = "rootWebArea",
            children = mutableListOf(p.node(0, 300, "paragraph", para("A1")), p.node(300, 400, "iframe", kids = listOf(inner)), p.node(700, 300, "paragraph", para("A2"))),
        )
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertEquals(listOf("A1", "POST", "A2"), markers(textOf(root)))
    }

    @Test
    fun aFrameOutsideThePagesMainIsOutOfScopeWithEverythingInIt() {
        // The page has a main: an iframe after it (a comments plugin, a "more stories" widget) is dropped with its text,
        // even though the frame's own document has no landmark.
        val p = WebPage(0)
        val plugin = p.node(800, 600, "iframe", kids = listOf(p.node(800, 600, "rootWebArea", kids = listOf(p.node(800, 300, "paragraph", para("PLUGIN1")), p.node(1100, 300, "paragraph", para("PLUGIN2"))))))
        val doc = FakeNode(
            box(0, 200, 1080, 2400), role = "rootWebArea",
            children = mutableListOf(p.node(0, 800, "main", kids = listOf(p.node(0, 400, "paragraph", para("M1")), p.node(400, 400, "paragraph", para("M2")))), plugin),
        )
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertEquals(listOf("M1", "M2"), markers(textOf(root)))
    }

    @Test
    fun twoWebContentsAreScopedSeparately() {
        val p = WebPage(0)
        val withMain = FakeNode(box(0, 200, 1080, 1200), role = "rootWebArea", children = mutableListOf(p.node(0, 100, "paragraph", para("X1")), p.node(100, 300, "main", kids = listOf(p.node(100, 300, "paragraph", para("M1"))))))
        val plain = FakeNode(box(0, 1200, 1080, 2400), role = "rootWebArea", children = mutableListOf(FakeNode(box(0, 1300, 1080, 1500), para("Y1"), role = "paragraph")))
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 200, 1080, 1200), cls = "android.webkit.WebView", children = mutableListOf(withMain)), FakeNode(box(0, 1200, 1080, 2400), cls = "android.webkit.WebView", children = mutableListOf(plain))))
        assertEquals(listOf("M1", "Y1"), markers(textOf(root)))
    }

    @Test
    fun editableAndPasswordFieldsInsideTheArticleAreSkippedAndCssHiddenNodesToo() {
        val p = WebPage(0)
        val articleNode = p.node(
            0, 1200, "article",
            kids = listOf(
                p.node(0, 200, "paragraph", para("A1")),
                p.node(200, 200, "textField", text = para("TYPED", 30), editable = true, kids = listOf(p.node(200, 200, "staticText", para("TYPEDCHILD", 30)))),
                FakeNode(box(0, 600, 1080, 800), para("PASSWORD", 20), role = "textField", password = true),
                p.node(600, 200, "paragraph", para("HIDDEN"), visible = false),
                p.node(800, 200, "paragraph", para("A2")),
            ),
        )
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = mutableListOf(articleNode))
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        val nodes = FakeNodes()
        assertEquals(listOf("A1", "A2"), markers(textOf(root, nodes)))
        assertTrue("no text call on a sensitive or hidden node", nodes.textRead.none { it.text?.startsWith("TYPED") == true || it.password || !it.visible })
        // Structure: the field is reported (it must never be covered by a chip) with 0 chars, and so is its subtree.
        val s = structureOf(root)
        val fields = s.filter { it.editable }
        assertEquals(1, fields.size)
        assertEquals(0, fields.single().textChars)
        assertEquals(listOf(200, 200), s.filter { it.textChars > 0 }.map { it.textChars })
    }

    @Test
    fun theStructureReadNeverReadsTextOnlyLengthsOfOnScreenNodes() {
        val nodes = FakeNodes()
        val scrollY = paragraphTop(26) - 50
        val s = structureOf(article(scrollY), nodes)
        assertEquals(0, nodes.textCalls)
        assertTrue(nodes.textLengthCalls > 0)
        // Only on-screen nodes, and inside the web page only the article (plus the native toolbar and its URL field).
        val expected = onScreenParagraphs(scrollY).size
        val webText = s.filter { it.textChars == 200 }
        assertEquals(expected, webText.size)
        assertTrue(s.all { it.bounds.intersects(IntRect(0, 0, 1080, 2400)) })
        assertTrue("URL field kept for the chip's avoid list", s.any { it.editable })
    }

    @Test
    fun theTextReadReadsTextOnlyOfTheNodesItKeeps() {
        val nodes = FakeNodes()
        val scrollY = paragraphTop(26) - 50
        textOf(article(scrollY), nodes)
        val read = nodes.textRead.mapNotNull { it.text?.substringBefore(':') }.toSet()
        assertEquals((listOf("TOOLBAR") + onScreenParagraphs(scrollY)).toSet(), read)
    }

    @Test
    fun itemKeysAndTheJudgedTextChangeAsTheUserScrollsAWebPageEvenFarBelowTheFirst400Nodes() {
        val keys = ItemKeys { "salt" }
        val far1 = paragraphTop(560)
        val far2 = far1 + 2_000
        val a = article(far1, paragraphs = 600)
        val b = article(far2, paragraphs = 600)
        // Regression: the old structure (first 400 visible nodes, all clipped to the top edge) gave ONE key for both
        // positions, and the old text (page top) was identical too, so the second screen was a duplicate.
        assertEquals(keys.text("com.android.chrome", 7, Legacy.structure(a)), keys.text("com.android.chrome", 7, Legacy.structure(b)))
        assertEquals(Legacy.text(a), Legacy.text(b))
        // Now: different keys and different judged text.
        assertNotEquals(keys.text("com.android.chrome", 7, structureOf(a)), keys.text("com.android.chrome", 7, structureOf(b)))
        val ta = textOf(a)
        val tb = textOf(b)
        assertNotEquals(ta, tb)
        assertEquals(listOf("TOOLBAR") + onScreenParagraphs(far1, 600), markers(ta))
        assertEquals(listOf("TOOLBAR") + onScreenParagraphs(far2, 600), markers(tb))
        // A small scroll inside the same screen moves bounds: a new key (new dwell), same judged text (scan dedupe).
        val c = article(far1 + 40, paragraphs = 600)
        assertNotEquals(keys.text("com.android.chrome", 7, structureOf(a)), keys.text("com.android.chrome", 7, structureOf(c)))
        assertEquals(markers(ta), markers(textOf(c)))
    }

    @Test
    fun screensThatLookAlikeAtDifferentPositionsStillGetDifferentKeysFromTheDocumentPosition() {
        // Uniform paragraphs: scrolling by exactly 7 paragraphs gives the same bounds and text lengths on screen.
        val keys = ItemKeys { "salt" }
        val a = structureOf(article(paragraphTop(300), paragraphs = 600))
        val b = structureOf(article(paragraphTop(307), paragraphs = 600))
        assertEquals(a.map { it.copy(webPosition = -1) }, b.map { it.copy(webPosition = -1) })
        assertNotEquals(keys.text("com.android.chrome", 7, a), keys.text("com.android.chrome", 7, b))
        assertTrue(a.filter { it.textChars == 200 }.all { it.webPosition >= 0 })
        assertTrue("native nodes carry no position", a.filter { it.className == "android.widget.EditText" }.all { it.webPosition == -1L })
    }

    @Test
    fun theWalkReachesTheViewportOfAVeryLongPageWithinItsFetchBudget() {
        val scrollY = paragraphTop(1_400)
        val nodes = FakeNodes()
        val walk = ScreenTextWalk.walk(article(scrollY, paragraphs = 1_500), nodes, ScreenTextWalk.Mode.TEXT)
        assertFalse(walk.stats.fetchBudgetHit)
        assertEquals(walk.fetched.size, nodes.fetches)
        assertEquals(listOf("TOOLBAR") + onScreenParagraphs(scrollY, 1_500), markers(ScreenTextWalk.joinText(walk, nodes, 400, 4_000)))
        // Review fix: the article's 1,500 children are entered by a binary search, and left after a run below the screen.
        assertEquals(1, walk.stats.skipSearches)
        assertEquals(0, walk.stats.skipFallbacks)
        assertEquals(1, walk.stats.belowStops)
        assertTrue("fetches ${walk.stats.fetches}", walk.stats.fetches < 100)
    }

    /** [n] flat sibling paragraphs of [h] px directly under the web document, scrolled so paragraph [at] is at the top. */
    private fun flatPage(n: Int, at: Int, h: Int = 100): FakeNode {
        val p = WebPage(scrollY = (at - 1) * h)
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = (1..n).map { p.node((it - 1) * h, h, "paragraph", "F$it: x") }.toMutableList())
        return FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 200, 1080, 2400), cls = "android.webkit.WebView", children = mutableListOf(doc))))
    }

    @Test
    fun aWideFlatListReachesItsViewportInFewFetchesWhereverItIsScrolled() {
        // Review fix: before, every off-screen sibling cost one getChild, so 2,000 siblings above the viewport used up
        // the whole budget and the step ended with no text. Now: a binary search, then a stop after the viewport.
        for (at in listOf(1, 3_000, 4_000, 4_979)) {
            val nodes = FakeNodes()
            val walk = ScreenTextWalk.walk(flatPage(5_000, at), nodes, ScreenTextWalk.Mode.TEXT)
            val expected = (at until minOf(5_001, at + 22)).map { "F$it" } // 22 paragraphs of 100 px fill 2,200 px
            assertEquals("at $at", expected, markers(ScreenTextWalk.joinText(walk, nodes, 400, 4_000)))
            // Plus at most 64 role reads: the page has no main, so the landmark probe looks at the skipped children.
            assertTrue("at $at: ${walk.stats.fetches} fetches", walk.stats.fetches - walk.stats.probeFetches < 100)
            assertTrue(walk.stats.probeFetches <= ScreenTextWalk.LANDMARK_PROBE_FETCHES)
            assertFalse(walk.stats.fetchBudgetHit)
            assertEquals(nodes.fetches, walk.fetched.size)
        }
    }

    @Test
    fun aWideContainerThatIsNotInDocumentOrderOnScreenFallsBackToAFullScan() {
        // 300 children: 0..149 above the viewport except child 142 (a fixed element on screen), 150..155 on screen.
        val above = box(0, 200, 1080, 200)
        val kids = (0 until 300).map { i ->
            when {
                i == 142 -> FakeNode(box(0, 2300, 1080, 2400), "FIXED: x", role = "staticText")
                i < 150 -> FakeNode(above, "U$i: x", visible = false, offscreen = true, role = "paragraph")
                i < 156 -> FakeNode(box(0, 200 + (i - 150) * 100, 1080, 300 + (i - 150) * 100), "S$i: x", role = "paragraph")
                else -> FakeNode(box(0, 2400, 1080, 2400), "B$i: x", visible = false, offscreen = true, role = "paragraph")
            }
        }
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = kids.toMutableList())))
        val walk = ScreenTextWalk.walk(root, FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(1, walk.stats.skipFallbacks)
        assertEquals(listOf("FIXED", "S150", "S151", "S152", "S153", "S154", "S155"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
    }

    @Test
    fun whereSortsChromiumEdgeRectsAboveOrBelowByTheEdgeTheyAreClippedTo() {
        val clip = box(0, 200, 1080, 2400)
        assertEquals(ScreenTextWalk.ABOVE, ScreenTextWalk.where(box(0, 200, 1080, 200), clip))
        assertEquals(ScreenTextWalk.ABOVE, ScreenTextWalk.where(box(0, 0, 1080, 150), clip))
        assertEquals(ScreenTextWalk.BELOW, ScreenTextWalk.where(box(0, 2400, 1080, 2400), clip))
        assertEquals(ScreenTextWalk.BELOW, ScreenTextWalk.where(box(0, 2337, 1080, 2337), clip)) // a viewport edge inside the host
        assertEquals(ScreenTextWalk.ABOVE, ScreenTextWalk.where(box(0, 263, 1080, 263), clip))
        assertEquals(ScreenTextWalk.ON, ScreenTextWalk.where(box(0, 2300, 1080, 2500), clip))
        assertEquals(ScreenTextWalk.ON, ScreenTextWalk.where(box(1080, 900, 1080, 1000), clip)) // clipped sideways only
    }

    @Test
    fun theFetchBudgetStopsAPathologicalTreeAndEveryFetchedNodeIsReturnedForRelease() {
        val p = WebPage(0)
        val many = (1..5_000).map { p.node(10_000 + it * 10, 10, "paragraph", "X$it") } // all off screen, below
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = many.toMutableList())
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        val nodes = FakeNodes()
        val walk = ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.TEXT)
        assertTrue(walk.stats.fetchBudgetHit)
        assertEquals(ScreenTextWalk.MAX_FETCHES, walk.stats.fetches)
        assertEquals(nodes.fetches, walk.fetched.size)
        assertNull(ScreenTextWalk.joinText(walk, nodes, 400, 4_000))
    }

    @Test
    fun theNodeAndCharCapsApplyToOnScreenNodesOnly() {
        // 1,000 off-screen nodes above, then 500 small on-screen ones: the old walk spent its 400 nodes above.
        val above = (1..1_000).map { FakeNode(box(0, 200, 1080, 200), "U$it: above", offscreen = true, role = "paragraph") }
        val shown = (1..500).map { FakeNode(box(0, 200 + it * 4, 1080, 204 + it * 4), "S$it: x", role = "staticText") }
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = (above + shown).toMutableList())
        val root = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc))
        assertTrue(markers(Legacy.text(root)).none { it.startsWith("S") })
        val got = markers(textOf(root))
        // The root, the web document and 398 paragraphs are the 400 kept nodes examined.
        assertEquals((1..398).map { "S$it" }, got)
        // Char cap: 4,000 chars of on-screen text at most.
        val long = (1..30).map { FakeNode(box(0, 200 + it * 50, 1080, 250 + it * 50), para("L$it", 300), role = "paragraph") }
        val root2 = FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = long.toMutableList())))
        val text = textOf(root2)!!
        assertEquals(4_000, text.length)
        assertEquals("L1", markers(text).first())
    }

    @Test
    fun theWalkCollectsAtMost800OnScreenNodesSoABigNativeScreenStaysBounded() {
        val rows = (1..1_500).map { FakeNode(box(0, it, 1080, it + 1), "N$it: x", cls = "android.widget.TextView") }
        val root = FakeNode(box(0, 0, 1080, 2400), cls = "android.widget.FrameLayout", children = rows.toMutableList())
        val nodes = FakeNodes()
        val walk = ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.STRUCTURE)
        assertTrue(walk.stats.admittedCapHit)
        assertFalse(walk.stats.fetchBudgetHit)
        assertEquals(ScreenTextWalk.MAX_ADMITTED, walk.kept.size)
        assertEquals(ScreenTextWalk.MAX_ADMITTED - 1, nodes.fetches) // no getChild call after the cap
        assertEquals(400, regionNodesOf(walk, nodes, 400).size)
        // The text read still takes the first 400 kept nodes (the root and 399 rows), in document order.
        assertEquals((1..399).map { "N$it" }, markers(textOf(root)))
    }

    @Test
    fun anEmptyOrInvisibleRootReadsNothing() {
        assertNull(textOf(FakeNode(box(0, 0, 0, 0), "X", children = mutableListOf(native(0, 0, 100, 100, "Y")))))
        assertNull(textOf(FakeNode(box(0, 0, 1080, 2400), "X", visible = false, children = mutableListOf(native(0, 0, 100, 100, "Y")))))
        assertTrue(structureOf(FakeNode(box(0, 0, 0, 0), "X")).isEmpty())
    }

    @Test
    fun theDepthBoundStillHolds() {
        var leaf = native(0, 0, 100, 100, "DEEP: x")
        repeat(60) { leaf = native(0, 0, 100, 100, null, "android.widget.FrameLayout", leaf) }
        assertNull(textOf(FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(leaf))))
    }

    // --------------------------------------------------------------- native

    /** A native screen: list rows (only attached rows exist), an invisible view, input and password fields. */
    private fun nativeScreen(): FakeNode {
        val rows = (1..6).map { i -> native(0, 200 + (i - 1) * 380, 1080, 200 + i * 380, null, "android.widget.LinearLayout", native(40, 210 + (i - 1) * 380, 1040, 300 + (i - 1) * 380, "R$i: author"), native(40, 300 + (i - 1) * 380, 1040, 560 + (i - 1) * 380, para("R${i}body", 180))) }
        val partial = native(0, 2300, 1080, 2400, para("PARTIAL", 900)) // only 100 px visible: its FULL text is exposed
        val list = FakeNode(box(0, 200, 1080, 2400), cls = "androidx.recyclerview.widget.RecyclerView", children = (rows + partial).toMutableList())
        val hidden = FakeNode(box(0, 0, 1080, 200), "HIDDEN: x", visible = false, cls = "android.widget.TextView")
        val input = FakeNode(box(0, 0, 800, 200), "TYPED: draft", cls = "android.widget.EditText", editable = true)
        val pin = FakeNode(box(800, 0, 1080, 200), "1234", cls = "android.widget.EditText", password = true)
        val title = native(0, 0, 1080, 200, "TITLE: feed")
        return FakeNode(box(0, 0, 1080, 2400), cls = "android.widget.FrameLayout", children = mutableListOf(title, hidden, input, pin, list))
    }

    @Test
    fun nativeViewsTextIsUnchanged() {
        val root = nativeScreen()
        assertEquals(Legacy.text(root), textOf(root))
        assertTrue(markers(textOf(root)).containsAll(listOf("TITLE", "R1", "R6body", "PARTIAL")))
        assertTrue(lines(textOf(root)).any { it.startsWith("PARTIAL") && it.length == 900 })
        assertTrue(markers(textOf(root)).none { it in setOf("HIDDEN", "TYPED") || it.startsWith("1234") })
    }

    @Test
    fun nativeViewsStructureAndItemKeyAreUnchanged() {
        val root = nativeScreen()
        assertEquals(Legacy.structure(root), structureOf(root))
        val keys = ItemKeys { "salt" }
        assertEquals(keys.text("com.example.news", 3, Legacy.structure(root)), keys.text("com.example.news", 3, structureOf(root)))
    }

    @Test
    fun nativeIdsThatLookLikeAdsOrCommentsAreNotExcluded() {
        // Native nodes carry no chromeRole: the web region rules never apply to them (behaviour unchanged).
        val root = FakeNode(
            box(0, 0, 1080, 2400),
            children = mutableListOf(FakeNode(box(0, 0, 1080, 400), "C1: comment text", id = "com.example.social:id/comments", cls = "android.widget.TextView"), FakeNode(box(0, 400, 1080, 800), "A1: ad text", id = "com.example.social:id/ad_banner", cls = "android.widget.TextView")),
        )
        assertEquals(listOf("C1", "A1"), markers(textOf(root)))
    }

    // ------------------------------------------------------------------ ids

    @Test
    fun idWordsSplitHtmlIdsSoOnlyWholeWordsMatch() {
        assertEquals(listOf("div", "gpt", "ad", "123"), ScreenTextWalk.idWords("div-gpt-ad-123"))
        assertEquals(listOf("comment", "list"), ScreenTextWalk.idWords("commentList"))
        assertEquals(listOf("ad", "300", "x", "250"), ScreenTextWalk.idWords("ad300x250"))
        for (bad in listOf(
            "google_ads_iframe_/1/x", "div-gpt-ad-123", "comments", "disqus_thread", "respond", "ad-slot-mid", "ad300x250",
            "commentList", "top-ad", "article-comments", "sidebar", "sidebar-left", "related-box", "aside-box", "aswift_0",
            "taboola-below-article", "outbrain_widget_1", "sponsored-links",
        )) {
            assertTrue(bad, ScreenTextWalk.excludedRegion("genericcontainer", bad))
        }
        assertTrue(ScreenTextWalk.excludedRegion("iframe", "aswift_2"))
        assertTrue(ScreenTextWalk.excludedRegion("region", "comments"))
        assertTrue(ScreenTextWalk.excludedRegion("navigation", null))
        assertTrue(ScreenTextWalk.excludedRegion("header", null))
        assertTrue(ScreenTextWalk.excludedRegion("banner", "masthead"))
        // Review fix: one id word anywhere no longer cuts a region. A word in the middle or at the end (except ad /
        // comments) does not, and the id rule never applies to main, article, document roots or text-level nodes.
        for (fine in listOf(
            "header", "read-more", "loadMore", "add-to-cart", "shadow", "article-body", "headline", "story", "p17", "main",
            "layout-with-sidebar", "page-with-related-links", "how-ad-revenue-works", "no-ads-here-layout",
        )) {
            assertFalse(fine, ScreenTextWalk.excludedRegion("genericcontainer", fine))
        }
        for (role in listOf("main", "article", "heading", "paragraph", "statictext", "link", "rootwebarea")) {
            assertFalse(role, ScreenTextWalk.excludedRegion(role, "comments"))
            assertFalse(role, ScreenTextWalk.excludedRegion(role, "ad-slot"))
        }
        assertFalse("section headers inside an article stay readable", ScreenTextWalk.excludedRegion("sectionheader", null))
    }

    @Test
    fun aMainWrappedInASidebarLayoutAndASluggedHeadingAreKept() {
        val p = WebPage(0)
        val main = p.node(
            0, 900, "main",
            kids = listOf(p.node(0, 100, "heading", para("H2", 40), id = "Related_research"), p.node(100, 300, "paragraph", para("M1")), p.node(400, 300, "genericContainer", id = "how-ad-revenue-works", kids = listOf(p.node(400, 300, "paragraph", para("M2"))))),
        )
        val layout = p.node(0, 1200, "genericContainer", id = "layout-with-sidebar", kids = listOf(main, p.node(900, 300, "genericContainer", id = "sidebar-right", kids = listOf(p.node(900, 300, "staticText", para("SIDE", 40))))))
        val doc = FakeNode(box(0, 200, 1080, 2400), role = "rootWebArea", children = mutableListOf(layout))
        assertEquals(listOf("H2", "M1", "M2"), markers(textOf(FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc)))))
    }

    @Test
    fun chromeRolesAreMatchedCaseInsensitively() {
        val p = WebPage(0)
        val doc = FakeNode(
            box(0, 200, 1080, 2400), role = "rootWebArea",
            children = mutableListOf(p.node(0, 200, "contentInfo", kids = listOf(p.node(0, 200, "staticText", para("FOOT", 20)))), p.node(200, 300, "Main", kids = listOf(p.node(200, 300, "paragraph", para("M1"))))),
        )
        assertEquals(listOf("M1"), markers(textOf(FakeNode(box(0, 0, 1080, 2400), children = mutableListOf(doc)))))
    }

    // ------------------------------------------------- scope

    /** A web page in a WebView host under a native toolbar: doc children as given; window 0..2400, web viewport 200..2400. */
    private fun page(vararg kids: FakeNode, toolbar: Boolean = true): FakeNode {
        val doc = FakeNode(box(0, 200, 1080, 2400), para("TITLE", 30), role = "rootWebArea", children = kids.toMutableList())
        val host = FakeNode(box(0, 200, 1080, 2400), cls = "android.webkit.WebView", children = mutableListOf(doc))
        val top = mutableListOf<FakeNode>()
        if (toolbar) top += native(0, 0, 1080, 200, "TOOLBAR: 1")
        return FakeNode(box(0, 0, 1080, 2400), cls = "android.widget.FrameLayout", children = (top + host).toMutableList())
    }

    @Test
    fun mainTakesPrecedenceOverArticlesSoTeaserCardsAfterTheStoryAreNotTaken() {
        // The last paragraphs of the story and "More stories" <article> cards outside main share one screen.
        val p = WebPage(0)
        val story = p.node(0, 900, "main", kids = listOf(p.node(0, 900, "article", kids = listOf(p.node(0, 300, "paragraph", para("P1")), p.node(300, 600, "paragraph", para("P2"))))))
        val more = p.node(900, 1200, "region", kids = listOf(p.node(900, 100, "heading", para("MOREH", 30))) + (1..3).map { p.node(1000 + (it - 1) * 300, 300, "article", kids = listOf(p.node(1000 + (it - 1) * 300, 300, "heading", para("TEASE$it", 60)))) })
        assertEquals(listOf("TOOLBAR", "P1", "P2"), markers(textOf(page(story, more))))
        // Before the fix every <article> counted as the article: the teaser cards were judged with the story.
    }

    @Test
    fun scrolledPastMainIntoAnUnlabelledSectionThePageGivesNoWebText() {
        // Main is above the viewport (its role is still read when it is skipped); an id-less comments section and a
        // "more stories" list below it are on screen. Both ways a platform reports the skipped main are covered.
        for (mainVisibleFlag in listOf(false, true)) {
            val p = WebPage(scrollY = 3_000)
            val main = p.node(0, 2_000, "main", visible = mainVisibleFlag, kids = listOf(p.node(0, 2_000, "paragraph", para("P1"))))
            val talk = p.node(2_000, 1_200, "region", kids = (1..4).map { p.node(2_000 + (it - 1) * 300, 300, "genericContainer", kids = listOf(p.node(2_000 + (it - 1) * 300, 300, "staticText", para("CMT$it", 80)))) })
            val field = p.node(3_200, 200, "textField", editable = true)
            val list = p.node(3_400, 900, "list", kids = (1..3).map { p.node(3_400 + (it - 1) * 300, 300, "listItem", kids = listOf(p.link(3_400 + (it - 1) * 300, 300, para("MORE$it", 60)))) })
            val root = page(main, talk, field, list)
            assertEquals("main visibleToUser=$mainVisibleFlag", listOf("TOOLBAR"), markers(textOf(root)))
            // Structure: no web text lengths, but the input field stays in the chip's avoid list.
            val s = structureOf(root)
            assertTrue(s.filter { it.web }.all { it.textChars == 0 })
            assertEquals(1, s.count { it.web && it.editable })
        }
    }

    @Test
    fun withoutMainAnArticleOnScreenScopesThePageAndWithNeitherAllNonExcludedTextIsTaken() {
        val p = WebPage(0)
        val story = p.node(0, 600, "article", kids = listOf(p.node(0, 300, "paragraph", para("A1")), p.node(300, 300, "paragraph", para("A2"))))
        val talk = p.node(600, 600, "region", kids = listOf(p.node(600, 600, "staticText", para("CMT1", 80))))
        val other = p.node(1_200, 300, "genericContainer", kids = listOf(p.node(1_200, 300, "staticText", para("OTHER", 80))))
        assertEquals(listOf("TOOLBAR", "A1", "A2"), markers(textOf(page(story, talk, other))))
        // Scrolled past the article (no main on the page): everything not excluded on screen is judged.
        val q = WebPage(scrollY = 600)
        val story2 = q.node(0, 600, "article", kids = listOf(q.node(0, 600, "paragraph", para("A1"))))
        val talk2 = q.node(600, 600, "region", kids = listOf(q.node(600, 600, "staticText", para("CMT1", 80))))
        assertEquals(listOf("TOOLBAR", "CMT1"), markers(textOf(page(story2, talk2))))
    }

    @Test
    fun knownGapAClassOnlyCommentsSectionInsideMainIsRead() {
        // chromeRole and the HTML id cannot tell a comments section that has neither: inside main, it is judged with the
        // article (a known limit). A comments section with an id is not.
        val p = WebPage(0)
        val main = p.node(
            0, 1_500, "main",
            kids = listOf(
                p.node(0, 600, "article", kids = listOf(p.node(0, 600, "paragraph", para("P1")))),
                p.node(600, 400, "region", kids = listOf(p.node(600, 400, "article", kids = listOf(p.node(600, 400, "staticText", para("CMTCLASS", 80)))))),
                p.node(1_000, 500, "region", id = "comments", kids = listOf(p.node(1_000, 500, "article", kids = listOf(p.node(1_000, 500, "staticText", para("CMTID", 80)))))),
            ),
        )
        assertEquals(listOf("TOOLBAR", "P1", "CMTCLASS"), markers(textOf(page(main))))
    }

    @Test
    fun knownGapAnUnnamedAsideInsideTheArticleIsReadUnlessItsIdNamesIt() {
        // Blink exposes an <aside> inside an <article> without a name as a generic container: it is judged.
        val p = WebPage(0)
        val story = p.node(
            0, 1_200, "article",
            kids = listOf(
                p.node(0, 300, "paragraph", para("A1")),
                p.node(300, 300, "genericContainer", kids = listOf(p.node(300, 300, "staticText", para("PULLQ", 60)))),
                p.node(600, 300, "genericContainer", id = "aside-promo", kids = listOf(p.node(600, 300, "staticText", para("PROMO", 60)))),
                p.node(900, 300, "paragraph", para("A2")),
            ),
        )
        assertEquals(listOf("TOOLBAR", "A1", "PULLQ", "A2"), markers(textOf(page(story))))
    }

    @Test
    fun thePageHeaderIsNotReadOnAPageWithoutMain() {
        val p = WebPage(0)
        val header = p.node(0, 200, "header", kids = listOf(p.node(0, 100, "staticText", para("BRAND", 30)), p.link(100, 100, para("HLINK", 20))))
        val banner = p.node(200, 100, "banner", kids = listOf(p.node(200, 100, "staticText", para("BANNER", 30))))
        assertEquals(listOf("TOOLBAR", "A1", "A2"), markers(textOf(page(header, banner, p.node(300, 300, "paragraph", para("A1")), p.node(600, 300, "paragraph", para("A2"))))))
    }

    // ---------------------------------------- on-screen rule

    @Test
    fun aContainerFlaggedOffscreenButOnScreenIsNotTakenButItsChildrenAre() {
        // Chromium also sets the offscreen extra on zero-size containers (display: contents wrappers) and gives them the
        // bounds of a sized ancestor: the paragraphs inside must still be judged on their own.
        val p = WebPage(0)
        val main = FakeNode(
            box(0, 200, 1080, 2400), offscreen = true, role = "main",
            children = mutableListOf(p.node(0, 300, "paragraph", para("M1")), FakeNode(box(0, 500, 1080, 800), para("M2"), role = "paragraph"), FakeNode(box(0, 800, 1080, 1000), para("FLAGGED"), offscreen = true, role = "paragraph")),
        )
        val root = page(p.node(0, 100, "paragraph", para("OUT", 40)), main)
        val walk = ScreenTextWalk.walk(root, FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("TOOLBAR", "M1", "M2"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        assertEquals(2, walk.stats.offscreenFlagPassed) // the main (descended) and the flagged leaf
    }

    @Test
    fun aVisibleNativeNodeWithNoAreaIsNotTakenButItsOnScreenChildrenAre() {
        val child = native(0, 200, 1080, 400, "C1: x")
        val zero = FakeNode(box(0, 0, 0, 0), "ZERO: own text", cls = "android.widget.FrameLayout", children = mutableListOf(child))
        val root = FakeNode(box(0, 0, 1080, 2400), cls = "android.widget.FrameLayout", children = mutableListOf(zero, native(0, 400, 1080, 600, "C2: x")))
        val walk = ScreenTextWalk.walk(root, FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("C1", "C2"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        assertEquals(1, walk.stats.nativeNoAreaPassed)
        // The earlier walk also read the zero-area node's own text; its children were read either way.
        assertEquals(listOf("ZERO", "C1", "C2"), markers(Legacy.text(root)))
        assertEquals(3, structureOf(root).size) // root, C1, C2 (not the zero-area node)
    }

    @Test
    fun webContentOutsideTheHostsClippedBoundsIsNotOnScreen() {
        // An in-app WebView laid out taller than its visible part (native scroll container): Chromium's viewport is the
        // whole WebView, so nothing is flagged; the host's visible bounds (200..2000) decide instead of the window. A
        // native bar drawn OVER the WebView as a sibling would not clip them (known gap, rule 1).
        val doc = FakeNode(
            box(0, 200, 1080, 2000), role = "rootWebArea",
            children = mutableListOf(
                FakeNode(box(0, 200, 1080, 1000), para("P1"), role = "paragraph"),
                FakeNode(box(0, 1800, 1080, 2100), para("P2"), role = "paragraph"), // partly visible: taken
                FakeNode(box(0, 2100, 1080, 2300), para("P3"), role = "paragraph"), // under the native bar: not taken
            ),
        )
        val host = FakeNode(box(0, 200, 1080, 2000), cls = "android.webkit.WebView", children = mutableListOf(doc))
        val bar = native(0, 2000, 1080, 2400, "BAR: x")
        val root = FakeNode(box(0, 0, 1080, 2400), cls = "android.widget.FrameLayout", children = mutableListOf(native(0, 0, 1080, 200, "TITLE: x"), host, bar))
        assertEquals(listOf("TITLE", "P1", "P2", "BAR"), markers(textOf(root)))
    }

    // ------------------------------------- structure and keys

    @Test
    fun theStructureReadKeepsInputFieldsOfExcludedRegionsForTheChipWithoutReadingTheRegions() {
        fun build(withFields: Boolean): FakeNode {
            val p = WebPage(0)
            val navKids = mutableListOf(p.link(0, 100, para("NAV1", 20)))
            if (withFields) navKids += p.node(0, 100, "textField", editable = true, id = "site-search")
            val header = p.node(0, 100, "header", kids = listOf(p.node(0, 100, "navigation", kids = navKids)))
            val main = p.node(110, 900, "main", kids = listOf(p.node(110, 400, "paragraph", para("P1")), p.node(510, 500, "paragraph", para("P2"))))
            val talkKids = mutableListOf(p.node(1_010, 300, "staticText", para("CMT1", 80)))
            if (withFields) talkKids += p.node(1_310, 200, "textField", editable = true, kids = listOf(p.node(1_310, 200, "staticText", para("DRAFT", 20))))
            val talk = p.node(1_010, 500, "region", id = "comments", kids = talkKids)
            return page(header, main, talk, toolbar = false)
        }
        val nodes = FakeNodes()
        val s = structureOf(build(withFields = true), nodes)
        val fields = s.filter { it.web && it.editable }
        assertEquals(2, fields.size)
        assertTrue(fields.all { it.textChars == 0 })
        assertEquals(0, nodes.textCalls)
        val lengthOf = s.filter { it.textChars > 0 }.map { it.textChars }
        assertEquals("only the article's lengths", listOf(200, 200), lengthOf)
        // The fields carry no text, so the item key is the key of the same page without them.
        val keys = ItemKeys { "salt" }
        assertEquals(keys.text("com.android.chrome", 7, structureOf(build(withFields = false))), keys.text("com.android.chrome", 7, s))
        // The chip never covers them: above the content would hit the search box, so it goes below.
        val window = IntRect(0, 0, 1080, 2400)
        val content = s.filter { it.textChars > 0 }.map { it.bounds }.reduce { a, b -> IntRect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
        val avoid = s.filter { it.editable }.map { it.bounds }
        val chip = OverlayPlacement.place(ItemAnchor("com.android.chrome", 7, content, window, avoid), 400, 60)!!
        assertTrue(avoid.none { it.intersects(chip) })
        assertNotEquals(content.top - OverlayPlacement.MARGIN_PX - 60, chip.top)
        // The text read is unchanged: no nav, no comments, no fields.
        assertEquals(listOf("P1", "P2"), markers(textOf(build(withFields = true))))
    }

    @Test
    fun lookAlikeScreensOfWrappedParagraphsGetDifferentKeysAndAnAdAboveMainDoesNotShiftThem() {
        fun wrapped(scrollY: Int, adAbove: Boolean): FakeNode {
            val p = WebPage(scrollY)
            val items = (1..300).map { i -> p.node((i - 1) * 200, 200, "genericContainer", kids = listOf(p.node((i - 1) * 200, 200, "paragraph", "W$i: same length"))) }
            val main = p.node(0, 300 * 200, "main", kids = items)
            val kids = if (adAbove) listOf(p.node(-5_000, 100, "genericContainer", id = "promo-top"), main) else listOf(main)
            return page(*kids.toTypedArray())
        }
        val keys = ItemKeys { "salt" }
        val a = structureOf(wrapped(20_000, adAbove = false))
        val b = structureOf(wrapped(20_000 + 7 * 200, adAbove = false))
        assertEquals("same bounds and lengths", a.map { it.copy(webPosition = -1) }, b.map { it.copy(webPosition = -1) })
        assertNotEquals(keys.text("com.android.chrome", 7, a), keys.text("com.android.chrome", 7, b))
        // Positions are counted from main, so an ad slot inserted before main leaves the article's keys alone.
        assertEquals(keys.text("com.android.chrome", 7, a), keys.text("com.android.chrome", 7, structureOf(wrapped(20_000, adAbove = true))))
    }

    // ------------------------------------------- probe, documents, lists, ids

    @Test
    fun aMainAmongTheChildrenTheBinarySearchSkipsIsFoundByTheLandmarkProbe() {
        // body > [main, 99 id-less comment rows] (no wrapper): scrolled into the rows, the binary search starts near the
        // screen and never fetches main (index 0). The probe reads the skipped children's roles and finds it.
        val p = WebPage(scrollY = 6_000)
        val main = p.node(0, 2_000, "main", kids = listOf(p.node(0, 2_000, "paragraph", para("P1"))))
        val rows = (0 until 99).map { i -> p.node(2_000 + i * 100, 100, "genericContainer", kids = listOf(p.node(2_000 + i * 100, 100, "staticText", para("ROW$i", 60)))) }
        val walk = ScreenTextWalk.walk(page(main, *rows.toTypedArray()), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(1, walk.stats.skipSearches)
        assertEquals(1, walk.stats.probeMains)
        assertTrue(walk.stats.probeFetches in 1..ScreenTextWalk.LANDMARK_PROBE_FETCHES)
        assertEquals(listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        // The same page without main: the rows on screen are read (the probe found nothing).
        val noMain = ScreenTextWalk.walk(page(p.node(0, 2_000, "paragraph", para("P1")), *rows.toTypedArray()), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(0, noMain.stats.probeMains)
        assertEquals(listOf("TOOLBAR") + (40 until 62).map { "ROW$it" }, markers(ScreenTextWalk.joinText(noMain, FakeNodes(), 400, 4_000)))
    }

    @Test
    fun aMainAfterTheStopBelowTheScreenIsFoundByTheLandmarkProbe() {
        // body > [10 promo rows on screen, 40 more below, main further below]: the scan stops 32 children below the screen,
        // before main. The probe reads the roles of the children after the stop.
        val p = WebPage(0)
        val rows = (0 until 50).map { i -> p.node(i * 220, 220, "genericContainer", kids = listOf(p.node(i * 220, 220, "staticText", para("PROMO$i", 60)))) }
        val main = p.node(50 * 220, 2_000, "main", kids = listOf(p.node(50 * 220, 2_000, "paragraph", para("P1"))))
        val walk = ScreenTextWalk.walk(page(*(rows + main).toTypedArray()), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(1, walk.stats.belowStops)
        assertEquals(1, walk.stats.probeMains)
        assertEquals(listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
    }

    @Test
    fun aMainInsideAnOffScreenWrapperIsFoundByTheLandmarkProbe() {
        // Was knownLimitAMainInsideAnOffScreenWrapper...: the walk never enters an off-screen subtree, so it could not see
        // a main nested inside one, and the page fell back to all on-screen text (the comments). Both ways a platform
        // reports the wrapper (the offscreen extra with no area; visibleToUser = false as on API 37 with a bar listed).
        for (invisible in listOf(false, true)) {
            val p = WebPage(scrollY = 3_000)
            val wrapper = p.node(0, 2_000, "genericContainer", visible = !invisible, kids = listOf(p.node(0, 2_000, "genericContainer", kids = listOf(p.node(0, 2_000, "main", kids = listOf(p.node(0, 2_000, "paragraph", para("P1"))))))))
            val talk = p.node(2_000, 1_500, "region", kids = listOf(p.node(2_000, 1_500, "staticText", para("CMT1", 80))))
            val walk = ScreenTextWalk.walk(page(wrapper, talk), FakeNodes(), ScreenTextWalk.Mode.TEXT)
            assertEquals("invisible=$invisible", listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
            assertEquals(1, walk.stats.probeMains)
            assertEquals(2, walk.stats.probeFetches) // wrapper > div > main: two role reads
            // The structure read agrees: no web text lengths, so the key is the native toolbar's.
            assertTrue(structureOf(page(wrapper, talk)).filter { it.web }.all { it.textChars == 0 })
        }
    }

    @Test
    fun theLandmarkProbeIsBoundedAndNeverLooksIntoExcludedRegionsOtherDocumentsOrInputFields() {
        // A main-less page scrolled to its middle: big off-screen sections above (no main in them), a nav, an iframe and an
        // editable region each holding a "main" of their own. None of those is this document's main; the probe stops at
        // its budget and the on-screen text is read as before.
        val p = WebPage(scrollY = 20_000)
        val sections = (0 until 10).map { s -> p.node(s * 2_000, 2_000, "section", kids = (0 until 20).map { i -> p.node(s * 2_000 + i * 100, 100, "paragraph", kids = listOf(p.node(s * 2_000 + i * 100, 100, "staticText", para("S$s-$i", 40)))) }) }
        val navMain = p.node(-500, 100, "navigation", kids = listOf(p.node(-500, 100, "main")))
        val frameMain = p.node(-400, 100, "iframe", kids = listOf(p.node(-400, 100, "main")))
        val editMain = p.node(-300, 100, "textField", editable = true, kids = listOf(p.node(-300, 100, "main")))
        val shown = (0 until 5).map { i -> p.node(20_000 + i * 300, 300, "paragraph", para("ON$i")) }
        val root = page(navMain, frameMain, editMain, *sections.toTypedArray(), *shown.toTypedArray())
        val nodes = FakeNodes()
        val walk = ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.TEXT)
        assertEquals(0, walk.stats.probeMains)
        assertEquals(ScreenTextWalk.LANDMARK_PROBE_FETCHES, walk.stats.probeFetches)
        assertEquals(nodes.fetches, walk.fetched.size)
        val expected = listOf("TOOLBAR") + (0 until 5).map { "ON$it" }
        assertEquals(expected, markers(ScreenTextWalk.joinText(walk, nodes, 400, 4_000)))
        assertEquals("the probe reads roles only, never text", expected.toSet(), nodes.textRead.mapNotNull { it.text?.substringBefore(':') }.toSet())
    }

    @Test
    fun aWalkStoppedByACapKeepsOnlyArticleTextOfThatDocument() {
        // When the walk leaves a document early (fetch budget, node cap, depth cap), a main it never reached may still be
        // there: the document keeps only article text (here none), never "all on-screen text".
        val p = WebPage(0)
        fun build() = page(p.node(0, 300, "paragraph", para("A1")), p.node(300, 300, "paragraph", para("A2")), p.node(600, 300, "genericContainer", kids = listOf(p.node(600, 300, "genericContainer", kids = listOf(p.node(600, 300, "main", kids = listOf(p.node(600, 300, "paragraph", para("M1")))))))))
        val full = ScreenTextWalk.walk(build(), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("TOOLBAR", "M1"), markers(ScreenTextWalk.joinText(full, FakeNodes(), 400, 4_000)))
        val budget = ScreenTextWalk.walk(build(), FakeNodes(), ScreenTextWalk.Mode.TEXT, maxFetches = 6)
        assertTrue(budget.stats.fetchBudgetHit)
        assertEquals(1, budget.stats.incompleteDocs)
        assertEquals(listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(budget, FakeNodes(), 400, 4_000)))
        val admitted = ScreenTextWalk.walk(build(), FakeNodes(), ScreenTextWalk.Mode.TEXT, maxAdmitted = 6)
        assertTrue(admitted.stats.admittedCapHit)
        assertEquals(listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(admitted, FakeNodes(), 400, 4_000)))
        val depth = ScreenTextWalk.walk(build(), FakeNodes(), ScreenTextWalk.Mode.TEXT, maxDepth = 4)
        assertEquals(1, depth.stats.incompleteDocs)
        assertEquals(listOf("TOOLBAR"), markers(ScreenTextWalk.joinText(depth, FakeNodes(), 400, 4_000)))
        // An article on screen in a document left early is still read.
        val q = WebPage(0)
        val withArticle = page(q.node(0, 300, "paragraph", para("OUT")), q.node(300, 600, "article", kids = listOf(q.node(300, 300, "paragraph", para("AR1")), q.node(600, 300, "paragraph", para("AR2")))), q.node(900, 300, "paragraph", para("OUT2")))
        val stopped = ScreenTextWalk.walk(withArticle, FakeNodes(), ScreenTextWalk.Mode.TEXT, maxFetches = 7)
        assertTrue(stopped.stats.fetchBudgetHit)
        assertEquals(listOf("TOOLBAR", "AR1", "AR2"), markers(ScreenTextWalk.joinText(stopped, FakeNodes(), 400, 4_000)))
    }

    @Test
    fun anEditableMainStillScopesItsDocumentInTheTextRead() {
        // A contenteditable main: the text read skips it (what the user types), but it is still the page's main, so the
        // text outside it is not judged, as in the structure read.
        val p = WebPage(0)
        fun build() = page(p.node(0, 300, "paragraph", para("OUT")), p.node(300, 900, "main", editable = true, kids = listOf(p.node(300, 900, "paragraph", para("TYPED")))))
        assertEquals(listOf("TOOLBAR"), markers(textOf(build())))
        val s = structureOf(build())
        assertTrue("no web text lengths in the structure either", s.filter { it.web }.all { it.textChars == 0 })
    }

    @Test
    fun aReversedWideListIsReadWhereverItIsScrolled() {
        // CSS flex-direction: column-reverse (newest at the bottom): DOM child 0 is the lowest. Before, the binary search
        // ended at the last child and the scan read only the last 8 children, all above the screen: no text at all.
        fun chat(scrolledUp: Int): FakeNode {
            val kids = (0 until 100).map { i ->
                val top = WebPage.VIEW_BOTTOM - (i + 1) * 100 + scrolledUp
                val bottom = top + 100
                val off = bottom <= WebPage.VIEW_TOP || top >= WebPage.VIEW_BOTTOM
                FakeNode(box(0, top.coerceIn(WebPage.VIEW_TOP, WebPage.VIEW_BOTTOM), WebPage.W, bottom.coerceIn(WebPage.VIEW_TOP, WebPage.VIEW_BOTTOM)), "M$i: x", offscreen = off, role = "paragraph")
            }
            val list = FakeNode(box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), role = "list", children = kids.toMutableList())
            return page(FakeNode(box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), role = "main", children = mutableListOf(list)), toolbar = false)
        }
        fun onScreen(scrolledUp: Int) = (0 until 100).filter { i ->
            val top = WebPage.VIEW_BOTTOM - (i + 1) * 100 + scrolledUp
            top + 100 > WebPage.VIEW_TOP && top < WebPage.VIEW_BOTTOM
        }.map { "M$it" }
        for (up in listOf(0, 1_000, 5_000)) {
            val walk = ScreenTextWalk.walk(chat(up), FakeNodes(), ScreenTextWalk.Mode.TEXT)
            assertEquals("scrolled up $up", onScreen(up), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
            assertTrue(walk.stats.fetches < 250)
        }
        // A wide container on screen whose children are ALL above it is still skipped after one more fetch (child 0).
        val above = FakeNode(box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), role = "list", children = (0 until 200).map { FakeNode(box(0, 200, 1080, 200), "U$it: x", offscreen = true, role = "paragraph") }.toMutableList())
        val main = FakeNode(box(0, WebPage.VIEW_TOP, WebPage.W, WebPage.VIEW_BOTTOM), role = "main", children = mutableListOf(above, FakeNode(box(0, 400, 1080, 700), para("P1"), role = "paragraph")))
        val walk = ScreenTextWalk.walk(page(main, toolbar = false), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("P1"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        assertEquals(0, walk.stats.skipFallbacks)
        assertTrue("fetches ${walk.stats.fetches}", walk.stats.fetches <= 16)
    }

    @Test
    fun anIframeWithoutARootWebAreaStartsItsOwnDocument() {
        // A Chromium build that exposes the frame's content right under the iframe node: the frame's main must not count
        // as the outer page's main, and a frame outside the page's main is dropped with everything in it.
        val p = WebPage(0)
        val plugin = p.node(800, 600, "iframe", kids = listOf(p.node(800, 600, "main", kids = listOf(p.node(800, 300, "paragraph", para("PLUGIN1")), p.node(1_100, 300, "paragraph", para("PLUGIN2"))))))
        val main = p.node(0, 800, "main", kids = listOf(p.node(0, 400, "paragraph", para("M1")), p.node(400, 400, "paragraph", para("M2"))))
        val walk = ScreenTextWalk.walk(page(main, plugin), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("TOOLBAR", "M1", "M2"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        assertEquals(2, walk.stats.documents)
        // An iframe with a rootWebArea under it still makes ONE document, not two.
        val withRoot = p.node(800, 600, "iframe", kids = listOf(p.node(800, 600, "rootWebArea", kids = listOf(p.node(800, 300, "paragraph", para("PLUGIN1"))))))
        assertEquals(2, ScreenTextWalk.walk(page(main, withRoot), FakeNodes(), ScreenTextWalk.Mode.TEXT).stats.documents)
    }

    @Test
    fun aHostLargerThanTheWindowIsClippedToTheWindow() {
        // The clip of web nodes is the host's bounds intersected with its native parents' and the window's.
        val doc = FakeNode(box(0, 0, 1080, 4_000), role = "rootWebArea", children = mutableListOf(FakeNode(box(0, 1_000, 1080, 1_300), para("P1"), role = "paragraph"), FakeNode(box(0, 3_000, 1080, 3_300), para("P2"), role = "paragraph")))
        val host = FakeNode(box(0, 0, 1080, 4_000), cls = "android.webkit.WebView", children = mutableListOf(doc))
        val walk = ScreenTextWalk.walk(FakeNode(box(0, 0, 1080, 2_400), cls = "android.widget.FrameLayout", children = mutableListOf(host)), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(listOf("P1"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
        assertEquals(listOf(listOf(0, 0, 1080, 2_400)), walk.webHosts.map { it.toList() })
        // A host with no area in the window gives its web children an empty clip, never a larger one.
        val gone = FakeNode(box(0, 2_500, 1080, 4_000), cls = "android.webkit.WebView", children = mutableListOf(FakeNode(box(0, 0, 1080, 2_400), role = "rootWebArea", children = mutableListOf(FakeNode(box(0, 100, 1080, 400), para("P3"), role = "paragraph")))))
        assertNull(textOf(FakeNode(box(0, 0, 1080, 2_400), cls = "android.widget.FrameLayout", children = mutableListOf(gone))))
        assertTrue(ScreenTextWalk.intersect(box(0, 2_500, 1080, 4_000), box(0, 0, 1080, 2_400)).let { !ScreenTextWalk.overlaps(it, it) })
    }

    @Test
    fun knownGapAWideContainerStopsAfter32ChildrenBelowTheScreenEvenIfALaterChildIsOnScreen() {
        // Non-monotonic children (CSS columns, masonry, absolutely positioned items): after one child on screen and 32 in
        // a row below it, the scan stops; a later child on screen is not read (a false negative, never a leak).
        val p = WebPage(0)
        val kids = ArrayList<FakeNode>()
        kids += p.node(0, 300, "paragraph", para("ON1"))
        repeat(32) { kids += p.node(5_000 + it * 100, 100, "paragraph", para("B$it")) }
        kids += p.node(300, 300, "paragraph", para("ON2"))
        val walk = ScreenTextWalk.walk(page(p.node(0, 9_000, "main", kids = kids), toolbar = false), FakeNodes(), ScreenTextWalk.Mode.TEXT)
        assertEquals(1, walk.stats.belowStops)
        assertEquals(listOf("ON1"), markers(ScreenTextWalk.joinText(walk, FakeNodes(), 400, 4_000)))
    }

    @Test
    fun sectionSlugIdsInsideMainAreReadButCommentsSectionsAndAdSlotsAreNot() {
        // Pandoc / Quarto section-divs: <section id="related-work">, <section id="ad-hoc-routing"> inside main.
        val p = WebPage(0)
        val main = p.node(
            0, 1_800, "main",
            kids = listOf(
                p.node(0, 300, "section", id = "related-work", kids = listOf(p.node(0, 300, "paragraph", para("RW")))),
                p.node(300, 300, "region", id = "ad-hoc-routing", kids = listOf(p.node(300, 300, "paragraph", para("AH")))),
                p.node(600, 300, "sectionWithoutName", id = "sidebar-notes", kids = listOf(p.node(600, 300, "paragraph", para("SN")))),
                p.node(900, 300, "section", id = "comments", kids = listOf(p.node(900, 300, "staticText", para("CMT", 40)))),
                p.node(1_200, 300, "section", id = "reader-comments", kids = listOf(p.node(1_200, 300, "staticText", para("CMT2", 40)))),
                p.node(1_500, 300, "genericContainer", id = "ad-slot-mid", kids = listOf(p.node(1_500, 300, "staticText", para("AD", 40)))),
            ),
        )
        assertEquals(listOf("TOOLBAR", "RW", "AH", "SN"), markers(textOf(page(main))))
        // Outside main / article the first-word rule still applies to sections.
        assertTrue(ScreenTextWalk.excludedRegion("section", "related-work"))
        assertFalse(ScreenTextWalk.excludedRegion("section", "related-work", inContent = true))
        assertTrue(ScreenTextWalk.excludedRegion("region", "disqus_thread", inContent = true))
        assertTrue(ScreenTextWalk.excludedRegion("genericcontainer", "related-box", inContent = true))
    }

    @Test
    fun generatedHexIdsAreNotWords() {
        for (id in listOf("ad3f9e1c", "c9e1f3ad", "ad3f2b1c-1234-4abc-8def-0123456789ab", "x-ad3f9e1c", "ad3f2b1c-ad12-4abc-8def-0123456789ad")) {
            assertFalse(id, ScreenTextWalk.excludedRegion("genericcontainer", id))
        }
        assertTrue(ScreenTextWalk.looksGenerated("ad3f9e1c"))
        for (word in listOf("ad300x250", "ad123456", "facade", "added", "aswift", "p17")) assertFalse(word, ScreenTextWalk.looksGenerated(word))
        // A container wrapping the article body with such an id is read.
        val p = WebPage(0)
        val wrapped = p.node(0, 600, "genericContainer", id = "c9e1f3ad", kids = listOf(p.node(0, 300, "paragraph", para("A1")), p.node(300, 300, "paragraph", para("A2"))))
        assertEquals(listOf("TOOLBAR", "A1", "A2"), markers(textOf(page(wrapped))))
    }

    @Test
    fun childIndexPathsOfSiblingsWith32OrMoreChildrenDoNotCollide() {
        // Review fix: the base-31 path hash made [a, b + 31] equal [a + 1, b]: main > section[0] > p31.. and
        // main > section[1] > p0.. got the same positions, so two look-alike screens there shared one item key.
        fun sections(scrollY: Int): FakeNode {
            val p = WebPage(scrollY)
            val secs = (0 until 2).map { s -> p.node(s * 6_000, 6_000, "section", kids = (0 until 60).map { i -> p.node(s * 6_000 + i * 100, 100, "paragraph", "P: same length") }) }
            return page(p.node(0, 12_000, "main", kids = secs), toolbar = false)
        }
        val a = structureOf(sections(31 * 100))
        val b = structureOf(sections(6_000))
        assertEquals("same bounds and lengths", a.filter { it.textChars > 0 }.map { it.copy(webPosition = -1) }, b.filter { it.textChars > 0 }.map { it.copy(webPosition = -1) })
        assertTrue(a.filter { it.textChars > 0 }.map { it.webPosition }.toSet().intersect(b.filter { it.textChars > 0 }.map { it.webPosition }.toSet()).isEmpty())
        val keys = ItemKeys { "salt" }
        assertNotEquals(keys.text("com.android.chrome", 7, a), keys.text("com.android.chrome", 7, b))
        assertNotEquals(ScreenTextWalk.mixPosition(ScreenTextWalk.mixPosition(17, 0), 31), ScreenTextWalk.mixPosition(ScreenTextWalk.mixPosition(17, 1), 0))
    }
}
