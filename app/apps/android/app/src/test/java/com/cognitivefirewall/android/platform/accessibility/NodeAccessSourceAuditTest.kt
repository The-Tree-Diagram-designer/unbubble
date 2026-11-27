package com.cognitivefirewall.android.platform.accessibility

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Static audit of the main sources: node-content APIs may appear ONLY in AccessibilityNodeAccess.kt
 * (reachable only through NodeReadGuard), getSource() nowhere, and no logging, analytics or provider
 * keys anywhere. Text search, so it is conservative; a hit means "look at this", not "always a bug".
 */
/** The only place a FileOutputStream may appear: copying bundled model files to app-private storage. */
private const val MODEL_COPY_DIR = "com/cognitivefirewall/android/platform/models/"

class NodeAccessSourceAuditTest {
    private val mainRoot: File = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
        .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")

    private val sources: Map<String, String> = mainRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .associate { it.relativeTo(mainRoot).invariantSeparatorsPath to it.readText() }

    private fun hits(pattern: Regex, allowed: Set<String> = emptySet()): List<String> =
        sources.filterKeys { path -> allowed.none { path.endsWith(it) } }
            .flatMap { (path, text) ->
                text.lines().mapIndexedNotNull { i, line ->
                    val code = line.trimStart()
                    val comment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
                    if (!comment && pattern.containsMatchIn(line)) "$path:${i + 1}: ${line.trim()}" else null
                }
            }

    @Test
    fun sourcesWereFound() {
        assertTrue(sources.keys.any { it.endsWith("platform/accessibility/CfAccessibilityService.kt") })
    }

    @Test
    fun nodeContentRetrievalOnlyInTheGuardedAccessFile() {
        val nodeApis = Regex("""rootInActiveWindow|getRootInActiveWindow|findAccessibilityNodeInfos|\.getChild\(|\.isPassword|\.isEditable""")
        val bad = hits(nodeApis, allowed = setOf("platform/accessibility/AccessibilityNodeAccess.kt"))
        if (bad.isNotEmpty()) fail("node content APIs outside AccessibilityNodeAccess.kt:\n" + bad.joinToString("\n"))
    }

    /**
     * The on-screen rule (ScreenTextWalk.kt) is pure — no imports, no Android types — so the testbed's
     * E7 probe compiles the same file; it touches nodes only through the ScreenNodes adapter, whose only production
     * implementation is in AccessibilityNodeAccess.kt and is used only by the guarded extractors there.
     */
    @Test
    fun theOnScreenRuleIsPureAndItsAdapterLivesOnlyInTheGuardedAccessFile() {
        val walk = sources.entries.single { it.key.endsWith("platform/accessibility/ScreenTextWalk.kt") }.value
        val code = walk.lines().filter {
            val t = it.trimStart()
            !t.startsWith("*") && !t.startsWith("//") && !t.startsWith("/*") && !t.startsWith("package ")
        }
        assertTrue("ScreenTextWalk.kt has no imports", code.none { it.startsWith("import ") })
        for (forbidden in listOf("android.", "AccessibilityNodeInfo", "contentDescription", "Log.", "println")) {
            assertTrue("ScreenTextWalk.kt must not use $forbidden", code.none { it.contains(forbidden) })
        }
        val adapters = hits(Regex("""(object|class)\s+\w+.*:\s*ScreenNodes<"""))
        assertTrue("one production ScreenNodes adapter, in AccessibilityNodeAccess.kt: $adapters", adapters.size == 1 && adapters.single().contains("platform/accessibility/AccessibilityNodeAccess.kt:"))
        val uses = hits(Regex("""AndroidScreenNodes"""), allowed = setOf("platform/accessibility/AccessibilityNodeAccess.kt"))
        if (uses.isNotEmpty()) fail("AndroidScreenNodes used outside AccessibilityNodeAccess.kt:\n" + uses.joinToString("\n"))
    }

    @Test
    fun eventSourceAndEventTextAreNeverRead() {
        val bad = hits(Regex("""\.getSource\(|event\.source|\.source\?\.|event\.text|event\.getText|event\.contentDescription|beforeText"""), allowed = setOf(UI_SEMANTICS_FILE))
            .filterNot { it.contains("observation.source") || it.contains("ContentSource") }
        if (bad.isNotEmpty()) fail("AccessibilityEvent.getSource()/text must never be read:\n" + bad.joinToString("\n"))
        // Playback controls are node descriptions, read inside the same guarded node-access file.
        val descriptions = hits(Regex("contentDescription"), allowed = setOf(UI_SEMANTICS_FILE, "platform/accessibility/AccessibilityNodeAccess.kt"))
        if (descriptions.isNotEmpty()) fail("unguarded node descriptions:\n" + descriptions.joinToString("\n"))
    }

    /**
     * Compose's `semantics { contentDescription = … }` WRITES a label for our own UI (TalkBack); it is
     * allowed in exactly one file, which must not touch any platform accessibility (node/event/service) API.
     */
    @Test
    fun onlyTheUiSemanticsHelperWritesContentDescriptions() {
        val code = sources.entries.single { it.key.endsWith(UI_SEMANTICS_FILE) }.value.lines().filter {
            val t = it.trimStart()
            !t.startsWith("*") && !t.startsWith("//") && !t.startsWith("/*")
        }
        for (forbidden in listOf("android.view.accessibility", "android.accessibilityservice", "AccessibilityNodeInfo", "AccessibilityEvent")) {
            assertTrue("$UI_SEMANTICS_FILE must not use $forbidden", code.none { it.contains(forbidden) })
        }
        val uses = code.filter { it.contains("contentDescription") }
        assertTrue(
            "the helper only imports and assigns Compose semantics",
            uses.all { it.trim() == "import androidx.compose.ui.semantics.contentDescription" || it.contains("contentDescription = ") },
        )
    }

    private companion object {
        const val UI_SEMANTICS_FILE = "ui/components/Semantics.kt"
    }

    @Test
    fun windowSamplerReadsOnlyThePackageOfTheRoot() {
        val sampler = sources.entries.single { it.key.endsWith("platform/accessibility/WindowSampler.kt") }.value
        for (forbidden in listOf(".text", "contentDescription", "getChild", "rootInActiveWindow", "getSource", "hintText", "stateDescription")) {
            assertTrue("WindowSampler must not use $forbidden", !sampler.contains(forbidden))
        }
        // Review fix: the prefetching root getter (getRoot() / Kotlin `.root`) is never used; only the
        // no-prefetch getRoot(0), and only behind RootFetchPolicy (API 33+).
        assertTrue("no prefetching getRoot()", !Regex("""getRoot\(\s*\)|\.root\b""").containsMatchIn(sampler))
        assertTrue(sampler.contains("getRoot(0)"))
        assertTrue(sampler.contains("RootFetchPolicy.mayFetchRoot("))
    }

    /** Review fix: the service samples windows only when ForegroundMetadataPolicy allows it. */
    @Test
    fun theServiceGatesWindowSamplingBeforeAnyWindowRead() {
        val service = sources.entries.single { it.key.endsWith("platform/accessibility/CfAccessibilityService.kt") }.value
        for ((start, end) in listOf(
            "private fun sampleForeground(" to "private fun cancelForegroundRetry(",
            "private fun onTick(" to "private fun updateTicker(",
            // Event-driven reads run on the reader thread and re-check the policy there.
            "private fun readOnReaderThread(" to "private fun onReadDone(",
        )) {
            val body = service.substringAfter(start).substringBefore(end)
            val policyAt = body.indexOf("ForegroundMetadataPolicy.shouldSample(")
            val sampleAt = body.indexOf(".sample(")
            assertTrue("$start: policy check present", policyAt >= 0)
            assertTrue("$start: policy check precedes the window read", sampleAt > policyAt)
            assertTrue("$start: no other window read", !body.contains(".observe("))
        }
        val retry = service.substringAfter("private val foregroundRetryTimer = Runnable {").substringBefore("\n    }")
        assertTrue("retry uses the same gated metadata path", retry.contains("sampleForeground(null, null)"))
        assertTrue("retry needs a live session even with wake apps configured", retry.indexOf("if (readingReady())") < retry.indexOf("sampleForeground("))
        val reset = service.substringAfter("private fun resetCapture(").substringBefore("private fun activeWindow(")
        assertTrue("closing gates cancels retries", reset.contains("cancelForegroundRetry()"))
        val disconnect = service.substringAfter("private fun disconnect(").substringBefore("private companion object")
        assertTrue("disconnect cancels retries", disconnect.contains("cancelForegroundRetry()"))
    }

    /**
     * Content / scroll events only (re)schedule the cadence from the OS-provided event
     * package; they never sample windows or read nodes, and no structure read ever runs on the main-thread timer.
     */
    @Test
    fun contentEventsOnlyScheduleAndReadsLeaveTheMainThread() {
        val service = sources.entries.single { it.key.endsWith("platform/accessibility/CfAccessibilityService.kt") }.value
        val onContent = service.substringAfter("private fun onContentEvent(").substringBefore("private fun scheduleRead(")
        for (forbidden in listOf(".sample(", ".observe(", "windows", "onSample(", "readStructure", "getSource")) {
            assertTrue("onContentEvent must not use $forbidden", !onContent.contains(forbidden))
        }
        val timer = service.substringAfter("private fun onReadTimer(").substringBefore("private fun readOnReaderThread(")
        assertTrue("the timer hands the read to the reader thread", timer.contains("r.post { readOnReaderThread("))
        assertTrue("no window or node read on the main-thread timer", !timer.contains(".sample(") && !timer.contains("onSample("))
        val event = service.substringAfter("override fun onAccessibilityEvent(").substringBefore("private fun onTick(")
        assertTrue("the event handler never reads structure itself", !event.contains("onSample("))
    }

    @Test
    fun noLoggingAnalyticsOrProviderKeys() {
        val bad = hits(Regex("""android\.util\.Log|\bLog\.[dviwe]\(|println\(|printStackTrace|HttpLoggingInterceptor|firebase|crashlytics|TYPESAFE_API_KEY|api\.typesafe\.ai"""))
        if (bad.isNotEmpty()) fail("logging/analytics/provider references in main sources:\n" + bad.joinToString("\n"))
    }

    /**
     * What this guards: nothing read from the screen (frames, screenshots, node text) is ever written to disk, with
     * one explicit, narrow exception. platform/models/ may open a FileOutputStream, because it
     * copies the bundled model files from the APK's assets into app-private storage (model bytes, never screen content);
     * and so that the exception cannot become a way round the rule, no file there may name a screen-content type or the
     * read path. Every other write API stays banned everywhere, platform/models/ included.
     */
    @Test
    fun nothingWritesFramesToDisk() {
        val bad = hits(Regex("""\.compress\(|openFileOutput|MediaStore|getExternalFilesDir|cacheDir"""))
        if (bad.isNotEmpty()) fail("disk writes in main sources:\n" + bad.joinToString("\n"))
        val streams = hits(Regex("""FileOutputStream""")).filterNot { it.startsWith(MODEL_COPY_DIR) }
        if (streams.isNotEmpty()) fail("FileOutputStream outside the model copy ($MODEL_COPY_DIR):\n" + streams.joinToString("\n"))
        // The model copy uses FileOutputStream; the other file-writing APIs are banned everywhere (FileChannel & co.), and the
        // Kotlin writeText / writeBytes / appendText helpers only in the model copy (its marker file).
        val nio = hits(Regex("""\bFileChannel\b|RandomAccessFile|Files\.(write|newOutputStream|newBufferedWriter)"""))
        if (nio.isNotEmpty()) fail("other file-writing APIs in main sources:\n" + nio.joinToString("\n"))
        val kt = hits(Regex("""\.(writeText|writeBytes|appendText|appendBytes)\(""")).filterNot { it.startsWith(MODEL_COPY_DIR) }
        if (kt.isNotEmpty()) fail("Kotlin file writes outside the model copy ($MODEL_COPY_DIR):\n" + kt.joinToString("\n"))
        val screen = Regex("""Bitmap|FrameHandle|ScreenRead|RedactedRead|TextRead|AccessibilityNodeInfo|ReadingUnit|ReminderPostUi|\.accessibility\.|\.core\.reading\.|\.core\.pipeline\.""")
        val leaks = sources.filterKeys { it.startsWith(MODEL_COPY_DIR) }.flatMap { (path, text) ->
            text.lines().mapIndexedNotNull { i, line -> if (screen.containsMatchIn(line)) "$path:${i + 1}: ${line.trim()}" else null }
        }
        if (leaks.isNotEmpty()) fail("the model-copy exception must not touch screen content:\n" + leaks.joinToString("\n"))
    }

}
