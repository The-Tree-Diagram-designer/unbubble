package com.cognitivefirewall.testbed

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cognitivefirewall.testbed.C8Content.Role

/**
 * C8 (debug-only testbed): the View rows of the native end-of-article screens, shaped like common news / social app rows.
 * Paragraphs and subheadings are plain TextViews (the title, subheadings and section headers are accessibility headings);
 * a figure is an image without a description plus a short caption; a comment is a clickable row with an avatar, a name and
 * the comment; a related item a clickable row with a thumbnail and a title; feed posts and ads are clickable cards.
 * Images carry no description, so an accessibility service without flagIncludeNotImportantViews (the app's) does not see
 * them, as in most real apps. No row has an id: the probe's signals see only the structure.
 */
object C8Views {
    /** One view type per row shape (BODY and BODY_LAST share one; so do the two section headers). */
    fun typeOf(role: Role): Int = when (role) {
        Role.TITLE -> 0
        Role.BODY, Role.BODY_LAST -> 1
        Role.SUBHEAD -> 2
        Role.FIGURE -> 3
        Role.HDR_COMMENTS, Role.HDR_RELATED -> 4
        Role.COMMENT -> 5
        Role.RELATED -> 6
        Role.POST, Role.AD -> 7
        Role.SUGGEST -> 8
    }

    const val TYPE_COUNT = 9

    /** Rows a user taps (comments, related items, feed cards); everything else is not clickable. */
    fun clickable(role: Role): Boolean = role == Role.COMMENT || role == Role.RELATED || role == Role.POST || role == Role.AD

    fun dp(context: Context, v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun text(context: Context, sp: Float, bold: Boolean = false, color: Int = Color.rgb(0x16, 0x18, 0x1C)) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        setLineSpacing(0f, 1.2f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun box(context: Context, w: Int, h: Int, color: Int) = ImageView(context).apply {
        layoutParams = LinearLayout.LayoutParams(w, h)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, 6).toFloat()
        }
        // No content description: not important for accessibility (as in most apps).
    }

    /** A new (empty) row view of [role]'s shape. */
    fun create(context: Context, role: Role): View {
        val pad = dp(context, 16)
        return when (typeOf(role)) {
            0 -> text(context, 24f, bold = true).apply {
                setPadding(pad, pad, pad, pad / 2)
                isAccessibilityHeading = true
            }
            1 -> text(context, 18f).apply { setPadding(pad, pad / 2, pad, pad / 2) }
            2 -> text(context, 20f, bold = true).apply {
                setPadding(pad, pad, pad, pad / 4)
                isAccessibilityHeading = true
            }
            3 -> LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
                addView(box(context, ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 180), Color.rgb(0xC9, 0xD3, 0xDD)))
                addView(text(context, 13f, color = Color.rgb(0x55, 0x5B, 0x66)))
            }
            4 -> text(context, 18f, bold = true).apply {
                setPadding(pad, pad, pad, pad / 2)
                setBackgroundColor(Color.rgb(0xF1, 0xF2, 0xF5))
                isAccessibilityHeading = true
            }
            5 -> LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(pad, pad / 2, pad, pad / 2)
                isClickable = true
                setOnClickListener { }
                addView(box(context, dp(context, 40), dp(context, 40), Color.rgb(0xB8, 0xC4, 0xD6)))
                addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(context, 12), 0, 0, 0)
                        addView(text(context, 14f, bold = true, color = Color.rgb(0x33, 0x3A, 0x45)))
                        addView(text(context, 16f))
                    },
                )
            }
            6 -> LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
                isClickable = true
                setOnClickListener { }
                addView(box(context, dp(context, 64), dp(context, 64), Color.rgb(0xD9, 0xC9, 0xB8)))
                addView(text(context, 16f).apply { setPadding(dp(context, 12), 0, 0, 0) })
            }
            7 -> LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                isClickable = true
                setOnClickListener { }
                addView(text(context, 14f, bold = true, color = Color.rgb(0x33, 0x3A, 0x45)))
                addView(text(context, 17f))
            }
            else -> LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(pad, pad, pad, pad)
                setBackgroundColor(Color.rgb(0xF6, 0xF4, 0xEC))
                addView(text(context, 14f, bold = true).apply { setPadding(0, 0, dp(context, 12), 0) })
                addView(text(context, 14f))
            }
        }
    }

    /** Fills [view] (made by [create] for the same shape) with [row]. */
    fun bind(view: View, row: C8Content.Row) {
        when (typeOf(row.role)) {
            0, 1, 2, 4 -> (view as TextView).text = row.text
            3 -> ((view as LinearLayout).getChildAt(1) as TextView).text = row.text
            5 -> {
                val texts = (view as LinearLayout).getChildAt(1) as LinearLayout
                (texts.getChildAt(0) as TextView).text = row.text
                (texts.getChildAt(1) as TextView).text = row.secondary
            }
            6 -> ((view as LinearLayout).getChildAt(1) as TextView).text = row.text
            else -> {
                val l = view as LinearLayout
                (l.getChildAt(0) as TextView).text = row.text
                (l.getChildAt(1) as TextView).text = row.secondary
            }
        }
    }

    /**
     * A ListView adapter over [rows] (recycled views, one view type per shape). Only the rows a user taps are enabled: a
     * ListView reports every enabled row as clickable to accessibility, a RecyclerView only rows with a click listener, so
     * this keeps the recycled list's structure like a RecyclerView article's.
     */
    class Adapter(private val context: Context, var rows: List<C8Content.Row>) : BaseAdapter() {
        override fun getCount(): Int = rows.size

        override fun getItem(position: Int): Any = rows[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getViewTypeCount(): Int = TYPE_COUNT

        override fun getItemViewType(position: Int): Int = typeOf(rows[position].role)

        override fun areAllItemsEnabled(): Boolean = false

        override fun isEnabled(position: Int): Boolean = clickable(rows[position].role)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = rows[position]
            val v = convertView ?: create(context, row.role)
            bind(v, row)
            return v
        }
    }
}
