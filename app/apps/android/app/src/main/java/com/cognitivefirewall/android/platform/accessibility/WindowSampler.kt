package com.cognitivefirewall.android.platform.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.platform.capture.IntRect

/**
 * Window METADATA from AccessibilityService.getWindows() (requires canRetrieveWindowContent +
 * flagRetrieveInteractiveWindows).
 *
 * - API 33+: the only node touched is an APPLICATION window's root, fetched with NO prefetching
 *   (`getRoot(0)`), and only to read its package name: AccessibilityWindowInfo has no package accessor.
 * - Below API 33: no node is fetched at all ([RootFetchPolicy]: the parameterless root getter prefetches
 *   descendants). The package of an application window is known only if a window-state event from that
 *   window id told us ([WindowPackageMemory]); otherwise it is unknown → unverified → fail closed.
 *
 * No text, description or child node is ever read here (NodeAccessSourceAuditTest).
 * Default display only (getWindows()); other displays are not observed. Device behavior UNVERIFIED.
 */
internal class WindowSampler(
    private val service: AccessibilityService,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    /** Bounds of our own overlay chip while shown: that accessibility-overlay window is not a covering window. */
    private val ownOverlay: () -> IntRect? = { null },
) {
    private val labels = object : LinkedHashMap<String, String?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?): Boolean = size > 64
    }
    private val memory = WindowPackageMemory()

    /**
     * [eventPackage]/[eventWindowId] come from a TYPE_WINDOW_STATE_CHANGED event (null for
     * TYPE_WINDOWS_CHANGED and for the guard's fresh re-observation).
     */
    fun observe(eventPackage: String?, eventWindowId: Int?, observedAt: String): ForegroundObservation =
        sample(eventPackage, eventWindowId, observedAt, withOwners = false).observation

    /**
     * One getWindows() pass: the observation plus the per-window samples (bounds; with [withOwners] also the
     * owner package of non-application windows, API 33+ only, for the live-caption experiment).
     */
    fun sample(eventPackage: String?, eventWindowId: Int?, observedAt: String, withOwners: Boolean): WindowsSample {
        val windows: List<AccessibilityWindowInfo> = try {
            service.windows.orEmpty()
        } catch (_: RuntimeException) {
            emptyList()
        }
        val fetchRoots = RootFetchPolicy.mayFetchRoot(sdkInt)
        if (!fetchRoots) {
            val appIds = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { it.id }.toSet()
            memory.update(appIds, eventWindowId, eventPackage)
        }
        val (dw, dh) = displaySize()
        val density = service.resources.displayMetrics.density
        val bounds = Rect()
        val samples = windows.map { w ->
            val type = mapWindowType(w.type)
            w.getBoundsInScreen(bounds)
            val systemBar = SystemBarHeuristic.isSystemBar(type, bounds.left, bounds.top, bounds.right, bounds.bottom, dw, dh, density)
            WindowSample(
                type = type,
                active = w.isActive,
                focused = w.isFocused,
                pictureInPicture = w.isInPictureInPictureMode,
                packageName = when {
                    type != WindowType.APPLICATION -> null
                    fetchRoots -> rootPackageNoPrefetch(w)
                    else -> memory.packageOf(w.id)
                },
                systemBar = systemBar,
                windowId = w.id,
                bounds = IntRect(bounds.left, bounds.top, bounds.right, bounds.bottom),
                // Caption experiment only: which package owns this overlay (package name, never content).
                ownerPackage = if (withOwners && fetchRoots && type != WindowType.APPLICATION && type != WindowType.INPUT_METHOD && !systemBar) {
                    rootPackageNoPrefetch(w)
                } else {
                    null
                },
            )
        }
        val kept = OwnOverlayFilter.exclude(samples, ownOverlay())
        return WindowsSample(ForegroundObservationBuilder.build(eventPackage, kept, observedAt, ::label), kept, IntRect(0, 0, dw, dh))
    }

    /** API 33+ only (guarded by [RootFetchPolicy]): root without prefetching, package name only. */
    private fun rootPackageNoPrefetch(w: AccessibilityWindowInfo): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val root = try {
            w.getRoot(0)
        } catch (_: RuntimeException) {
            null
        } ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            recycleCompat(root)
        }
    }

    private fun displaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = service.getSystemService(WindowManager::class.java)
            val b = wm?.currentWindowMetrics?.bounds
            if (b != null) return b.width() to b.height()
        }
        val dm = service.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    /** OS-provided label for prompt text only; null without package visibility (no QUERY_ALL_PACKAGES). */
    private fun label(pkg: String): String? = synchronized(labels) {
        if (labels.containsKey(pkg)) return labels[pkg]
        val value = try {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        labels[pkg] = value
        value
    }

    /** Forget learned window → package attributions (service disconnect). */
    fun clear() = memory.clear()

    companion object {
        fun mapWindowType(type: Int): WindowType = when (type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> WindowType.APPLICATION
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowType.INPUT_METHOD
            AccessibilityWindowInfo.TYPE_SYSTEM -> WindowType.SYSTEM
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowType.ACCESSIBILITY_OVERLAY
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> WindowType.SPLIT_SCREEN_DIVIDER
            // Magnification overlay (33), window control (36) and anything newer: fail closed.
            else -> WindowType.UNKNOWN
        }
    }
}
