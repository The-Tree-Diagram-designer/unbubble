package com.cognitivefirewall.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.theme.ACorner
import com.cognitivefirewall.android.ui.theme.KickerStyle
import com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/*
 * The app's look parts and ink accents. Colours only from ui/theme.
 * - [brutal]: the neo-brutalist mark (3 dp border + 5 dp hard offset shadow). Only the reminder card and the main button.
 * - [Kicker]: small upper-case label above a block.
 * - [BrushRule]: the brush-stroke divider (screen title, reminder card header).
 * - [MarkerText]: text with a hand-drawn red marker stroke under a range, line by line, so it wraps correctly.
 * - [Logo9A] / [BubbleIllustration] / [EmptyState]: the bubble mark. Decorative (no content description).
 */

/** Hard shadow offset and border width of the brutalist mark. */
val BrutalShadow = 5.dp
val BrutalBorder = 3.dp

/**
 * The brutalist mark: hard offset shadow, 3 dp border, filled background. The shadow is drawn outside the bounds, so the
 * caller leaves [BrutalShadow] of room at the end and the bottom (the composables below do this themselves).
 */
fun Modifier.brutal(fill: Color, edge: Color, shadow: Dp = BrutalShadow, border: Dp = BrutalBorder): Modifier = this
    .drawBehind {
        val o = shadow.toPx()
        val r = 4.dp.toPx()
        drawRoundRect(edge, topLeft = Offset(o, o), size = size, cornerRadius = CornerRadius(r, r))
    }
    .border(border, edge, ACorner)
    .background(fill, ACorner)

/** The reminder card (the only card with the brutalist mark). */
@Composable
fun BrutalCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalUnbubbleColors.current
    Column(
        modifier
            .padding(end = BrutalShadow, bottom = BrutalShadow)
            .fillMaxWidth()
            .brutal(c.card, c.shadow)
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/** Small upper-case kicker (Latin text is upper-cased; CJK is unaffected). */
@Composable
fun Kicker(text: String, modifier: Modifier = Modifier, color: Color = LocalUnbubbleColors.current.text) {
    Text(text.uppercase(Locale.ROOT), style = KickerStyle, color = color, modifier = modifier)
}

/** A thin rule between list rows (Swiss). */
@Composable
fun HairRule(modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(modifier.fillMaxWidth().height(1.dp).background(LocalUnbubbleColors.current.rule))
}

/**
 * Ink accent: one brush stroke as a divider, tapered at the start, a little wave, a dry split near the end. Drawn from
 * a fixed outline scaled to the width, so it looks the same on every screen; decorative only.
 */
@Composable
fun BrushRule(modifier: Modifier = Modifier, height: Dp = 7.dp, color: Color = LocalUnbubbleColors.current.ink) {
    Canvas(modifier.fillMaxWidth().height(height).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) { drawBrush(color) }
}

private val BRUSH_TOP = floatArrayOf(0f, .60f, .02f, .40f, .08f, .30f, .20f, .26f, .34f, .34f, .50f, .22f, .66f, .28f, .80f, .18f, .92f, .24f, .985f, .14f, 1f, .30f)
private val BRUSH_BOTTOM = floatArrayOf(1f, .44f, .96f, .58f, .86f, .62f, .72f, .74f, .56f, .84f, .42f, .74f, .26f, .86f, .12f, .78f, .04f, .74f, 0f, .60f)

private fun DrawScope.drawBrush(color: Color) {
    val w = size.width
    val h = size.height
    val p = Path()
    fun x(i: Int, a: FloatArray) = a[i * 2] * w
    fun y(i: Int, a: FloatArray) = a[i * 2 + 1] * h
    val pts = ArrayList<Offset>()
    for (i in 0 until BRUSH_TOP.size / 2) pts += Offset(x(i, BRUSH_TOP), y(i, BRUSH_TOP))
    for (i in 0 until BRUSH_BOTTOM.size / 2) pts += Offset(x(i, BRUSH_BOTTOM), y(i, BRUSH_BOTTOM))
    smoothClosed(p, pts)
    drawPath(p, color)
    // Dry-brush split: a thin streak of paper inside the stroke near its end.
    val gap = Path()
    gap.moveTo(.70f * w, .48f * h)
    gap.quadraticTo(.80f * w, .40f * h, .90f * w, .44f * h)
    gap.quadraticTo(.82f * w, .50f * h, .70f * w, .48f * h)
    gap.close()
    drawPath(gap, Color.Transparent, blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
}

/** A closed path through the midpoints of [pts], each point a quadratic control: a soft, hand-made outline. */
private fun smoothClosed(p: Path, pts: List<Offset>) {
    val n = pts.size
    fun mid(a: Offset, b: Offset) = Offset((a.x + b.x) / 2, (a.y + b.y) / 2)
    val start = mid(pts[n - 1], pts[0])
    p.moveTo(start.x, start.y)
    for (i in 0 until n) {
        val m = mid(pts[i], pts[(i + 1) % n])
        p.quadraticTo(pts[i].x, pts[i].y, m.x, m.y)
    }
    p.close()
}

/**
 * Ink accent: [text] with one hand-drawn red marker stroke under [markStart, markEnd) (the flagged words). The
 * stroke is drawn per laid-out line, so a range that wraps gets one stroke per line, each with slightly different ragged
 * edges; the text stays in full ink on top (contrast is measured on the blended marker colour).
 */
@Composable
fun MarkerText(
    text: AnnotatedString,
    markStart: Int,
    markEnd: Int,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalUnbubbleColors.current.text,
    maxLines: Int = Int.MAX_VALUE,
) {
    val marker = LocalUnbubbleColors.current.marker
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
        modifier = modifier.drawBehind {
            val l = layout ?: return@drawBehind
            val s = markStart.coerceIn(0, text.length)
            val e = markEnd.coerceIn(s, text.length)
            if (s == e) return@drawBehind
            val last = l.lineCount - 1
            val first = l.getLineForOffset(s)
            val end = min(l.getLineForOffset(e - 1), last)
            for (line in first..end) {
                val a = max(s, l.getLineStart(line))
                val b = min(e, l.getLineEnd(line, visibleEnd = true))
                if (a >= b) continue
                val x1 = min(l.getBoundingBox(a).left, l.getBoundingBox(b - 1).left)
                val x2 = max(l.getBoundingBox(a).right, l.getBoundingBox(b - 1).right)
                drawMarker(marker, x1, x2, l.getLineTop(line), l.getLineBottom(line), line * 131 + text.length)
            }
        },
    )
}

/**
 * One marker stroke over a line segment: the lower ~60% of the line box, ragged top and bottom edges (a wobble point about
 * every 28 dp), chisel-slanted ends like a real marker tip. Deterministic per line, so it never shimmers between frames.
 */
private fun DrawScope.drawMarker(color: Color, x1: Float, x2: Float, top: Float, bottom: Float, seed: Int) {
    val h = bottom - top
    val pad = 3.dp.toPx()
    val l = x1 - pad
    val r = x2 + pad
    val y1 = top + h * .40f
    val y2 = bottom - h * .10f
    val w = r - l
    fun j(k: Int): Float {
        var v = seed * 73856093 xor (k * 19349663)
        v = v xor (v ushr 13)
        v *= 0x5bd1e995
        v = v xor (v ushr 15)
        return ((v and 0xffff) / 65535f) * 2f - 1f
    }
    val t = h * .07f
    val slant = h * .12f
    val n = max(3, (w / 28.dp.toPx()).toInt())
    val pts = ArrayList<Offset>()
    for (i in 0..n) pts += Offset(l + slant + (w - slant) * i / n + (if (i in 1 until n) j(i + 100) * 4f else 0f), y1 + t * j(i))
    pts += Offset(r + 2f + slant * .3f, (y1 + y2) / 2 + t * j(77))
    for (i in n downTo 0) pts += Offset(l + (w - slant) * i / n + (if (i in 1 until n) j(i + 200) * 4f else 0f), y2 + t * j(i + 50))
    pts += Offset(l - 2f, (y1 + y2) / 2 + t * j(78))
    val p = Path()
    smoothClosed(p, pts)
    drawPath(p, color)
}

/** The in-app logo, tinted with the theme's ink (dark mode). Decorative. */
@Composable
fun Logo9A(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painterResource(R.drawable.ic_logo_9a),
        null,
        colorFilter = ColorFilter.tint(LocalUnbubbleColors.current.ink),
        modifier = modifier.size(size),
    )
}

/** The large bubble with all its dots (empty state, onboarding). Decorative. */
@Composable
fun BubbleIllustration(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painterResource(R.drawable.ill_bubble_9a),
        null,
        colorFilter = ColorFilter.tint(LocalUnbubbleColors.current.ink),
        modifier = modifier.size(size),
    )
}

/** Empty state: the bubble, a short brush stroke, the title and a quiet note, centred. */
@Composable
fun EmptyState(title: String, note: String?, modifier: Modifier = Modifier) {
    val c = LocalUnbubbleColors.current
    Column(modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BubbleIllustration(132.dp)
        BrushRule(Modifier.widthIn(max = 160.dp).padding(vertical = 10.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = c.text, textAlign = TextAlign.Center)
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodyMedium, color = c.text2, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).widthIn(max = 300.dp))
        }
    }
}

/** A brand row: the logo in an ink-framed tile and the screen title next to it, the brush stroke under both. */
@Composable
fun BrandTitle(title: String, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    val c = LocalUnbubbleColors.current
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Logo9A(
                42.dp,
                Modifier
                    .border(2.5.dp, c.ink, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .background(c.card, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .padding(3.dp),
            )
            Text(title, style = MaterialTheme.typography.headlineSmall, color = c.text, modifier = Modifier.weight(1f).semantics { heading() })
            trailing?.invoke(this)
        }
        BrushRule(Modifier.padding(top = 10.dp))
    }
}

/**
 * A count: the number big, the rest of the (already localized) phrase next to it. [phrase] is the full
 * formatted string, e.g. "2 条提醒" / "2 nudges"; if the number is not at its start or end, the phrase is shown as is.
 */
@Composable
fun BigCount(count: Int, phrase: String, modifier: Modifier = Modifier) {
    val c = LocalUnbubbleColors.current
    val n = count.toString()
    val rest = when {
        phrase.startsWith(n) -> phrase.removePrefix(n).trim()
        phrase.endsWith(n) -> phrase.removeSuffix(n).trim()
        else -> null
    }
    if (rest == null) {
        Text(phrase, style = MaterialTheme.typography.titleLarge, color = c.text, modifier = modifier)
        return
    }
    Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(n, style = MaterialTheme.typography.displayLarge, color = c.text)
        Text(rest, style = MaterialTheme.typography.titleMedium, color = c.text, modifier = Modifier.padding(bottom = 8.dp))
    }
}

/** The secondary button: ink outline (2 dp), card fill, square-ish corners, bold label. */
@Composable
fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val c = LocalUnbubbleColors.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = MinTouch),
        enabled = enabled,
        shape = ACorner,
        border = BorderStroke(2.dp, if (enabled) c.ink else c.rule),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = c.card, contentColor = c.ink),
        content = content,
    )
}
