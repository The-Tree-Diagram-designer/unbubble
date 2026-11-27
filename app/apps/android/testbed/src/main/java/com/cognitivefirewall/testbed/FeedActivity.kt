package com.cognitivefirewall.testbed

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray

/**
 * Emulator testbed (debug only, never shipped). Shows SYNTHETIC fixture posts, one per screen, so that each
 * visible window holds exactly one item:
 *  - text posts: plain TextViews (what the reading companion reads through accessibility nodes);
 *  - one image card: the fixture text drawn into a bitmap of an ImageView that exposes NO text (window-screenshot
 *    OCR path, API 34+).
 * Extras (adb): `--es only en-088,zh-065` shows only those ids; `--es scrollTo en-001` scrolls to that card.
 * The `bank` flavor shows a fake bank screen instead (blocked-tier package; must never be read).
 */
class FeedActivity : Activity() {

    private data class Post(val id: String, val kind: String, val lang: String, val surface: String, val text: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.FLAVOR == "bank") {
            setContentView(bankScreen())
            return
        }
        val only = intent.getStringExtra("only")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val posts = loadPosts().filter { only == null || it.id in only }
        // Edge-to-edge (targetSdk 36): pad the root by the system bars so no post sits under the status bar.
        val scroll = ScrollView(this).apply { id = View.generateViewId(); isFillViewport = true; fitsSystemWindows = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0xEE, 0xEF, 0xF3))
        }
        scroll.addView(column)
        setContentView(scroll)
        val cardViews = mutableMapOf<String, View>()
        scroll.post {
            val cardHeight = scroll.height - scroll.paddingTop - scroll.paddingBottom
            posts.forEach { post ->
                val card = if (post.kind == "image") imageCard(post, cardHeight) else textCard(post, cardHeight)
                cardViews[post.id] = card
                column.addView(card)
            }
            intent.getStringExtra("scrollTo")?.let { target ->
                column.post { cardViews[target]?.let { scroll.scrollTo(0, it.top) } }
            }
        }
    }

    private fun loadPosts(): List<Post> {
        val json = assets.open("feed.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Post(o.getString("id"), o.getString("kind"), o.getString("lang"), o.getString("surface"), o.getString("text"))
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun cardShell(height: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = height
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun surfaceLabel(surface: String): String = when (surface) {
        "social_post" -> "Social post"
        "chat_message" -> "Group chat"
        "comment" -> "Comment"
        "news_snippet" -> "News"
        "ad" -> "Sponsored"
        "sms" -> "Message"
        else -> "Post"
    }

    private fun panel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() }
    }

    private fun textCard(post: Post, height: Int): View = cardShell(height).apply {
        val p = panel()
        p.addView(TextView(context).apply {
            text = surfaceLabel(post.surface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.rgb(0x55, 0x5B, 0x66))
        })
        p.addView(TextView(context).apply {
            text = post.text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.rgb(0x12, 0x14, 0x18))
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(8), 0, dp(8))
        })
        addView(p)
        addView(syntheticFooter())
    }

    private fun imageCard(post: Post, height: Int): View = cardShell(height).apply {
        val width = resources.displayMetrics.widthPixels - dp(32)
        val imageHeight = (height * 0.62).toInt()
        val image = ImageView(context).apply {
            setImageBitmap(textBitmap(post.text, width, imageHeight))
            scaleType = ImageView.ScaleType.FIT_XY
            // Exposed as a node (so the structure read sees a large media region) but with NO text or description:
            // the only way to read it is a screenshot of this window + on-device OCR.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            layoutParams = LinearLayout.LayoutParams(width, imageHeight)
        }
        addView(image)
        addView(syntheticFooter())
    }

    private fun textBitmap(text: String, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(0x1F, 0x3A, 0x5F), Color.rgb(0x4A, 0x1F, 0x5F), Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = w / 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val pad = w / 12
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, w - 2 * pad)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.1f)
            .build()
        c.save()
        c.translate(pad.toFloat(), ((h - layout.height) / 2f).coerceAtLeast(pad.toFloat()))
        layout.draw(c)
        c.restore()
        return bmp
    }

    private fun syntheticFooter(): TextView = TextView(this).apply {
        text = "Synthetic test content"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Color.rgb(0x88, 0x8E, 0x99))
        gravity = Gravity.END
        setPadding(0, dp(8), dp(4), 0)
    }

    private fun bankScreen(): View = ScrollView(this).apply {
        fitsSystemWindows = true // padded by the system bars (edge-to-edge); the column keeps its own padding
        setBackgroundColor(Color.rgb(0xF3, 0xF6, 0xF9))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(context).apply {
                text = "Testbed Bank (synthetic demo, not a real bank)"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(Color.rgb(0x0B, 0x2E, 0x4F))
            })
            addView(TextView(context).apply {
                text = "Account 6222 0000 0000 0000\nAvailable balance: 0.00\nVerification code: 000000"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setPadding(0, dp(24), 0, dp(24))
            })
            addView(Button(context).apply { text = "Transfer" })
        })
    }
}
