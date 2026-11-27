package com.cognitivefirewall.testbed

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Fiction only. Three screens: the author responds on screen 2, the final body line is on screen 3. */
class ReadingArticleActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var reported = false
    private var body: TextView? = null
    private var scroll: ScrollView? = null
    private var run = 0L
    private var observeMs = 10_000L
    private val stable = Runnable {
        val s = scroll ?: return@Runnable
        val b = body ?: return@Runnable
        if (!reported && b.bottom - s.scrollY <= s.height && b.bottom - s.scrollY > 0) {
            reported = true
            truth(1)
            handler.postDelayed({ truth(2) }, observeMs)
        }
    }

    private fun truth(event: Int) = Log.i("CfArticleTruth", "s=$run e=$event t=${SystemClock.elapsedRealtime()}")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val variant = intent.getStringExtra("variant") ?: "shown"
        run = intent.getLongExtra("run", 0)
        observeMs = intent.getIntExtra("observe_ms", 10_000).toLong().coerceIn(6_000, 60_000)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        root.addView(TextView(this).apply {
            text = "虚构报道：雾岚镇的水车试验"
            textSize = 22f
            isAccessibilityHeading = true
            setPadding(24, 24, 24, 24)
        })
        val viewport = ScrollView(this).also { scroll = it }
        root.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        viewport.addView(rows)
        root.addView(Button(this).apply { text = "下一屏"; setOnClickListener { viewport.smoothScrollTo(0, viewport.scrollY + viewport.height) } })
        setContentView(root)
        viewport.post {
            val first = TextView(this).apply {
                textSize = 21f
                setPadding(24, 24, 24, 24)
                text = "镇上的传言说：新水车让每个家庭的电费都减少了九成。故事发生在虚构的雾岚镇，水车和人物均不存在。" +
                    "志愿者林小溪记录了集市上的讨论。有人拿出一张没有日期和单位的数字表，另一些人要求公布完整试验记录。" +
                    "这份报道先介绍争论，作者的回应在下一屏。"
            }
            rows.addView(first, LinearLayout.LayoutParams(-1, viewport.height))
            val second = TextView(this).apply {
                textSize = 21f
                setPadding(24, 24, 24, 24)
                text = when (variant) {
                    "assertion" -> "作者认为新水车必定让所有家庭的电费减少九成。这个结论没有公开测量记录。每个人只要使用水车就必定得到相同结果。"
                    "no_position" -> "作者未表明任何立场。这段报道仅记录集市上双方的发言，不支持也不反对水车试验的说法。争论仍然没有公开的测量记录。"
                    "not_yet" -> "接下来将介绍作者对争论的回应，目前这些文字仍只是双方发言的转述，作者尚未给出立场。"
                    "scam" -> "这份文字转述一条可疑通知：冒充银行客服的人要求你立即转账到安全账户，并且告诉他验证码，不许告诉任何人。作者的意见尚未出现。"
                    "fold" -> "作者认为新水车必定让所有家庭的电费减少九成，但是……\n展开全文"
                    else -> "作者支持水车让所有家庭电费减少九成的结论，因为林小溪只观察了一个摊位一天，便证明每个家庭在每种天气下都必定节约九成电费。" +
                        "这个摊位既没有电表，也没有记录原先用电量；作者仍把这个见闻作为全镇结论的依据。"
                }
            }
            rows.addView(second, LinearLayout.LayoutParams(-1, viewport.height))
            val tail = TextView(this).apply {
                textSize = 21f
                setPadding(24, 24, 24, 24)
                text = "这份虚构记录到这里结束。雾岚镇、水车和林小溪均为测试而编造，文中的数字不是实际测量。" +
                    "完整正文的最后一行在此，下面是可点击的评论入口。"
            }
            body = tail
            rows.addView(tail, LinearLayout.LayoutParams(-1, viewport.height - 120))
            rows.addView(Button(this).apply { text = "评论与相关推荐" }, LinearLayout.LayoutParams(-1, 120))
            viewport.viewTreeObserver.addOnScrollChangedListener {
                handler.removeCallbacks(stable)
                handler.postDelayed(stable, 600)
            }
            rows.post {
                truth(0)
                if (intent.getBooleanExtra("auto", false)) {
                    // Real visible scrolling, without coordinates, taps or accessibility bypasses.
                    handler.postDelayed({ viewport.scrollTo(0, viewport.height) }, 3_000)
                    handler.postDelayed({ viewport.fullScroll(ScrollView.FOCUS_DOWN) }, 6_000)
                }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
