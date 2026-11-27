package com.cognitivefirewall.android.ui.guide

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.HairRule
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.SecondaryButton
import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Block
import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Span
import com.cognitivefirewall.android.ui.theme.ACorner
import com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors

/**
 * "How Unbubble decides" / "它是怎么判断的", the plain-language guide, bundled byte for byte as
 * res/raw/how_it_works.md (en) and res/raw-zh-rCN/how_it_works.md (zh) and drawn from its Markdown
 * ([GuideMarkdown]). Offline: no links, no WebView. The page title is the guide's own `#` heading. Shows nothing typed or read.
 */
@Composable
fun GuideScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val resources = LocalResources.current
    val blocks = remember(resources) {
        GuideMarkdown.parse(resources.openRawResource(R.raw.how_it_works).bufferedReader(Charsets.UTF_8).use { it.readText() })
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (block in blocks) GuideBlock(block)
        SecondaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).padding(top = 8.dp)) {
            Text(stringResource(R.string.action_back))
        }
    }
}

/** The entry link to the guide (reminder detail page, manual result card): a quiet text button next to the "preliminary" note. */
@Composable
fun HowItDecidesLink(onClick: () -> Unit, modifier: Modifier = Modifier) {
    // No side padding, so the label lines up with the note above it; underlined so it reads as a link. Still 48 dp high.
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = MinTouch), contentPadding = PaddingValues(vertical = 8.dp)) {
        Text(stringResource(R.string.guide_entry_link), style = MaterialTheme.typography.labelLarge.copy(textDecoration = TextDecoration.Underline))
    }
}

private fun annotated(spans: List<Span>): AnnotatedString = buildAnnotatedString {
    for (s in spans) if (s.bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.text) } else append(s.text)
}

@Composable
private fun GuideBlock(block: Block) {
    val c = LocalUnbubbleColors.current
    val body = MaterialTheme.typography.bodyLarge
    when (block) {
        is Block.Heading -> when (block.level) {
            1 -> ScreenTitle(block.spans.joinToString("") { it.text })
            2 -> Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HairRule()
                Text(annotated(block.spans), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            }
            else -> Text(annotated(block.spans), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp).semantics { heading() })
        }
        is Block.Paragraph -> Text(annotated(block.spans), style = body)
        is Block.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in block.items) Item("•", item, body)
        }
        is Block.Numbered -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((n, item) in block.items) Item("$n.", item, body, spoken = true)
        }
        is Block.Quote -> Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.tertiaryContainer, ACorner)
                .height(IntrinsicSize.Min),
        ) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            Text(annotated(block.spans), style = MaterialTheme.typography.bodyMedium, color = c.text2, modifier = Modifier.padding(12.dp))
        }
        is Block.Table -> GuideTable(block)
        Block.Rule -> HairRule(Modifier.padding(vertical = 4.dp))
    }
}

/** A list item: the marker (bullet glyph hidden from TalkBack; a number is read) and the text, wrapping under itself. */
@Composable
private fun Item(marker: String, spans: List<Span>, style: TextStyle, spoken: Boolean = false) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Text(
            marker,
            style = style.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.widthIn(min = 20.dp).padding(end = 8.dp).then(if (spoken) Modifier else Modifier.clearAndSetSemantics {}),
        )
        Text(annotated(spans), style = style, modifier = Modifier.weight(1f))
    }
}

/**
 * A table: a real grid when it fits the width at the current font size, else one line per row ([GuideTableFit]); zh and en,
 * light and dark (theme colours only), 200% font. Each row is read by TalkBack as one item.
 */
@Composable
private fun GuideTable(table: Block.Table) {
    val cell = MaterialTheme.typography.bodyMedium
    val head = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val padPx = with(density) { (CellPad * 2).toPx() }
        val firstPx = remember(table, cell, head, density) {
            val widths = listOf(measurer.measure(annotated(table.header.firstOrNull().orEmpty()), head).size.width) +
                table.rows.map { measurer.measure(annotated(it.firstOrNull().orEmpty()), cell).size.width }
            widths.max() + padPx + with(density) { 1.dp.toPx() }
        }
        val fit = GuideTableFit.choose(table.header.size, constraints.maxWidth.toFloat(), with(density) { cell.fontSize.toPx() }, padPx, firstPx)
        if (fit == null) TableLines(table) else TableGrid(table, fit, cell, head)
    }
}

private val CellPad = 8.dp

@Composable
private fun TableGrid(table: Block.Table, fit: GuideTableFit.Grid, cell: TextStyle, head: TextStyle) {
    val c = LocalUnbubbleColors.current
    Column(Modifier.fillMaxWidth().border(1.dp, c.rule, ACorner).clip(ACorner)) {
        GridRow(table.header, fit, head, Modifier.background(c.surface2))
        for (row in table.rows) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
            GridRow(row, fit, cell)
        }
    }
}

@Composable
private fun GridRow(cells: List<List<Span>>, fit: GuideTableFit.Grid, style: TextStyle, modifier: Modifier = Modifier) {
    val c = LocalUnbubbleColors.current
    val first = fit.firstColumnPx?.let { with(LocalDensity.current) { it.toDp() } }
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) {}) {
        cells.forEachIndexed { k, spans ->
            if (k > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(c.rule))
            val width = if (k == 0 && first != null) Modifier.width(first) else Modifier.weight(1f)
            Text(annotated(spans), style = style, modifier = width.padding(CellPad))
        }
    }
}

/** The narrow form: one wrapped line per row, rows between hairlines. */
@Composable
private fun TableLines(table: Block.Table) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        table.rows.forEachIndexed { i, row ->
            if (i > 0) HairRule()
            Text(annotated(GuideTableFit.rowLine(table.header, row)), style = MaterialTheme.typography.bodyLarge)
        }
    }
}
