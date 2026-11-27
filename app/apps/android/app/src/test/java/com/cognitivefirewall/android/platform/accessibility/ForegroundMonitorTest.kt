package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.app.RecordingPipeline
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeSource
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.buildPromptText
import com.cognitivefirewall.android.core.gating.sanitizeAppLabel
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.platform.wake.WakeRateLimiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundMonitorTest {
    private var snapshot: ProtectionSnapshot = globalInactive()
    private val dispatched = mutableListOf<ProtectionEvent>()
    private val shownPrompts = mutableListOf<String>()
    private var mono = 10_000L
    private val pipeline = RecordingPipeline()

    private val grantSource = object : GrantSource {
        var map: GrantMap = allowed(SOCIAL)
        val history = mutableListOf<PromptRecord>()
        override val isLoaded: Boolean = true

        override fun grants(): GrantMap = map

        override fun promptHistory(): List<PromptRecord> = history

        override fun recordPromptShown(appId: String, now: String) {
            history += PromptRecord(appId, now)
        }
    }

    private val monitor = ForegroundMonitor(
        snapshot = { snapshot },
        gates = { protectionGates(snapshot) },
        dispatch = { dispatched += it },
        grants = grantSource,
        wakeApps = { setOf(NEWS) },
        prompts = { appId, _, _ ->
            shownPrompts += appId
            true
        },
        pipeline = pipeline,
        config = { DEFAULT_SELECTIVE_APPS_CONFIG },
        wallNowMs = { NOW_MS },
        monoNowMs = { mono },
        wakeLimiter = WakeRateLimiter(perAppIntervalMs = 30_000, globalIntervalMs = 5_000),
    )

    private fun observe(vararg windows: WindowSample, eventPackage: String? = null) =
        monitor.onObservation(ForegroundObservationBuilder.build(eventPackage, windows.toList(), NOW_ISO))

    @Test
    fun privateModeIgnoresEverything() {
        snapshot = privateMode()
        val out = observe(app(NEWS))
        assertEquals(null, out.decision)
        assertTrue(dispatched.isEmpty())
        assertTrue(shownPrompts.isEmpty())
        assertTrue(pipeline.submitted.isEmpty())
    }

    @Test
    fun wakeAppInGlobalDispatchesPrepareThrottled() {
        observe(app(NEWS))
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE)), dispatched)
        mono += 1_000
        observe(app(NEWS)) // per-app and global throttle
        assertEquals(1, dispatched.size)
        mono += 31_000
        observe(app(NEWS))
        assertEquals(2, dispatched.size)
        // Not a wake app / unverified / keyboard event: no wake.
        mono += 60_000
        observe(app(SOCIAL))
        observe(app(NEWS), eventPackage = IME)
        assertEquals(2, dispatched.size)
    }

    @Test
    fun recordingModeNeverPromptsOrSubmitsAccessibilityContent() {
        snapshot = recordingActive()
        val out = observe(app(SOCIAL))
        assertEquals(null, out.decision)
        assertTrue(shownPrompts.isEmpty())
        assertTrue(pipeline.submitted.isEmpty())
    }

    /** v2.5 All apps except sensitive: ordinary apps are scanned without a prompt; sensitive / denied ones never. */
    @Test
    fun allAppsScopeScansOrdinaryAppsWithoutPromptsAndNeverSensitiveOnes() {
        snapshot = allAppsActive()
        val ordinary = observe(app("com.example.video"))
        assertEquals(ForegroundAction.SCAN, ordinary.decision?.action)
        assertTrue("no prompts in this scope", shownPrompts.isEmpty())
        val bank = observe(app(BANK))
        assertEquals(ForegroundAction.BLOCK, bank.decision?.action)
        val keyboard = observe(app("com.example.video"), window(WindowType.INPUT_METHOD))
        assertEquals(ForegroundAction.BLOCK, keyboard.decision?.action)
        assertTrue("the monitor never submits content (ReadingCompanion does)", pipeline.submitted.isEmpty())
    }

    @Test
    fun unknownAppPromptsOnlyWhileAnalysisIsAllowed() {
        snapshot = reduceAll(globalInactive(), ProtectionEvent.SelectiveAppsSet(true))
        assertEquals(ForegroundAction.PROMPT, observe(app("com.example.video")).decision?.action)
        assertTrue("no live session: no prompt", shownPrompts.isEmpty())

        snapshot = selectiveActive()
        val out = observe(app("com.example.video"))
        assertTrue(out.promptShown)
        assertEquals(listOf("com.example.video"), shownPrompts)
        assertEquals(1, grantSource.history.size)
        assertTrue(pipeline.submitted.isEmpty())
    }

    /**
     * Review fix 2: the presenter gets the app's sanitized label (the one decision.promptText was built with), not a
     * prebuilt PromptText, so the notification builds its title and buttons at post time in the app's language, from the
     * same resources as its body (ProtectionNotifications.showAppPrompt; a locale captured at service connect went stale).
     */
    @Test
    fun thePromptGetsTheSanitizedAppLabel() {
        snapshot = selectiveActive()
        val labels = mutableListOf<Pair<String, String>>()
        val m = ForegroundMonitor(
            snapshot = { snapshot },
            gates = { protectionGates(snapshot) },
            dispatch = {},
            grants = grantSource,
            wakeApps = { emptySet() },
            prompts = { appId, appLabel, _ ->
                labels += appId to appLabel
                true
            },
            pipeline = pipeline,
            config = { DEFAULT_SELECTIVE_APPS_CONFIG },
            wallNowMs = { NOW_MS },
            monoNowMs = { mono },
        )
        val raw = "  Video​\nApp  "
        val out = m.onObservation(ForegroundObservationBuilder.build(null, listOf(app("com.example.video")), NOW_ISO, appLabel = { raw }))
        assertTrue(out.promptShown)
        assertEquals(listOf("com.example.video" to "Video App"), labels)
        assertEquals(sanitizeAppLabel(raw, "com.example.video"), labels.single().second)
        // decision.promptText (the cross-platform contract) is unchanged and names the same label.
        assertEquals(buildPromptText(DEFAULT_SELECTIVE_APPS_CONFIG.locale, "Video App"), out.decision?.promptText)
        // No OS label: the package name, sanitizeAppLabel's fallback.
        m.onObservation(ForegroundObservationBuilder.build(null, listOf(app("com.example.reader")), NOW_ISO))
        assertEquals("com.example.reader" to "com.example.reader", labels.last())
    }

    @Test
    fun allowedAppIsAScanDecisionButTheMonitorSubmitsNothing() {
        snapshot = selectiveActive()
        val out = observe(app(SOCIAL))
        assertEquals(ForegroundAction.SCAN, out.decision?.action)
        assertTrue(pipeline.submitted.isEmpty())
    }

    @Test
    fun sensitiveOrBlockedWindowsAreNeitherPromptedNorSubmitted() {
        snapshot = selectiveActive()
        observe(app(BANK))
        observe(app(SOCIAL), window(WindowType.INPUT_METHOD))
        assertTrue(shownPrompts.isEmpty())
        assertTrue(pipeline.submitted.isEmpty())
    }

    @Test
    fun leavingAScannableAppInvalidatesPendingWork() {
        snapshot = selectiveActive()
        observe(app(SOCIAL))
        assertEquals(0, pipeline.foregroundChanges)
        observe(app(BANK))
        assertEquals(1, pipeline.foregroundChanges)
        assertFalse(pipeline.submitted.size > 1)
    }
}
