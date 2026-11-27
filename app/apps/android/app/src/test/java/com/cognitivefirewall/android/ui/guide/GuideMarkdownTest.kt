package com.cognitivefirewall.android.ui.guide

import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Block
import com.cognitivefirewall.android.ui.guide.GuideMarkdown.Span
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The guide page's Markdown subset (headings, paragraphs, bold, lists, quote, table, rule; anything else plain). */
class GuideMarkdownTest {
    private fun p(text: String) = GuideMarkdown.parse(text)

    @Test fun headingsOfThreeLevelsAndTheTitle() {
        val b = p("# Title\n\n## Section ##\n### Sub\n#### not a heading")
        assertEquals(Block.Heading(1, listOf(Span("Title"))), b[0])
        assertEquals(Block.Heading(2, listOf(Span("Section"))), b[1])
        assertEquals(Block.Heading(3, listOf(Span("Sub"))), b[2])
        assertEquals(Block.Paragraph(listOf(Span("#### not a heading"))), b[3])
        assertEquals("Title", GuideMarkdown.title(b))
        assertEquals(Block.Heading(1, listOf(Span("C#"))), p("# C#")[0])
    }

    @Test fun boldRunsAndUnmatchedMarkersStayPlain() {
        assertEquals(listOf(Span("a "), Span("b c", bold = true), Span(" d")), GuideMarkdown.inline("a **b c** d"))
        assertEquals(listOf(Span("x", bold = true)), GuideMarkdown.inline("**x**"))
        assertEquals(listOf(Span("2 ** 3 is not bold")), GuideMarkdown.inline("2 ** 3 is not bold"))
        assertEquals(listOf(Span("empty **** stays")), GuideMarkdown.inline("empty **** stays"))
        assertEquals(listOf(Span("遇到一句话"), Span("说得比它拿出来的依据多", bold = true), Span("，")), GuideMarkdown.inline("遇到一句话**说得比它拿出来的依据多**，"))
    }

    @Test fun paragraphsJoinSoftBreaks() {
        assertEquals(listOf(Block.Paragraph(listOf(Span("one two"))), Block.Paragraph(listOf(Span("three")))), p("one\ntwo\n\nthree"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("第一行第二行")))), p("第一行\n第二行"))
    }

    @Test fun bulletAndNumberedLists() {
        val b = p("- **Opinions**: likes\n- second\n  continued\n\n1. first\n2. second")
        assertEquals(Block.Bullets(listOf(listOf(Span("Opinions", bold = true), Span(": likes")), listOf(Span("second continued")))), b[0])
        assertEquals(Block.Numbered(listOf(1 to listOf(Span("first")), 2 to listOf(Span("second")))), b[1])
        // a list right after a paragraph line starts a new block
        assertEquals(listOf(Block.Paragraph(listOf(Span("Choose:"))), Block.Bullets(listOf(listOf(Span("a"))))), p("Choose:\n- a"))
    }

    @Test fun blockquoteRuleAndTable() {
        assertEquals(Block.Quote(listOf(Span("A guide. Still early."))), p("> A guide.\n> Still early.")[0])
        assertEquals(listOf(Block.Paragraph(listOf(Span("a"))), Block.Rule, Block.Paragraph(listOf(Span("b")))), p("a\n\n---\n\nb"))
        val t = p("| Level | What |\n|---|---|\n| 0 | **Nothing** |\n| 1 |\n")[0] as Block.Table
        assertEquals(listOf(listOf(Span("Level")), listOf(Span("What"))), t.header)
        assertEquals(listOf(listOf(Span("0")), listOf(Span("Nothing", bold = true))), t.rows[0])
        assertEquals("short rows are padded", listOf(listOf(Span("1")), emptyList<Span>()), t.rows[1])
        // a pipe line without a separator row is plain text
        assertEquals(Block.Paragraph(listOf(Span("| not | a table |"))), p("| not | a table |")[0])
    }

    @Test fun anythingElseStaysPlainText() {
        val raw = "Some [link](x) and <b>html</b> and `code`."
        assertEquals(listOf(Block.Paragraph(listOf(Span(raw)))), p(raw))
    }

    /** Both bundled guides parse into the expected shape and lose no text. */
    @Test fun theBundledGuidesParse() {
        val res = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res")).first { it.isDirectory }
        for ((dir, title) in listOf("raw" to "How Unbubble decides", "raw-zh-rCN" to "它是怎么判断的")) {
            val text = File(res, "$dir/how_it_works.md").readText()
            val blocks = p(text)
            assertEquals(title, GuideMarkdown.title(blocks))
            assertEquals(1, blocks.count { it is Block.Heading && it.level == 1 })
            assertTrue(blocks.count { it is Block.Heading && it.level == 2 } >= 8)
            assertTrue(blocks.any { it is Block.Quote } && blocks.any { it is Block.Numbered } && blocks.any { it is Block.Rule })
            val table = blocks.filterIsInstance<Block.Table>().single()
            assertEquals(3, table.header.size); assertEquals(6, table.rows.size)
            assertTrue(blocks.filterIsInstance<Block.Bullets>().size >= 8)
            // No Markdown marker leaks into the drawn text.
            fun spans(b: Block): List<Span> = when (b) {
                is Block.Heading -> b.spans
                is Block.Paragraph -> b.spans
                is Block.Quote -> b.spans
                is Block.Bullets -> b.items.flatten()
                is Block.Numbered -> b.items.flatMap { it.second }
                is Block.Table -> b.header.flatten() + b.rows.flatten().flatten()
                Block.Rule -> emptyList()
            }
            val drawn = blocks.flatMap(::spans).joinToString("\n") { it.text }
            assertTrue("$dir: no ** left", !drawn.contains("**"))
            assertTrue("$dir: no leading #, - or >", drawn.lines().none { it.startsWith("#") || it.startsWith("- ") || it.startsWith("> ") })
            // every line's words of the source are still there (spot check on the last line and the table's level 5 example)
            assertTrue(drawn.contains(text.trimEnd().lines().last().trim()))
        }
    }
}
