package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.platform.capture.IntRect
import java.security.MessageDigest
import java.util.Base64

/*
 * "The user dwells on an image/video region with little accessible text", decided
 * from node STRUCTURE only: bounds, class name, view id and per-node text LENGTH. The guarded structural
 * read (AccessibilityNodeAccess.kt, behind NodeReadGuard) produces [RegionNode]s; no text is kept. Pure and
 * JVM-tested. Heuristics are starting parameters, UNVERIFIED on real apps.
 */

/**
 * Structure of one ON-SCREEN node ([ScreenTextWalk]: off-screen web nodes are not included even when
 * they are reported visibleToUser = true, as Chromium's source says (modelled in JVM tests; on API 37 /
 * WebView 145 they came as visibleToUser = false while a system bar was listed above the app)). Carries no text:
 * only how many characters it shows.
 */
data class RegionNode(
    val bounds: IntRect,
    val className: String?,
    val viewId: String?,
    /**
     * Length of the node's text (0 for none; password/editable nodes and their subtrees are reported as 0, never read;
     * 0 too for a document node, whose text is the page title and not shown on the page).
     */
    val textChars: Int,
    val visibleToUser: Boolean,
    /** An editable field (what the user types): never read, never covered by an overlay chip. */
    val editable: Boolean = false,
    /**
     * Web nodes only: a non-negative hash of the node's child-index path from the nearest main / outermost article
     * (else the web root) ([ScreenNode.position]; document position, never content), so a web page whose screens look
     * alike (same bounds and text lengths, also with div > p wrappers) still yields a new item key per scroll
     * position, and ads inserted outside main do not shift it. -1 for native nodes (their keys are unchanged).
     */
    val webPosition: Long = -1,
    /** A web node (Chrome / WebView content): never a window-screenshot candidate, and no region may overlap it. */
    val web: Boolean = false,
) {
    /** Never print view ids (they can name screens). */
    override fun toString(): String = "RegionNode(${bounds.width}x${bounds.height}, textChars=$textChars)"
}

/**
 * The structure read's output: the kept on-screen nodes of a [ScreenTextWalk.Mode.STRUCTURE] walk (document order,
 * after the per-document main / article scope; input fields of excluded web regions are included with 0 chars for the
 * chip's avoid list), at most [maxNodes]. Text LENGTHS only ([ScreenNodes.textLength]): the text is never kept, logged
 * or passed on, so the item key (ItemKeys.text) can change as the user scrolls; the text itself is read only after the
 * dwell.
 */
fun <N> regionNodesOf(walk: ScreenWalk<N>, nodes: ScreenNodes<N>, maxNodes: Int): List<RegionNode> {
    val out = ArrayList<RegionNode>(minOf(walk.kept.size, maxNodes))
    for (v in walk.kept) {
        if (out.size >= maxNodes) break
        out += RegionNode(
            bounds = IntRect(v.left, v.top, v.right, v.bottom),
            className = nodes.className(v.node),
            viewId = nodes.viewId(v.node),
            textChars = if (v.sensitive || v.excluded || !v.ownText) 0 else nodes.textLength(v.node),
            visibleToUser = true,
            editable = v.editable,
            webPosition = if (v.webContent >= 0) v.position else -1,
            web = v.webContent >= 0,
        )
    }
    return out
}

/**
 * The structure read of one screen ([structureReadOf]): the kept nodes ([regionNodesOf]) and [webAreas], the visible
 * bounds of each web content on screen (its WebView host, clipped; [ScreenWalk.webHosts]). Web pixels may lie anywhere in
 * a web area, also where the scope kept no web node (main scrolled off, only comments on screen), so no window-screenshot
 * region may overlap one. Metadata only.
 */
class StructureRead(val nodes: List<RegionNode>, val webAreas: List<IntRect> = emptyList()) {
    override fun toString(): String = "StructureRead(nodes=${nodes.size}, webAreas=${webAreas.size})"
}

/** [regionNodesOf] plus the walk's web areas. */
fun <N> structureReadOf(walk: ScreenWalk<N>, nodes: ScreenNodes<N>, maxNodes: Int): StructureRead =
    StructureRead(regionNodesOf(walk, nodes, maxNodes), walk.webHosts.map { IntRect(it[0], it[1], it[2], it[3]) }.filterNot { it.isEmpty })

/** A candidate media region: where a window screenshot + OCR could add text the tree does not expose. */
data class MediaRegion(
    /** Visible part of the region (clipped to the window), screen pixels. */
    val bounds: IntRect,
    /** visible area / full node area (eligibility `visibleFraction`). */
    val visibleFraction: Double,
    /** Accessible characters found inside the region (<= [SparseRegionFinder.Config.maxTextChars]). */
    val textChars: Int,
    /** Identity seed (class + view id + quantized bounds). Hash it with [RegionKeys] before use; never log it. */
    val identitySeed: String,
) {
    override fun toString(): String = "MediaRegion(${bounds.width}x${bounds.height}, visible=$visibleFraction, textChars=$textChars)"
}

object SparseRegionFinder {
    data class Config(
        /** A region must cover at least this fraction of the window... */
        val minWindowFraction: Double = 0.12,
        /** ...and be at least this many pixels on each side. */
        val minSidePx: Int = 160,
        /** "Little accessible text": at most this many characters inside the region. */
        val maxTextChars: Int = 24,
        /** Bounds are quantized to this grid for the identity (scrolling moves the region → new identity). */
        val quantumPx: Int = 16,
    )

    val DEFAULT: Config = Config()

    private val MEDIA_CLASS_HINTS = listOf("Image", "Video", "Surface", "Texture", "Player", "Camera", "Canvas")

    /** Media-like class name (android.widget.ImageView, VideoView, SurfaceView, TextureView, ...). */
    fun looksLikeMedia(className: String?): Boolean = className != null && MEDIA_CLASS_HINTS.any { className.contains(it) }

    /**
     * The best media region in [window], or null. Candidates are visible nodes with a media-like class name
     * that are large enough; text inside a candidate is the sum of text lengths of nodes whose center lies
     * inside it. The largest visible candidate with sparse text wins (ties: the
     * one nearest the window center, then the first in tree order).
     */
    fun find(nodes: List<RegionNode>, window: IntRect, config: Config = DEFAULT): MediaRegion? {
        if (window.isEmpty) return null
        val minArea = (window.area * config.minWindowFraction).toLong()
        val textNodes = nodes.filter { it.visibleToUser && it.textChars > 0 }
        var best: MediaRegion? = null
        var bestArea = -1L
        var bestDist = Long.MAX_VALUE
        for (n in nodes) {
            if (!n.visibleToUser || !looksLikeMedia(n.className)) continue
            val visible = n.bounds.intersect(window) ?: continue
            if (visible.width < config.minSidePx || visible.height < config.minSidePx || visible.area < minArea) continue
            val chars = textNodes.sumOf { t -> if (contains(visible, t.bounds)) t.textChars else 0 }
            if (chars > config.maxTextChars) continue
            val dist = centerDistance(visible, window)
            if (visible.area > bestArea || (visible.area == bestArea && dist < bestDist)) {
                bestArea = visible.area
                bestDist = dist
                val fraction = if (n.bounds.area == 0L) 0.0 else visible.area.toDouble() / n.bounds.area.toDouble()
                best = MediaRegion(visible, fraction.coerceIn(0.0, 1.0), chars, seed(n, config.quantumPx))
            }
        }
        return best
    }

    private fun contains(region: IntRect, b: IntRect): Boolean {
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        return cx >= region.left && cx < region.right && cy >= region.top && cy < region.bottom
    }

    private fun centerDistance(a: IntRect, b: IntRect): Long {
        val dx = ((a.left + a.right) - (b.left + b.right)).toLong()
        val dy = ((a.top + a.bottom) - (b.top + b.bottom)).toLong()
        return dx * dx + dy * dy
    }

    private fun seed(n: RegionNode, q: Int): String {
        fun qz(v: Int) = Math.floorDiv(v, q)
        return listOf(n.className.orEmpty(), n.viewId.orEmpty(), qz(n.bounds.left), qz(n.bounds.top), qz(n.bounds.right), qz(n.bounds.bottom))
            .joinToString("|")
    }
}

/**
 * Salted, non-reversible identity of a media region for the eligibility tracker (memory only; production
 * uses a random per-connection salt held only in memory by CfAccessibilityService, never stored or
 * uploaded). Different packages never share keys.
 */
class RegionKeys(private val salt: () -> String) {
    fun keyFor(packageName: String, region: MediaRegion): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt().toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(packageName.toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(region.identitySeed.toByteArray(Charsets.UTF_8))
        return "mr_" + Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest().copyOf(16))
    }
}
