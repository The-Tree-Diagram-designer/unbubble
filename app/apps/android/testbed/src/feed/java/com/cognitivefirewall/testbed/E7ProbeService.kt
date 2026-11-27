package com.cognitivefirewall.testbed

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.cognitivefirewall.testbed.screenwalk.ScreenNodes
import com.cognitivefirewall.testbed.screenwalk.ScreenTextWalk
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * E7 structure probe (debug-only testbed, never shipped).
 *
 * On `adb shell am broadcast -a com.cognitivefirewall.testbed.E7_PROBE --es label <name> -p com.cognitivefirewall.testbed`
 * (only a sender holding DUMP, i.e. the adb shell, can trigger it; one probe at a time) it walks the active window, if
 * that window belongs to the testbed or Chrome, and logs COUNTS, ROLES and BOUNDS only (logcat tag `CfE7`), never text:
 *  - the window list (type, layer, active / focused, bounds; never titles), and how many windows are above the app's;
 *  - census of the whole tree: nodes, visibleToUser, Chromium's `AccessibilityNodeInfo.offscreen` extra, on-screen by
 *    the A21 rule (bounds share area with the window and no offscreen extra) and by the unclipped-bounds extras,
 *    chromeRole histogram, text LENGTHS on and off screen, link nodes whose text is in a child node;
 *  - what the pre-A21 walk (a copy of the old VisibleTextExtractor loop) and the A21 walk (the app's own
 *    ScreenTextWalk.kt, copied into this module at build time by testbed/build.gradle.kts with only its package line
 *    changed) would take,
 *    attributed to the synthetic page's regions by the page's HTML ids (structure labels: p01..p40, site-nav, …);
 *  - an UNSALTED structure hash per walk (same fields as ItemKeys.text) to show whether the item key changes.
 * Text is read in memory only to measure lengths and blankness, exactly like the walks it mirrors; it is never logged or
 * kept (the probe outputs counts, not text).
 * Only HTML ids of the synthetic page's own pattern are logged; anything else is counted as OTHER / NATIVE.
 */
class E7ProbeService : AccessibilityService() {
    private var receiver: BroadcastReceiver? = null
    private val busy = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val label = intent?.getStringExtra("label")?.takeIf { LABEL.matches(it) } ?: "probe"
                if (!busy.compareAndSet(false, true)) {
                    Log.i(TAG, "E7 $label busy")
                    return
                }
                Thread({
                    try {
                        runCatching { probe(label) }.onFailure { Log.w(TAG, "E7 $label failed: ${it.javaClass.simpleName}") }
                    } finally {
                        busy.set(false)
                    }
                }, "cf-e7-probe").start()
            }
        }
        // Only a sender holding DUMP (the adb shell) can start a probe.
        registerDumpReceiver(r, ACTION)
        receiver = r
        Log.i(TAG, "E7 probe connected")
    }

    override fun onDestroy() {
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    /** Mirrors the app's AndroidScreenNodes adapter (AccessibilityNodeAccess.kt) field for field. */
    private object ProbeNodes : ScreenNodes<AccessibilityNodeInfo> {
        private val rect = Rect()
        var fetches = 0

        override fun visibleToUser(node: AccessibilityNodeInfo) = node.isVisibleToUser
        override fun passwordField(node: AccessibilityNodeInfo) = node.isPassword
        override fun editableField(node: AccessibilityNodeInfo) = node.isEditable
        override fun boundsInScreen(node: AccessibilityNodeInfo, out: IntArray) {
            node.getBoundsInScreen(rect)
            out[0] = rect.left
            out[1] = rect.top
            out[2] = rect.right
            out[3] = rect.bottom
        }
        override fun offscreen(node: AccessibilityNodeInfo) = runCatching { node.extras?.getBoolean(EXTRA_OFFSCREEN, false) == true }.getOrDefault(false)
        override fun chromeRole(node: AccessibilityNodeInfo) = runCatching { node.extras?.getCharSequence(EXTRA_ROLE)?.toString()?.takeIf { it.isNotEmpty() } }.getOrNull()
        override fun viewId(node: AccessibilityNodeInfo): String? = node.viewIdResourceName
        override fun className(node: AccessibilityNodeInfo): String? = node.className?.toString()
        override fun childCount(node: AccessibilityNodeInfo) = node.childCount
        override fun childAt(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? {
            fetches++
            return runCatching { node.getChild(index) }.getOrNull()
        }
        override fun textLength(node: AccessibilityNodeInfo) = node.text?.length ?: 0
        override fun text(node: AccessibilityNodeInfo): CharSequence? = node.text
    }

    private class Info(val region: String, val paragraph: String?, val onScreen: Boolean, val geomOnScreen: Boolean?)

    private fun overlaps(a: Rect, b: Rect) = maxOf(a.left, b.left) < minOf(a.right, b.right) && maxOf(a.top, b.top) < minOf(a.bottom, b.bottom)

    /** Region label of an HTML id of the synthetic page (null = not one of the page's labels). */
    private fun regionOf(id: String?): String? = when {
        id == null -> null
        id == "brand" -> "BRAND"
        id == "site-header" -> "HEADER"
        id == "site-nav" || id.startsWith("nav-") -> "NAV"
        id == "headline" -> "H1"
        PARA.matches(id) -> "P"
        id == "ad-slot-mid" -> "AD"
        id.startsWith("aside-") -> "ASIDE"
        id == "embed-1" || id == "embed-p" -> "EMBED"
        id == "pullq" -> "PULLQ"
        id == "aswift_0" || id == "adf-p" -> "ADFRAME"
        id == "comments" || id == "comments-title" || id.startsWith("cmt-") -> "CMT"
        id == "site-footer" || id.startsWith("foot-") -> "FOOT"
        id == "story" -> "ARTICLE"
        id == "content" -> "MAIN"
        else -> null
    }

    private fun probe(label: String) {
        val root = rootInActiveWindow ?: run {
            Log.i(TAG, "E7 $label no root")
            return
        }
        val pkg = root.packageName?.toString()
        if (pkg !in ALLOWED_PACKAGES) {
            Log.i(TAG, "E7 $label refused: the active window is not the testbed or Chrome")
            return
        }
        val window = Rect().also { root.getBoundsInScreen(it) }
        // ---- window list (types, layers, bounds; never titles) --------------------------------------------------
        run {
            val ws = runCatching { windows }.getOrNull().orEmpty()
            val app = ws.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: ws.firstOrNull { it.isActive }
            val above = if (app == null) -1 else ws.count { it !== app && it.layer > app.layer && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            val wr = Rect()
            val list = ws.joinToString(" ") { w ->
                w.getBoundsInScreen(wr)
                "${typeName(w.type)}:L${w.layer}${if (w.isActive) ":active" else ""}${if (w.isFocused) ":focused" else ""}:${wr.left},${wr.top},${wr.right},${wr.bottom}"
            }
            Log.i(TAG, "E7 $label windows n=${ws.size} aboveApp=$above $list")
        }
        // ---- census (whole tree, bounded) -------------------------------------------------------------------
        val info = HashMap<AccessibilityNodeInfo, Info>()
        val roles = sortedMapOf<String, Int>()
        var nodes = 0
        var visible = 0
        var offFlag = 0
        var onRule = 0
        var zeroArea = 0
        var webNodes = 0
        var charsOn = 0
        var charsOff = 0
        var links = 0
        var linkTextChild = 0
        var linkDescOnly = 0
        var articleLinks = 0
        var articleLinkTextChild = 0
        val linkedTextNodes = sortedMapOf<String, Int>()
        val linkedChars = sortedMapOf<String, Int>()
        var scrollForwardWeb = false
        val pOnRule = sortedSetOf<String>()
        val pOnGeom = sortedSetOf<String>()
        val pAll = sortedSetOf<String>()
        val regionOnScreen = sortedMapOf<String, Int>()
        val regionRoles = sortedMapOf<String, String>()
        var viewport: Rect? = null
        val r = Rect()
        data class Item(val node: AccessibilityNodeInfo, val region: String?, val paragraph: String?, val depth: Int)
        val stack = ArrayDeque<Item>()
        stack.addLast(Item(root, null, null, 0))
        while (stack.isNotEmpty() && nodes < CENSUS_MAX) {
            val (n, parentRegion, parentPara, depth) = stack.removeLast()
            nodes++
            val vis = n.isVisibleToUser
            if (vis) visible++
            val extras = runCatching { n.extras }.getOrNull()
            val off = extras?.getBoolean(EXTRA_OFFSCREEN, false) == true
            if (off) offFlag++
            val role = extras?.getCharSequence(EXTRA_ROLE)?.toString()?.takeIf { it.isNotEmpty() }
            if (role != null) {
                webNodes++
                roles[role] = (roles[role] ?: 0) + 1
                if (role == "rootWebArea" && viewport == null) {
                    viewport = Rect().also { n.getBoundsInScreen(it) }
                    scrollForwardWeb = n.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id }
                }
            }
            n.getBoundsInScreen(r)
            val area = overlaps(r, window)
            if (!area) zeroArea++
            val on = vis && area && !off
            if (on) onRule++
            val id = n.viewIdResourceName
            val own = if (role != null) regionOf(id) else null
            if (own != null && own in ROLE_REPORTED && own != parentRegion) regionRoles.putIfAbsent(own, role ?: "-")
            // Web nodes never inherit the NATIVE label of the WebView host they sit in.
            val inherited = if (role != null && parentRegion == "NATIVE") null else parentRegion
            val region = own ?: inherited ?: if (role == null) "NATIVE" else null
            val para = if (own == "P") id else parentPara
            // Ground truth from Chromium's unclipped-bounds extras (screen coordinates, not clipped to the viewport).
            val geom = if (extras != null && extras.containsKey(EXTRA_UNCLIPPED_TOP)) {
                val vp = viewport ?: window
                val t = extras.getInt(EXTRA_UNCLIPPED_TOP)
                val b = extras.getInt(EXTRA_UNCLIPPED_BOTTOM)
                b > vp.top && t < vp.bottom
            } else {
                null
            }
            info[n] = Info(region ?: "OTHER", para, on, geom)
            val len = n.text?.length ?: 0
            if (len > 0) {
                if (on) charsOn += len else charsOff += len
                if (on) regionOnScreen[region ?: "OTHER"] = (regionOnScreen[region ?: "OTHER"] ?: 0) + 1
            }
            if (para != null && para in LINKED && len > 0) {
                linkedTextNodes[para] = (linkedTextNodes[para] ?: 0) + 1
                linkedChars[para] = (linkedChars[para] ?: 0) + len
            }
            if (para != null && own == "P") {
                pAll += para
                if (on) pOnRule += para
                if (geom == true) pOnGeom += para
            }
            if (role == "link") {
                links++
                var childText = false
                for (i in 0 until n.childCount) {
                    val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                    if ((c.text?.length ?: 0) > 0) childText = true
                }
                if (childText) linkTextChild++ else if ((n.contentDescription?.length ?: 0) > 0) linkDescOnly++
                if (region == "P") {
                    articleLinks++
                    if (childText) articleLinkTextChild++
                }
            }
            if (depth < 64) for (i in n.childCount - 1 downTo 0) {
                val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                stack.addLast(Item(c, region, para, depth + 1))
            }
        }
        val vp = viewport
        Log.i(TAG, "E7 $label pkg=$pkg window=${window.flattenToString()} webViewport=${vp?.flattenToString()} scrollForward=$scrollForwardWeb")
        Log.i(TAG, "E7 $label census nodes=$nodes${if (nodes >= CENSUS_MAX) "+" else ""} visibleToUser=$visible offscreenExtra=$offFlag noAreaInWindow=$zeroArea onScreenRule=$onRule webNodes=$webNodes textChars on=$charsOn off=$charsOff links=$links linkTextInChild=$linkTextChild linkDescriptionOnly=$linkDescOnly articleLinks=$articleLinks articleLinkTextInChild=$articleLinkTextChild")
        Log.i(TAG, "E7 $label linkedParagraphs ${LINKED.joinToString(",") { "$it:textNodes=${linkedTextNodes[it] ?: 0}/chars=${linkedChars[it] ?: 0}" }}")
        Log.i(TAG, "E7 $label regionRoles ${regionRoles.entries.joinToString(",") { "${it.key}=${it.value}" }}")
        Log.i(TAG, "E7 $label roles ${roles.entries.joinToString(",") { "${it.key}:${it.value}" }}")
        Log.i(TAG, "E7 $label paragraphs total=${pAll.size} onScreenRule=${pOnRule.joinToString(",", "[", "]")} onScreenUnclipped=${pOnGeom.joinToString(",", "[", "]")} textNodesOnScreenByRegion=${regionOnScreen.entries.joinToString(",") { "${it.key}:${it.value}" }}")

        fun summarize(name: String, taken: List<AccessibilityNodeInfo>, chars: Int, extra: String) {
            val byRegion = sortedMapOf<String, Int>()
            val ps = sortedSetOf<String>()
            var offTaken = 0
            for (n in taken) {
                val i = info[n]
                val reg = i?.region ?: "UNSEEN"
                byRegion[reg] = (byRegion[reg] ?: 0) + 1
                i?.paragraph?.let { ps += it }
                if (i != null && !i.onScreen) offTaken++
            }
            val pOff = ps.filter { it !in pOnRule }
            val linked = LINKED.filter { it in ps }.joinToString(",", "[", "]") { l ->
                val pieces = taken.filter { info[it]?.paragraph == l }
                "$l:${pieces.size}/${pieces.sumOf { it.text?.length ?: 0 }}"
            }
            Log.i(TAG, "E7 $label $name takenTextNodes=${taken.size} chars=$chars offScreenNodesTaken=$offTaken byRegion=${byRegion.entries.joinToString(",") { "${it.key}:${it.value}" }} paragraphs=${ps.joinToString(",", "[", "]")} paragraphsOffScreen=${pOff.size} linkedTaken=$linked $extra")
        }

        // ---- legacy walk (the pre-A21 VisibleTextExtractor loop, verbatim caps) --------------------------------
        run {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val taken = ArrayList<AccessibilityNodeInfo>()
            var outLen = 0
            val st = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            var visited = 0
            st.addLast(root to 0)
            while (st.isNotEmpty() && visited < 400 && outLen < 4_000) {
                val (node, depth) = st.removeLast()
                visited++
                if (!node.isVisibleToUser || node.isPassword || node.isEditable) continue
                val text = node.text
                if (!text.isNullOrBlank()) {
                    if (outLen > 0) outLen++
                    outLen += minOf(text.length, 4_000 - outLen)
                    taken += node
                }
                if (!(depth < 48 && visited + st.size < 600)) continue
                for (i in node.childCount - 1 downTo 0) {
                    val c = runCatching { node.getChild(i) } .getOrNull() ?: continue
                    st.addLast(c to depth + 1)
                }
            }
            summarize("legacy", taken, outLen, "visited=$visited ms=${(SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000}")
        }

        // ---- A21 walk (the app's ScreenTextWalk.kt) -------------------------------------------------------------
        run {
            ProbeNodes.fetches = 0
            val t0 = SystemClock.elapsedRealtimeNanos()
            val walk = ScreenTextWalk.walk(root, ProbeNodes, ScreenTextWalk.Mode.TEXT)
            val joined = ScreenTextWalk.joinText(walk, ProbeNodes, 400, 4_000)
            val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
            // Attribute exactly the nodes joinText appends (same loop and caps).
            val taken = ArrayList<AccessibilityNodeInfo>()
            var outLen = 0
            var examined = 0
            for (v in walk.kept) {
                if (examined >= 400 || outLen >= 4_000) break
                examined++
                if (!v.ownText || v.sensitive || v.excluded) continue
                val text = v.node.text
                if (!text.isNullOrBlank()) {
                    if (outLen > 0) outLen++
                    outLen += minOf(text.length, 4_000 - outLen)
                    taken += v.node
                }
            }
            val s = walk.stats
            summarize(
                "a21", taken, outLen,
                "joinTextChars=${joined?.length ?: 0} kept=${walk.kept.size} fetches=${s.fetches} invisibleSkipped=${s.invisibleSkipped} offscreenSkipped=${s.offscreenSkipped} offscreenFlagPassed=${s.offscreenFlagPassed} nativeNoAreaPassed=${s.nativeNoAreaPassed} excludedSkipped=${s.excludedSkipped} sensitiveSkipped=${s.sensitiveSkipped} outOfScope=${s.outOfScope} documents=${s.documents} skipSearches=${s.skipSearches} skipFallbacks=${s.skipFallbacks} belowStops=${s.belowStops} budgetHit=${s.fetchBudgetHit} admittedCapHit=${s.admittedCapHit} probeFetches=${s.probeFetches} probeMains=${s.probeMains} incompleteDocs=${s.incompleteDocs} webHosts=${walk.webHosts.size} ms=$ms",
            )
        }

        // ---- structure hashes (unsalted, ItemKeys.text fields) ----------------------------------------------------
        run {
            val a21 = ScreenTextWalk.walk(root, ProbeNodes, ScreenTextWalk.Mode.STRUCTURE)
            val parts = ArrayList<String>()
            for ((count, v) in a21.kept.withIndex()) {
                if (count >= 400) break
                val chars = if (v.sensitive || v.excluded || !v.ownText) 0 else v.node.text?.length ?: 0
                if (chars <= 0) continue
                val pos = if (v.webContent >= 0) ",#${v.position}" else ""
                parts += "${Math.floorDiv(v.left, 16)},${Math.floorDiv(v.top, 16)},${Math.floorDiv(v.right, 16)},${Math.floorDiv(v.bottom, 16)},$chars$pos"
            }
            val legacyParts = ArrayList<String>()
            val st = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            st.addLast(root to 0)
            var out = 0
            while (st.isNotEmpty() && out < 400) {
                val (node, depth) = st.removeLast()
                if (!node.isVisibleToUser) continue
                node.getBoundsInScreen(r)
                out++
                val chars = if (node.isPassword || node.isEditable) 0 else node.text?.length ?: 0
                if (chars > 0) legacyParts += "${Math.floorDiv(r.left, 16)},${Math.floorDiv(r.top, 16)},${Math.floorDiv(r.right, 16)},${Math.floorDiv(r.bottom, 16)},$chars"
                if (!(depth < 48 && out + st.size < 600)) continue
                for (i in node.childCount - 1 downTo 0) {
                    val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    st.addLast(c to depth + 1)
                }
            }
            Log.i(TAG, "E7 $label structure a21Nodes=${a21.kept.size} a21TextNodes=${parts.size} a21Editable=${a21.kept.count { it.editable }} a21Hash=${hash(parts)} legacyTextNodes=${legacyParts.size} legacyHash=${hash(legacyParts)}")
        }
    }

    private fun typeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "a11yOverlay"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
        else -> "type$type"
    }

    private fun hash(parts: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) {
            md.update(p.toByteArray(Charsets.UTF_8))
            md.update(0)
        }
        return md.digest().take(4).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "CfE7"
        const val ACTION = "com.cognitivefirewall.testbed.E7_PROBE"
        const val EXTRA_OFFSCREEN = "AccessibilityNodeInfo.offscreen"
        const val EXTRA_ROLE = "AccessibilityNodeInfo.chromeRole"
        const val EXTRA_UNCLIPPED_TOP = "AccessibilityNodeInfo.unclippedTop"
        const val EXTRA_UNCLIPPED_BOTTOM = "AccessibilityNodeInfo.unclippedBottom"
        const val CENSUS_MAX = 8_000
        val LABEL = Regex("[A-Za-z0-9_-]{1,32}")
        val PARA = Regex("p[0-9]{2}")
        val ALLOWED_PACKAGES = setOf("com.cognitivefirewall.testbed", "com.android.chrome")

        /** Paragraphs with an inline link (gen_e7_article.py). */
        val LINKED = listOf("p05", "p26")

        /** Regions whose chromeRole the probe reports (the node that carries the region's id). */
        val ROLE_REPORTED = setOf("HEADER", "NAV", "ASIDE", "PULLQ", "AD", "ADFRAME", "EMBED", "CMT", "FOOT", "ARTICLE", "MAIN")
    }
}
