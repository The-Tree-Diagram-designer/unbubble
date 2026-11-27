package com.cognitivefirewall.android.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static checks on the UI layer (text search, conservative): Start is reachable from exactly one
 * ViewModel path, no submitted content is put in saved instance state, and only the two Activities
 * exist as UI entry points.
 */
class UiSourceAuditTest {
    private val mainRoot: File = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
        .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")

    private val sources: Map<String, List<String>> = mainRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .associate { f ->
            f.relativeTo(mainRoot).invariantSeparatorsPath to f.readLines().filterNot {
                val t = it.trimStart()
                t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")
            }
        }

    private fun filesUsing(needle: String): Set<String> = sources.filterValues { lines -> lines.any { it.contains(needle) } }.keys.map { it.substringAfterLast("android/") }.toSet()

    @Test
    fun startFromUserTapHasASingleUiCaller() {
        assertEquals(
            setOf("app/ProtectionController.kt", "ui/model/UiPorts.kt", "ui/home/HomeViewModel.kt"),
            filesUsing("startFromUserTap("),
        )
        val home = sources.entries.single { it.key.endsWith("ui/home/HomeViewModel.kt") }.value
        assertEquals("one call site: HomeViewModel.start()", 1, home.count { it.contains("protection.startFromUserTap(") })
        // The Quick Settings tile only opens the app (no controller, no consent, no start).
        val tile = sources.entries.single { it.key.endsWith("platform/tile/RecordingTileService.kt") }.value.joinToString("\n")
        for (forbidden in listOf("controller", "ConsentUi", "createScreenCaptureIntent", "startFromUserTap", "ProtectionEvent", "graph")) {
            assertTrue("RecordingTileService must not use $forbidden", !tile.contains(forbidden))
        }
        // Nothing in the UI layer dispatches a START_SESSION_REQUESTED event directly.
        assertTrue(filesUsing("StartSessionRequested(").none { it.startsWith("ui/") || it == "MainActivity.kt" || it == "ShareAnalyzeActivity.kt" })
    }

    @Test
    fun onlyNavigationStateIsSaveable() {
        // rememberSaveable writes to the saved-instance-state Bundle; submitted text or tokens must never go there.
        assertEquals(setOf("ui/settings/SettingsScreen.kt"), filesUsing("rememberSaveable"))
        val settings = sources.entries.single { it.key.endsWith("ui/settings/SettingsScreen.kt") }.value
        assertTrue(settings.filter { it.contains("rememberSaveable {") }.all { it.contains("SettingsPage.MAIN.name") })
        assertTrue(filesUsing("SavedStateHandle").isEmpty())
    }

    /** Review fix (tapjacking): every UI whose tap records consent ignores touches through overlays. */
    @Test
    fun consentUiRejectsObscuredTouches() {
        fun file(suffix: String) = sources.entries.single { it.key.endsWith(suffix) }.value.joinToString("\n")
        val disclosure = file("ui/onboarding/OnboardingScreens.kt").substringAfter("fun GlobalDisclosureScreen(").substringBefore("\n@Composable")
        assertTrue("Global disclosure", disclosure.contains("RejectObscuredTouches()"))
        val preConsent = file("ui/home/HomeScreen.kt").substringAfter("private fun PreConsentDialog(")
        assertTrue("pre-session disclosure", preConsent.contains("RejectObscuredTouches()"))
        assertTrue("pre-session consent is affirmative", preConsent.contains("R.string.action_agree_continue"))
        val sensitive = file("ui/settings/SettingsScreen.kt").substringAfter("is SettingsDialog.ConfirmSensitiveAllow ->").substringBefore("SettingsDialog.ConfirmDeleteHistory")
        assertTrue("Allow Anyway", sensitive.contains("consent = true"))
        val guide = file("ui/settings/PermissionGuides.kt").substringAfter("PermissionGuide.ACCESSIBILITY ->").substringBefore("PermissionGuide.USAGE_ACCESS ->")
        assertTrue("accessibility guide", guide.contains("RejectObscuredTouches()"))
        // v2.5 onboarding: the accessibility step (its button is the consent) and the overlay-label Agree.
        val onboarding = file("ui/onboarding/OnboardingScreens.kt")
        val a11yStep = onboarding.substringAfter("private fun AccessibilityStepScreen(").substringBefore("\n@Composable")
        assertTrue("onboarding accessibility step", a11yStep.contains("RejectObscuredTouches()") && a11yStep.contains("R.string.guide_a11y_open"))
        val nudges = onboarding.substringAfter("private fun NudgeChoiceScreen(").substringBefore("private fun AccessibilityStepScreen(")
        // Overlay labels are not in v1, so the nudge step has no overlay switch or consent dialog at all.
        assertTrue("no overlay entry", !nudges.contains("settings_overlay_labels") && !nudges.contains("showOverlayConsent"))
        // The app picker's private-conversation confirmation.
        val picker = file("ui/apps/AppPickerScreen.kt").substringAfter("state.pendingWarn?.let").substringBefore("\n}")
        assertTrue("messenger confirmation", picker.contains("consent = true"))
    }

    /** The picker grants ONLY inside AppPickerViewModel.confirm(); no other UI file applies grant actions. */
    @Test
    fun theAppPickerGrantsOnlyOnConfirm() {
        val vm = sources.entries.single { it.key.endsWith("ui/apps/AppPickerViewModel.kt") }.value.joinToString("\n")
        val beforeConfirm = vm.substringBefore("fun confirm(): Boolean")
        assertTrue("no grant action before confirm()", !beforeConfirm.contains("applyAction("))
        assertTrue(vm.substringAfter("fun confirm(): Boolean").contains("grantStore.applyAction("))
        val granting = filesUsing("applyAction(").filter { it.startsWith("ui/") }.toSet()
        assertEquals(setOf("ui/apps/AppPickerViewModel.kt", "ui/settings/SettingsViewModel.kt"), granting)
        // The installed-apps source uses the <queries> LAUNCHER intent, never a package-wide query.
        val installed = sources.entries.single { it.key.endsWith("platform/apps/AndroidInstalledApps.kt") }.value.joinToString("\n")
        assertTrue(installed.contains("Intent.CATEGORY_LAUNCHER") && installed.contains("queryIntentActivities"))
        assertTrue(!installed.contains("getInstalledPackages") && !installed.contains("getInstalledApplications"))
    }

    /** Review fix: Start never begins a session by itself; only the disclosure's affirmative tap does. */
    @Test
    fun startTapOnlyOpensTheDisclosure() {
        val home = sources.entries.single { it.key.endsWith("ui/home/HomeViewModel.kt") }.value.joinToString("\n")
        val onStart = home.substringAfter("fun onStartTapped()").substringBefore("fun onPreConsentContinue()")
        // Covers onStartTapped AND openRecordingStartFromTile (the Quick Settings path): neither starts anything.
        assertTrue(onStart.contains("fun openRecordingStartFromTile()"))
        assertTrue(!Regex("""\bstart\(""").containsMatchIn(onStart) && !onStart.contains("startFromUserTap"))
        assertTrue(home.substringAfter("fun onPreConsentContinue()").substringBefore("fun onPreConsentCancel()").contains("start(d.method())"))
    }

    /** The one re-consent notification and Home's blocker both lead to the current disclosure. */
    @Test
    fun theReconsentPromptOpensTheDisclosureReview() {
        fun file(suffix: String) = sources.entries.single { it.key.endsWith(suffix) }.value.joinToString("\n")
        val notif = file("platform/notifications/ProtectionNotifications.kt").substringAfter("override fun showReconsentPrompt()").substringBefore("override fun cancelReconsentPrompt()")
        assertTrue(notif.contains("openApp(REQUEST_RECONSENT, MainActivity.OPEN_REVIEW_DISCLOSURE, null)"))
        val main = file("MainActivity.kt")
        assertTrue(main.substringAfter("private fun handleIntent(").contains("OPEN_REVIEW_DISCLOSURE -> openDisclosureReview()"))
        assertTrue(main.contains("onReviewDisclosure = ::openDisclosureReview"))
        val review = main.substringAfter("private fun openDisclosureReview()").substringBefore("private fun refreshPlatformState()")
        assertTrue(review.contains("settingsVm.requestReviewDisclosure()"))
        for (forbidden in listOf("start", "Start", "ConsentUi", "DisclosureAccepted")) assertTrue("review must only SHOW the disclosure: $forbidden", !review.contains(forbidden))
        val home = file("ui/home/HomeScreen.kt").substringAfter("private fun Controls(")
        assertTrue(home.contains("StartBlocker.DISCLOSURE_REQUIRED") && home.contains("actions.onReviewDisclosure"))
    }

    @Test
    fun theShareTargetNeverTouchesConsent() {
        val share = sources.entries.single { it.key.endsWith("ShareAnalyzeActivity.kt") }.value.joinToString("\n")
        for (forbidden in listOf("ConsentUi", "createScreenCaptureIntent", "startFromUserTap", "controller.", "ProtectionEvent")) {
            assertTrue("ShareAnalyzeActivity must not use $forbidden", !share.contains(forbidden))
        }
    }
}
