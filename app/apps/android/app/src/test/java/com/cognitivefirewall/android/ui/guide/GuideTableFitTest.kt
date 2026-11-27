package com.cognitivefirewall.android.ui.guide

import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Block
import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Span
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guide's table (consequence levels 0-5) is drawn as a real grid when it fits and as one line per row at large
 * fonts, instead of the stacked blocks that read as broken layout. Widths in dp-as-pixels (density 1) for readability.
 */
class GuideTableFitTest {
    private val pad = 16f // 8 dp each side

    /** A 360 dp phone: 328 dp inside the guide's 16 dp page padding. "Level" in bold 14 sp ~ 38 dp + padding + rule. */
    private fun phone(fontScale: Float, width: Float = 328f) =
        GuideTableFit.choose(3, width, emPx = 14f * fontScale, cellPaddingPx = pad, firstColumnPx = 38f * fontScale + pad + 1f)

    @Test fun aPhoneAtNormalFontGetsAGridWithANarrowFirstColumn() {
        val g = phone(1.0f)
        assertNotNull(g)
        assertEquals(55f, g!!.firstColumnPx!!, 0.01f)
        assertNotNull("115% still fits", phone(1.15f))
    }

    @Test fun largeFontsFallBackToOneLinePerRow() {
        assertNull(phone(1.3f))
        assertNull(phone(2.0f))
        assertNotNull("a tablet at 200% has room for the grid", phone(2.0f, width = 768f))
    }

    @Test fun aWideFirstColumnSharesTheWidthEquallyAndOneColumnAlwaysFits() {
        val g = GuideTableFit.choose(2, 600f, 14f, pad, firstColumnPx = 300f)
        assertNotNull(g); assertNull(g!!.firstColumnPx)
        assertNotNull(GuideTableFit.choose(1, 100f, 28f, pad, 400f))
    }

    private fun bundled(dir: String): Block.Table {
        val app = sequenceOf(File("."), File("app"), File("apps/android/app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        return GuideMarkdown.parse(File(app, "src/main/res/$dir/how_it_works.md").readText()).filterIsInstance<Block.Table>().single()
    }

    private fun text(spans: List<Span>) = spans.joinToString("") { it.text }

    @Test fun oneLinePerRowReadsInBothLanguages() {
        val zh = bundled("raw-zh-rCN")
        val zh0 = GuideTableFit.rowLine(zh.header, zh.rows[0])
        assertEquals(Span("级别 0", bold = true), zh0.first())
        assertEquals("级别 0 · 没说什么事 · 编的例子：“早上好，周末愉快！”", text(zh0))
        assertEquals(1, zh0.count { it.bold })
        val en = bundled("raw")
        val en5 = GuideTableFit.rowLine(en.header, en.rows[5])
        assertTrue(text(en5).startsWith("Level 5 · Personal safety:"))
        assertTrue(text(en5).contains(" · Made-up example: \"I quit my blood pressure pills"))
        // every cell's text is kept, in order
        for (t in listOf(zh, en)) for (row in t.rows) {
            val line = text(GuideTableFit.rowLine(t.header, row))
            var at = 0
            for (cell in row) { val s = text(cell); val i = line.indexOf(s, at); assertTrue("$s in $line", i >= 0); at = i + s.length }
        }
    }

    @Test fun boldInsideACellStaysBoldAndEmptyCellsAreSkipped() {
        val header = listOf(listOf(Span("Name")), listOf(Span("What")), listOf(Span("Note")))
        val row = listOf(listOf(Span("Alpha")), listOf(Span("a "), Span("big", bold = true), Span(" one")), emptyList())
        val line = GuideTableFit.rowLine(header, row)
        assertEquals(listOf(Span("Alpha", true), Span(" · a "), Span("big", true), Span(" one")), line)
    }

    @Test fun theGuidePageDrawsTablesThroughTheFit() {
        val app = sequenceOf(File("."), File("app"), File("apps/android/app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val page = File(app, "src/main/java/com/cognitivefirewall/android/ui/guide/GuideScreen.kt").readText()
        assertTrue(page.contains("is Block.Table -> GuideTable(block)"))
        assertTrue(page.contains("GuideTableFit.choose(") && page.contains("GuideTableFit.rowLine("))
        assertFalse("the old stacked blocks are gone", page.contains("private fun TableRow("))
    }
}
