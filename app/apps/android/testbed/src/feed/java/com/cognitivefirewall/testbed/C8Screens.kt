package com.cognitivefirewall.testbed

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/*
 * C8: native end-of-article screens of the debug-only testbed (never shipped),
 * for the C8 structure probe (C8ProbeService, counts and booleans only). Every screen writes its own ground truth into
 * C8Truth from its layout (the last body paragraph completely on screen or above it); the probe's signals never read it.
 * Started by adb: `am start -S -n com.cognitivefirewall.testbed/.C8ListArticleActivity [--ez paged true]`, and likewise
 * C8ComposeArticleActivity, C8TextArticleActivity, C8ScrollArticleActivity, C8FeedActivity.
 */

/**
 * An article in a RECYCLED LIST: the framework ListView. androidx RecyclerView is not in this build's offline dependency
 * cache (adding it needs a download from Google Maven); both expose the same fields to accessibility (CollectionInfo,
 * ACTION_SCROLL_FORWARD / BACKWARD while they can scroll, TYPE_VIEW_SCROLLED with fromIndex / toIndex / itemCount), and the
 * adapter enables only the tappable rows so that, as in a RecyclerView, only they are clickable (C8Views.Adapter).
 *
 * `--ez paged true`: the list grows while the user scrolls, like apps that load an article or its comments in parts:
 * the title and 12 body rows first, 12 more each time the last row comes on screen (after `--ei pageDelayMs`, default
 * 400 ms), comments and related rows only after the whole body. `--ez loadAtEnd true` loads the next part only once the
 * list cannot scroll further (no prefetch): with a slow load (`--ei pageDelayMs 2000`) each part's end is then a moment
 * where "the list cannot scroll further" although the article goes on.
 */
open class C8ListArticleActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var all: List<C8Content.Row>
    private lateinit var adapter: C8Views.Adapter
    private lateinit var list: ListView
    private var shown = 0
    private var loading = false
    private var lastBody = -1

    protected open fun rows(): List<C8Content.Row> = C8Content.article()

    protected open val screenName: String
        get() = when {
            !intent.getBooleanExtra("paged", false) -> "list"
            intent.getBooleanExtra("loadAtEnd", false) -> "list-paged-end"
            else -> "list-paged"
        }

    protected open val isArticle: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        all = rows()
        lastBody = C8Content.lastBodyIndex(all)
        val paged = isArticle && intent.getBooleanExtra("paged", false)
        val loadAtEnd = intent.getBooleanExtra("loadAtEnd", false)
        val pageDelayMs = intent.getIntExtra("pageDelayMs", PAGE_DELAY_MS.toInt()).coerceIn(0, 10_000).toLong()
        shown = if (paged) endAfterBodyRows(0, PART) else all.size
        adapter = C8Views.Adapter(this, all.subList(0, shown))
        list = ListView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            divider = null
            adapter = this@C8ListArticleActivity.adapter
        }
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) = Unit

            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                updateTruth()
                val atEnd = if (loadAtEnd) !list.canScrollVertically(1) else first + visible >= total
                if (paged && total > 0 && atEnd && shown < all.size && !loading) {
                    loading = true
                    main.postDelayed({
                        shown = nextPart(shown)
                        adapter.rows = all.subList(0, shown)
                        adapter.notifyDataSetChanged()
                        loading = false
                        list.post { updateTruth() }
                    }, pageDelayMs)
                }
            }
        })
        setContentView(list)
    }

    override fun onResume() {
        super.onResume()
        C8Truth.enter(screenName, isArticle, all.size)
        list.post { updateTruth() }
    }

    private fun updateTruth() {
        C8Truth.loadedRows = shown
        if (!isArticle || lastBody < 0 || lastBody >= shown) {
            C8Truth.bodyEnded = false
            return
        }
        val first = list.firstVisiblePosition
        C8Truth.bodyEnded = if (first > lastBody) {
            true
        } else {
            val child = list.getChildAt(lastBody - first)
            child != null && child.bottom <= list.height - list.paddingBottom
        }
    }

    /** The next 12 body rows; once the body is complete, comments and related all at once. */
    private fun nextPart(from: Int): Int {
        val comments = all.indexOfFirst { it.role == C8Content.Role.HDR_COMMENTS }
        return if (from >= comments) all.size else endAfterBodyRows(from, PART)
    }

    private fun endAfterBodyRows(from: Int, count: Int): Int {
        var bodies = 0
        var i = from
        while (i < all.size) {
            val role = all[i].role
            if (role == C8Content.Role.HDR_COMMENTS) return i
            if (role == C8Content.Role.BODY || role == C8Content.Role.BODY_LAST) {
                if (bodies == count) return i
                bodies++
            }
            i++
        }
        return all.size
    }

    private companion object {
        const val PART = 12
        const val PAGE_DELAY_MS = 400L
    }
}

/** A FEED of short posts (with suggestion cards and ads) in the same recycled list: no article, nothing ends. */
class C8FeedActivity : C8ListArticleActivity() {
    override fun rows(): List<C8Content.Row> = C8Content.feed()

    override val screenName: String get() = "feed"

    override val isArticle: Boolean = false
}

/** An article that is ONE long TextView in a ScrollView (title and body in one text). */
class C8TextArticleActivity : Activity() {
    private lateinit var scroll: ScrollView
    private lateinit var text: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = C8Views.dp(this, 16)
        text = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.rgb(0x16, 0x18, 0x1C))
            setLineSpacing(0f, 1.2f)
            setPadding(pad, pad, pad, pad)
            text = C8Content.article().first().text + "\n\n" + C8Content.bodyText()
        }
        scroll = ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(text)
        }
        scroll.viewTreeObserver.addOnScrollChangedListener { updateTruth() }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        C8Truth.enter("text", true, 1)
        C8Truth.loadedRows = 1
        scroll.post { updateTruth() }
    }

    /**
     * The body ends with the text: its last line is on screen. The TextView is the ScrollView's direct child, so its
     * bottom is in the ScrollView's content coordinates (the top padding included), like the visible bottom edge.
     */
    private fun updateTruth() {
        val visibleBottom = scroll.scrollY + scroll.height - scroll.paddingBottom
        C8Truth.bodyEnded = text.height > 0 && text.bottom - text.paddingBottom <= visibleBottom
    }
}

/** An article as NON-recycled rows in a ScrollView (LinearLayout of the same rows as the list, built once). */
class C8ScrollArticleActivity : Activity() {
    private lateinit var scroll: ScrollView
    private var lastBodyView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rows = C8Content.article()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (row in rows) {
            val v = C8Views.create(this, row.role)
            C8Views.bind(v, row)
            column.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (row.role == C8Content.Role.BODY_LAST) lastBodyView = v
        }
        scroll = ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(column)
        }
        scroll.viewTreeObserver.addOnScrollChangedListener { updateTruth() }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        C8Truth.enter("scroll-rows", true, (scroll.getChildAt(0) as LinearLayout).childCount)
        C8Truth.loadedRows = C8Truth.totalRows
        scroll.post { updateTruth() }
    }

    private fun updateTruth() {
        val v = lastBodyView ?: return
        val viewportBottom = scroll.scrollY + scroll.height - scroll.paddingTop - scroll.paddingBottom
        C8Truth.bodyEnded = v.height > 0 && v.bottom <= viewportBottom
    }
}
