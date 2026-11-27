package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.pipeline.RedactedRead
import com.cognitivefirewall.android.core.pipeline.TextRead
import com.cognitivefirewall.android.platform.accessibility.ScreenTextWalkTest.FakeNode
import com.cognitivefirewall.android.platform.accessibility.ScreenTextWalkTest.FakeNodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Images and videos on screen become the training data's placeholders ("[image]", "[images:N]", "[video]", as
 * data-collect's bluesky/post.ts and en2-lib.mjs write them) at their place in the text the reading flow gets; icons,
 * avatars and image buttons do not; alt text is never read; the placeholders survive redaction. Synthetic trees only.
 */
class MediaMarksTest {
    private fun n(l: Int, t: Int, r: Int, b: Int, text: String? = null, role: String? = null, cls: String = "android.widget.TextView", vararg kids: FakeNode) =
        FakeNode(intArrayOf(l, t, r, b), text, role = role, cls = cls, children = kids.toMutableList())

    private fun text(root: FakeNode, mediaMinSidePx: Int = MediaMarks.minSideFor(1080), nodes: FakeNodes = FakeNodes()): String? =
        ScreenTextWalk.joinText(ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.TEXT), nodes, 400, 4_000, mediaMinSidePx)

    private val post = n(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout",
        n(0, 100, 1080, 200, "A made-up post about the town's water wheel."),
        n(24, 220, 120, 316, null, null, "android.widget.ImageView"), // avatar-sized: not media
        n(0, 330, 1080, 930, null, null, "android.widget.ImageView"),
        n(0, 940, 1080, 1540, null, null, "android.widget.ImageView"),
        n(0, 1550, 1080, 1650, "The photo shows the wheel standing still."),
        n(900, 1660, 1040, 1760, null, null, "android.widget.ImageButton"), // a share button
        n(0, 1770, 1080, 2300, null, null, "android.view.SurfaceView"),
    )

    @Test fun nativeMediaGetsThePlaceholdersAtTheirPlace() {
        assertEquals(
            listOf("A made-up post about the town's water wheel.", "[images:2]", "The photo shows the wheel standing still.", "[video]"),
            text(post)!!.split('\n'),
        )
    }

    @Test fun withoutTheSwitchTheTextIsUnchanged() {
        assertEquals(listOf("A made-up post about the town's water wheel.", "The photo shows the wheel standing still."), text(post, mediaMinSidePx = 0)!!.split('\n'))
    }

    @Test fun webImagesAndVideosUseTheirRolesAndAltTextIsNeverRead() {
        val nodes = FakeNodes()
        val main = n(0, 0, 1080, 1600, null, "main", "android.view.View",
            n(0, 0, 1080, 100, "Invented headline", "heading"),
            n(0, 100, 1080, 700, null, "image", "android.widget.Image"),
            n(0, 700, 1080, 800, "Invented paragraph under the picture.", "paragraph"),
            n(0, 800, 1080, 1400, null, "video", "android.view.View"),
        )
        val doc = n(0, 0, 1080, 2400, "Page title", "rootWebArea", "android.webkit.WebView", main)
        val root = n(0, 0, 1080, 2400, null, null, "android.widget.FrameLayout", n(0, 0, 1080, 2400, null, null, "android.webkit.WebView", doc))
        assertEquals(listOf("Invented headline", "[image]", "Invented paragraph under the picture.", "[video]"), text(root, nodes = nodes)!!.split('\n'))
        assertTrue("media nodes are recognised without reading any text of theirs", nodes.textRead.none { it.role == "image" || it.role == "video" })
    }

    @Test fun kindRules() {
        val side = MediaMarks.minSideFor(1080)
        assertEquals(360, side)
        assertEquals(MediaMarks.Kind.IMAGE, MediaMarks.kindOf("android.widget.ImageView", null, 0, 1080, 600, side))
        assertNull("too small (icon)", MediaMarks.kindOf("android.widget.ImageView", null, 0, 120, 120, side))
        assertNull("too flat (a divider)", MediaMarks.kindOf("android.widget.ImageView", null, 0, 1080, 40, side))
        assertNull("has text", MediaMarks.kindOf("android.widget.ImageView", null, 5, 1080, 600, side))
        assertNull("a button", MediaMarks.kindOf("android.widget.ImageButton", null, 0, 1080, 600, side))
        assertEquals(MediaMarks.Kind.VIDEO, MediaMarks.kindOf("android.view.TextureView", null, 0, 1080, 600, side))
        assertEquals(MediaMarks.Kind.VIDEO, MediaMarks.kindOf("android.view.View", "video", 0, 1080, 600, side))
        assertNull("off", MediaMarks.kindOf("android.widget.ImageView", null, 0, 1080, 600, 0))
        assertEquals("[image]", MediaMarks.images(1)); assertEquals("[images:3]", MediaMarks.images(3))
        assertEquals(MediaMarks.MIN_SIDE_FLOOR_PX, MediaMarks.minSideFor(100))
    }

    @Test fun theReadingPathWritesThemAndRedactionKeepsThem() {
        val nodes = FakeNodes()
        val keys = ItemKeys { "fake-per-connection-salt" }
        val key = keys.text("org.example.feed", 3, regionNodesOf(ScreenTextWalk.walk(post, nodes, ScreenTextWalk.Mode.STRUCTURE), nodes, STRUCTURE_MAX_NODES))
        val read = readItemText(post, 3, nodes, TextItemRef("org.example.feed", 3, key), keys, release = {}, maxChars = 8_000)
        val value = (read as TextRead.Text).value!!
        assertTrue(value.contains("[images:2]") && value.contains("[video]"))
        val redacted = RedactedRead.redact("org.example.feed", null, value, 0)!!.read.visibleText
        assertTrue("placeholders survive redaction: $redacted", redacted.contains("[images:2]") && redacted.contains("[video]"))
        assertFalse(redacted.contains("[redacted"))
    }
}
