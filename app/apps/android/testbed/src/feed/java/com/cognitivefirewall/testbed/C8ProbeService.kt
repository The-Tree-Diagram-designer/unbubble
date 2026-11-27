package com.cognitivefirewall.testbed

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest

/**
 * C8 structure probe of end-of-article signals in NATIVE apps (debug-only testbed, never shipped; the E7 probe's rules). It measures whether a device can tell "the article body
 * ended" by
 *  (a) the content container: no ACTION_SCROLL_FORWARD any more (`aNo`), the scroll event's toIndex == itemCount - 1
 *      (`aIdx`), its scrollY at maxScrollY (`aMax`);
 *  (b) rows that follow the last body-like row on screen (`bHdr` a heading row, `bClk` a clickable row, `bCls` rows of
 *      another class than the body rows, `bId` a view id with a comments / related word — real apps only).
 * A body-like row is a row that is not a heading, not clickable and has at least [BODY_MIN_CHARS] characters of text.
 *
 * Armed by `adb shell am broadcast -a com.cognitivefirewall.testbed.C8_ARM --es pkg <package> --es label <run>
 * -p com.cognitivefirewall.testbed` — only a sender holding DUMP (the adb shell) can arm, mark or disarm it — for ONE
 * package for at most [MAX_ARM_MINUTES] minutes: only then does it ask Android for that package's events
 * (setServiceInfo packageNames; otherwise only the testbed's own) and look at its scrolled containers. `C8_MARK --es mark
 * <word>` records the user's own ground truth on a real app ("body-end" when the last paragraph is on screen); on the
 * testbed the truth comes from [C8Truth]. `C8_DISARM` ends it.
 *
 * Logs (tag `CfC8`) COUNTS, BOOLEANS, indices and the containers' simple class names only — never text, never content
 * descriptions, never view ids (only whether an id has one of the words), never window titles (a hash of the window class
 * on real apps). Text is read in memory only for its length. Every scroll event of the armed package gives an `evt` line;
 * [SETTLE_MS] after the last one, a `settle` line samples the container again (the app reads after the scroll settles).
 */
class C8ProbeService : AccessibilityService() {
    private val thread = HandlerThread("cf-c8-probe").also { it.start() }
    private val worker = Handler(thread.looper)
    private var receiver: BroadcastReceiver? = null

    // Worker-thread state.
    private var armedPkg: String? = null
    private var armedUntil = 0L
    private var label = "run"
    private var seq = 0
    private var mark = "none"
    private var container: AccessibilityNodeInfo? = null
    private var containerArea = 0
    private var lastEvt: Evt? = null
    private var sessionBodySeen = false
    private var bodyClasses = HashSet<String>()
    private val settle = Runnable { sample() }

    private class Evt(val from: Int, val to: Int, val count: Int, val sy: Int, val msy: Int, val dy: Int, val dir: String)

    override fun onServiceConnected() {
        super.onServiceConnected()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val pkg = intent.getStringExtra("pkg")
                val lbl = intent.getStringExtra("label")?.takeIf { LABEL.matches(it) }
                val m = intent.getStringExtra("mark")?.takeIf { LABEL.matches(it) }
                val minutes = intent.getIntExtra("minutes", 20).coerceIn(1, MAX_ARM_MINUTES)
                worker.post {
                    when (action) {
                        ACTION_ARM -> arm(pkg, lbl ?: "run", minutes)
                        ACTION_MARK -> if (armedPkg != null && m != null) {
                            mark = m
                            Log.i(TAG, "C8 $label mark=$m")
                        }
                        ACTION_DISARM -> disarm("disarmed")
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_ARM)
            addAction(ACTION_MARK)
            addAction(ACTION_DISARM)
        }
        // Only a sender holding DUMP (the adb shell) can arm, mark or disarm the probe.
        androidx.core.content.ContextCompat.registerReceiver(this, r, filter, Manifest.permission.DUMP, null,
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        receiver = r
        listenTo(packageName)
        Log.i(TAG, "C8 probe connected")
    }

    override fun onDestroy() {
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_VIEW_SCROLLED && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // A copy: the system recycles the event after this call; the work runs on the probe's own thread (the testbed's
        // screens share this process's main thread).
        @Suppress("DEPRECATION")
        val copy = AccessibilityEvent.obtain(event)
        worker.post { onEvent(copy) }
    }

    private fun onEvent(e: AccessibilityEvent) {
        val pkg = armedPkg ?: return
        if (e.packageName?.toString() != pkg) return
        if (SystemClock.elapsedRealtime() > armedUntil) {
            disarm("expired")
            return
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            worker.removeCallbacks(settle)
            container = null
            containerArea = 0
            lastEvt = null
            sessionBodySeen = false
            bodyClasses = HashSet()
            val screen = if (pkg == packageName) C8Truth.screen else "h" + hash(e.className?.toString().orEmpty())
            Log.i(TAG, "C8 $label window screen=$screen")
            return
        }
        val src = e.source ?: return
        val r = Rect().also { src.getBoundsInScreen(it) }
        val area = r.width().coerceAtLeast(0) * r.height().coerceAtLeast(0)
        val dy = if (Build.VERSION.SDK_INT >= 28) e.scrollDeltaY else 0
        val dx = if (Build.VERSION.SDK_INT >= 28) e.scrollDeltaX else 0
        // Vertical content only: a horizontal carousel inside the article is not its container.
        if (dx != 0 && dy == 0) return
        // The content container: the first vertical scroller, replaced only by one at least half its size (a smaller
        // nested scroller never takes over).
        val c = container
        if (c == null || (c != src && area * 2 >= containerArea)) {
            container = src
            containerArea = area
        } else if (c != src) {
            return
        }
        // Direction from the position (fromIndex, else scrollY), else the delta: toolkits disagree on the delta's sign (a
        // Compose list reported negative deltas while scrolling down on API 37) and a ListView reports none.
        val prev = lastEvt
        val dir = when {
            prev != null && e.fromIndex >= 0 && prev.from >= 0 && e.fromIndex != prev.from -> if (e.fromIndex > prev.from) "down" else "up"
            prev != null && e.fromIndex < 0 && e.scrollY >= 0 && prev.sy >= 0 && e.scrollY != prev.sy -> if (e.scrollY > prev.sy) "down" else "up"
            prev != null -> prev.dir
            dy > 0 -> "down"
            dy < 0 -> "up"
            else -> "none"
        }
        val ev = Evt(e.fromIndex, e.toIndex, e.itemCount, e.scrollY, e.maxScrollY, dy, dir)
        lastEvt = ev
        val fwd = hasForward(src)
        val aIdx = ev.count > 0 && ev.to == ev.count - 1
        val aMax = ev.msy > 0 && ev.sy >= ev.msy
        Log.i(TAG, "C8 $label evt s=${seq++} scr=${screenName()} dir=$dir cls=${simple(src.className)} from=${ev.from} to=${ev.to} n=${ev.count} sy=${ev.sy} msy=${ev.msy} dy=$dy aNo=${b(!fwd)} aIdx=${b(aIdx)} aMax=${b(aMax)} truth=${truth()}")
        worker.removeCallbacks(settle)
        worker.postDelayed(settle, SETTLE_MS)
    }

    /** The settled sample: the container again, its rows, signals (a) and (b), the truth, the cost. */
    private fun sample() {
        val c = container ?: return
        val ev = lastEvt ?: return
        val t0 = SystemClock.elapsedRealtimeNanos()
        var fetches = 0
        if (!c.refresh()) {
            Log.i(TAG, "C8 $label settle s=${seq++} scr=${screenName()} lost=1")
            return
        }
        val fwd = hasForward(c)
        val back = c.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id || it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id }
        val ciRows = c.collectionInfo?.rowCount ?: -2
        // Rows: the container's children on screen, through single-child wrappers (a ScrollView's content layout).
        var parent = c
        var rows = children(parent).also { fetches += parent.childCount }
        var unwrap = 0
        while (rows.size == 1 && rows[0].childCount > 1 && textLen(rows[0], 0) == 0 && !rows[0].isClickable && unwrap < 3) {
            parent = rows[0]
            rows = children(parent).also { fetches += parent.childCount }
            unwrap++
        }
        val window = Rect().also { c.getBoundsInScreen(it) }
        val feats = rows.map { row ->
            val f = Feat(simple(row.className))
            fetches += feature(row, f, 0)
            f.top = Rect().also { row.getBoundsInScreen(it) }.top
            f
        }.sortedBy { it.top }
        val body = feats.filter { !it.heading && !it.clickable && it.chars >= BODY_MIN_CHARS }
        val lastBody = feats.indexOfLast { !it.heading && !it.clickable && it.chars >= BODY_MIN_CHARS }
        val trailing = when {
            lastBody >= 0 -> feats.drop(lastBody + 1)
            sessionBodySeen -> feats
            else -> emptyList()
        }
        for (f in body) bodyClasses += f.cls
        val bHdr = trailing.any { it.heading }
        val bClk = trailing.any { it.clickable }
        val bCls = trailing.isNotEmpty() && bodyClasses.isNotEmpty() && trailing.all { it.cls !in bodyClasses }
        val bId = trailing.any { it.idWord }
        val aIdx = ev.count > 0 && ev.to == ev.count - 1
        val aMax = ev.msy > 0 && ev.sy >= ev.msy
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000
        val dir = ev.dir
        Log.i(
            TAG,
            "C8 $label settle s=${seq++} scr=${screenName()} dir=$dir cls=${simple(c.className)} scrollable=${b(c.isScrollable)} fwd=${b(fwd)} back=${b(back)} ci=$ciRows " +
                "from=${ev.from} to=${ev.to} n=${ev.count} sy=${ev.sy} msy=${ev.msy} rows=${feats.size} unwrap=$unwrap bodyRows=${body.size} heads=${feats.count { it.heading }} clicks=${feats.count { it.clickable }} " +
                "trail=${trailing.size} web=${b(feats.any { it.web })} aNo=${b(!fwd)} aIdx=${b(aIdx)} aMax=${b(aMax)} bHdr=${b(bHdr)} bClk=${b(bClk)} bCls=${b(bCls)} bId=${b(bId)} " +
                "truth=${truth()} loaded=${if (armedPkg == packageName) "${C8Truth.loadedRows}/${C8Truth.totalRows}" else "-"} winH=${window.height()} ms=$ms fetch=$fetches",
        )
        if (lastBody >= 0) sessionBodySeen = true
    }

    private class Feat(val cls: String) {
        var heading = false
        var clickable = false
        var chars = 0
        var web = false
        var idWord = false
        var top = 0
    }

    /** Heading, clickable, text length, web view and id word of a row's subtree (at most 3 levels, [ROW_NODES] nodes). */
    @Suppress("DEPRECATION") // CollectionItemInfo.isHeading: what a ListView / RecyclerView item reports below API 33 too
    private fun feature(n: AccessibilityNodeInfo, f: Feat, depth: Int): Int {
        var fetched = 0
        if (n.isHeading || (n.collectionItemInfo?.isHeading == true)) f.heading = true
        if (n.isClickable) f.clickable = true
        f.chars += n.text?.length ?: 0
        val cls = n.className?.toString().orEmpty()
        if (cls.endsWith("WebView")) f.web = true
        n.viewIdResourceName?.lowercase()?.let { id -> if (ID_WORDS.any { id.contains(it) }) f.idWord = true }
        if (depth >= 3) return 0
        for (i in 0 until minOf(n.childCount, ROW_NODES)) {
            val ch = runCatching { n.getChild(i) }.getOrNull() ?: continue
            fetched++
            fetched += feature(ch, f, depth + 1)
        }
        return fetched
    }

    private fun textLen(n: AccessibilityNodeInfo, depth: Int): Int {
        var len = n.text?.length ?: 0
        if (depth >= 2) return len
        for (i in 0 until minOf(n.childCount, ROW_NODES)) len += runCatching { n.getChild(i) }.getOrNull()?.let { textLen(it, depth + 1) } ?: 0
        return len
    }

    private fun children(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        (0 until minOf(n.childCount, MAX_ROWS)).mapNotNull { runCatching { n.getChild(it) }.getOrNull() }.filter { it.isVisibleToUser }

    private fun hasForward(n: AccessibilityNodeInfo): Boolean =
        n.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id || it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id }

    private fun arm(pkg: String?, lbl: String, minutes: Int) {
        if (pkg == null || !PACKAGE.matches(pkg) || pkg.length > 100 || REFUSED.any { pkg.lowercase().contains(it) }) {
            Log.i(TAG, "C8 arm refused")
            return
        }
        armedPkg = pkg
        armedUntil = SystemClock.elapsedRealtime() + minutes * 60_000L
        label = lbl
        seq = 0
        mark = "none"
        container = null
        lastEvt = null
        sessionBodySeen = false
        bodyClasses = HashSet()
        listenTo(pkg)
        Log.i(TAG, "C8 $label armed own=${b(pkg == packageName)} minutes=$minutes")
    }

    private fun disarm(why: String) {
        if (armedPkg == null) return
        worker.removeCallbacks(settle)
        armedPkg = null
        container = null
        lastEvt = null
        listenTo(packageName)
        Log.i(TAG, "C8 $label $why")
    }

    /** Asks Android for the events of [pkg] only (the testbed's own when not armed). */
    private fun listenTo(pkg: String) {
        val info = serviceInfo ?: return
        info.packageNames = arrayOf(pkg)
        serviceInfo = info
    }

    private fun screenName(): String = if (armedPkg == packageName) C8Truth.screen else "app"

    /** Ground truth: the testbed's own ([C8Truth]); on a real app, the user's latest mark. */
    private fun truth(): String = if (armedPkg == packageName) {
        if (!C8Truth.hasArticle) "na" else b(C8Truth.bodyEnded)
    } else {
        mark
    }

    private fun b(v: Boolean) = if (v) "1" else "0"

    private fun simple(cls: CharSequence?): String = cls?.toString()?.substringAfterLast('.')?.filter { it.isLetterOrDigit() || it == '_' || it == '$' }?.take(40).orEmpty().ifEmpty { "-" }

    private fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(3).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "CfC8"
        const val ACTION_ARM = "com.cognitivefirewall.testbed.C8_ARM"
        const val ACTION_MARK = "com.cognitivefirewall.testbed.C8_MARK"
        const val ACTION_DISARM = "com.cognitivefirewall.testbed.C8_DISARM"
        const val SETTLE_MS = 500L
        const val MAX_ARM_MINUTES = 60
        const val BODY_MIN_CHARS = 60
        const val ROW_NODES = 16
        const val MAX_ROWS = 64
        val LABEL = Regex("[A-Za-z0-9_-]{1,32}")
        val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

        /** Never armed for these (tokens of banking, payment, password, authenticator and system packages). */
        val REFUSED = listOf("bank", "pay", "wallet", "password", "authenticator", "keyguard", "systemui", "android.settings", "inputmethod")

        /** Words in a row's view id that name a comments / related section (real apps only; the testbed rows have no ids). */
        val ID_WORDS = listOf("comment", "reply", "related", "recommend", "pinglun", "tuijian")
    }
}
