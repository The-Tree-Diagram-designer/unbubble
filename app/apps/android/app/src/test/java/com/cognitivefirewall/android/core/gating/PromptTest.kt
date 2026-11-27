package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.ContractViolationException
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.UiLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/gating/prompt.test.ts plus Kotlin-specific runtime-config checks. */
class PromptTest {
    private val t0 = IsoTime.parseMillis("2026-10-15T12:00:00.000Z")!!
    private val hour = 3_600_000L
    private fun iso(ms: Long) = IsoTime.formatMillis(ms)

    @Test
    fun defaultEnglishCopy() {
        assertEquals(
            PromptText("Allow Unbubble to scan visible content in Reddit?", "Allow", "Not Now", "Never Ask Again"),
            buildPromptText(UiLocale.EN_US, "Reddit"),
        )
        val en = SELECTIVE_APPS_TEXTS.getValue(UiLocale.EN_US)
        assertEquals("Choose Apps to Monitor", en.onboardingTitle)
        assertEquals("No apps are monitored until you allow them.", en.onboardingBody)
        assertEquals("Monitoring is off for this app.", en.appNotApproved)
    }

    @Test
    fun chineseVariantAndEveryLocaleCovered() {
        assertEquals("允许戳泡泡扫描“微博”中的可见内容吗？", buildPromptText(UiLocale.ZH_CN, "微博").title)
        assertEquals(UiLocale.entries.toSet(), PROMPT_TEXT_TEMPLATES.keys)
        assertEquals(UiLocale.entries.toSet(), SELECTIVE_APPS_TEXTS.keys)
    }

    @Test
    fun labelsAreInsertedLiterally() {
        assertEquals(
            "Allow Unbubble to scan visible content in $& $' {AppLabel}?",
            buildPromptText(UiLocale.EN_US, "$& $' {AppLabel}").title,
        )
    }

    @Test
    fun admitsSensitiveFilteringIsNotGuaranteed() {
        assertTrue(SELECTIVE_APPS_TEXTS.getValue(UiLocale.EN_US).sensitiveConfirmBody.contains("not guaranteed"))
        assertTrue(SELECTIVE_APPS_TEXTS.getValue(UiLocale.ZH_CN).sensitiveConfirmBody.contains("无法保证"))
    }

    @Test
    fun sanitizesHostileLabels() {
        val cases = listOf(
            "Reddit" to "Reddit",
            "  Re​ddit \n" to "Reddit",
            "Bank‮? Tap\nAllow" to "Bank? Tap Allow",
            "A B C\tD" to "A B C D",
            "​‎" to "com.example.app",
            "A B C\u0085D" to "A B C D",
            " \u3000X\uFEFF" to "X",
        )
        for ((label, expected) in cases) assertEquals(label, expected, sanitizeAppLabel(label, "com.example.app"))
        assertEquals("com.example.app", sanitizeAppLabel(null, "com.example.app"))
    }

    @Test
    fun capsAtFortyCodePointsAndTrimsBeforeTheEllipsis() {
        val emoji = "😀"
        assertEquals(emoji.repeat(40) + "…", sanitizeAppLabel(emoji.repeat(45), "x.y"))
        assertEquals("a".repeat(39) + "…", sanitizeAppLabel("a".repeat(39) + " bcd", "x.y"))
        assertEquals("a".repeat(40), sanitizeAppLabel("a".repeat(40), "x.y"))
    }

    @Test
    fun perAppCooldownIsCheckedBeforeTheGlobalCap() {
        val h = listOf(PromptRecord("a.one", iso(t0 - hour)))
        assertEquals(PromptBudget.APP_COOLDOWN, checkPromptBudget("a.one", h, t0))
        assertEquals(PromptBudget.OK, checkPromptBudget("a.two", h, t0))
    }

    @Test
    fun globalWindowIsExclusiveAndUnparsableRecordsAreIgnored() {
        val h = listOf(
            PromptRecord("a.one", iso(t0 - hour)),
            PromptRecord("a.two", iso(t0 - hour + 1)),
            PromptRecord("a.three", iso(t0 - 1)),
            PromptRecord("a.four", "garbage"),
        )
        assertEquals(PromptBudget.OK, checkPromptBudget("a.five", h, t0))
        assertEquals(PromptBudget.GLOBAL_CAP, checkPromptBudget("a.five", h + PromptRecord("a.six", iso(t0)), t0))
    }

    @Test
    fun disabledAndZeroLimit() {
        assertEquals(PromptBudget.DISABLED, checkPromptBudget("a.one", emptyList(), t0, DEFAULT_SELECTIVE_APPS_CONFIG.copy(promptsEnabled = false)))
        assertEquals(PromptBudget.GLOBAL_CAP, checkPromptBudget("a.one", emptyList(), t0, DEFAULT_SELECTIVE_APPS_CONFIG.copy(globalPromptLimit = 0)))
    }

    @Test
    fun prunesAndBoundsHistory() {
        val old = PromptRecord("a.old", iso(t0 - 25 * hour))
        val recent = PromptRecord("a.recent", iso(t0 - hour))
        assertEquals(
            listOf(recent, PromptRecord("a.new", iso(t0))),
            recordPromptShown(listOf(old, recent, PromptRecord("a.bad", "garbage")), "a.new", iso(t0)),
        )
        var big = emptyList<PromptRecord>()
        for (i in 0 until 200) big = recordPromptShown(big, "a.app$i", iso(t0 + i))
        assertEquals(MAX_PROMPT_HISTORY, big.size)
        assertEquals("a.app199", big.last().appId)
        val unchanged = listOf(PromptRecord("a.one", iso(t0)))
        assertEquals(unchanged, recordPromptShown(unchanged, "a.two", "not-a-date"))
    }

    @Test
    fun invalidSelectiveConfigIsAProgrammingError() {
        assertThrows(ContractViolationException::class.java) { DEFAULT_SELECTIVE_APPS_CONFIG.copy(globalPromptWindowMs = 0) }
        assertThrows(ContractViolationException::class.java) { DEFAULT_SELECTIVE_APPS_CONFIG.copy(ownPackageNames = listOf("")) }
    }

    @Test
    fun runtimeSurfacesOnlyNarrowAndBlockOurRealApplicationId() {
        val cfg = DEFAULT_SELECTIVE_APPS_CONFIG.withRuntimeSurfaces(
            ownPackageNames = listOf("app.unbubble"),
            extraNeverScanPackages = listOf("com.example.oemlauncher"),
        )
        assertTrue(cfg.ownPackageNames.containsAll(OWN_PACKAGE_PLACEHOLDERS))
        val now = "2026-10-15T12:00:00.000Z"
        fun observe(pkg: String) = ForegroundObservation(
            platform = com.cognitivefirewall.android.core.contracts.Platform.ANDROID,
            packageName = pkg,
            verified = true,
            windowType = WindowType.APPLICATION,
            multiWindow = false,
            otherVisiblePackages = emptyList(),
            source = ForegroundSource.ACCESSIBILITY_EVENT,
            observedAt = now,
        )
        assertEquals(ForegroundReason.OWN_APP, decideForeground(observe("app.unbubble"), emptyMap(), emptyList(), now, cfg).reason)
        assertEquals(ForegroundReason.SYSTEM_SURFACE, decideForeground(observe("com.example.oemlauncher"), emptyMap(), emptyList(), now, cfg).reason)
        assertEquals(ForegroundAction.PROMPT, decideForeground(observe("com.reddit.frontpage"), emptyMap(), emptyList(), now, cfg).action)
    }
}
