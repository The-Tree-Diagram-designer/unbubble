package com.cognitivefirewall.android.platform.locale

import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.ui.uiLocaleOf
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bug fix: a process Android starts for the accessibility service (or a receiver, an
 * alarm, the tile, the foreground service) has the phone's language until an Activity runs; the notifications, the
 * overlay chip, the tile label and the coordinator's locale must still follow the stored per-app language.
 */
class AppLanguageTest {
    private val policy = AppLanguagePolicy

    @Test
    fun aProcessStartedWithThePhonesLanguageGetsTheAppLanguageFirst() {
        // Phone en-US, app zh-CN, process started by the accessibility binding: configuration [en_US].
        assertEquals(listOf("zh-CN", "en-US"), policy.overrideTags(app = listOf("zh-CN"), current = listOf("en-US"), system = listOf("en-US")))
        // The phone's other languages follow, in order, without repeats (the order Android itself uses).
        assertEquals(
            listOf("zh-CN", "en-GB", "fr-FR"),
            policy.overrideTags(app = listOf("zh-CN"), current = listOf("en-GB", "zh-CN"), system = listOf("en-GB", "zh-CN", "fr-FR")),
        )
        // The other way round: phone zh-CN, app en-US.
        assertEquals(listOf("en-US", "zh-CN"), policy.overrideTags(app = listOf("en-US"), current = listOf("zh-CN"), system = listOf("zh-CN")))
        // Every language of a multi-language choice is kept first.
        assertEquals(listOf("zh-CN", "en-US", "de-DE"), policy.overrideTags(listOf("zh-CN", "en-US"), listOf("de-DE"), listOf("de-DE")))
    }

    @Test
    fun nothingChangesWhenTheProcessAlreadyFollowsTheAppLanguageOrNoneIsSet() {
        // After an Activity ran (or the system re-applied the choice): [zh_CN, en_US].
        assertNull(policy.overrideTags(app = listOf("zh-CN"), current = listOf("zh-CN", "en-US"), system = listOf("en-US")))
        // App language = phone language.
        assertNull(policy.overrideTags(app = listOf("en-US"), current = listOf("en-US"), system = listOf("en-US")))
        // "System default" (no per-app language; also Android 12 and lower, where none exists).
        assertNull(policy.overrideTags(app = emptyList(), current = listOf("en-US"), system = listOf("en-US")))
        assertNull(policy.overrideTags(app = listOf("", " ", "und"), current = listOf("en-US"), system = listOf("en-US")))
    }

    /**
     * Review fix 2: the overlay chip's app name is resolved in the scan coordinator's locale ([resourcesIn]), the language
     * of its label. Each UiLocale maps to the resource language that holds its copy, and back to itself (the round trip
     * the screens and the notifications use, uiLocaleOf).
     */
    @Test
    fun eachTextLocaleHasItsResourceLanguage() {
        assertEquals("en-US", languageTagOf(UiLocale.EN_US))
        assertEquals("zh-CN", languageTagOf(UiLocale.ZH_CN))
        for (l in UiLocale.entries) assertEquals(l, uiLocaleOf(Locale.forLanguageTag(languageTagOf(l))))
        val res = File(root(), "../res").canonicalFile
        assertTrue(File(res, "values/strings.xml").readText().contains("<string name=\"app_name\">Unbubble</string>"))
        assertTrue(File(res, "values-zh-rCN/strings.xml").readText().contains("<string name=\"app_name\">戳泡泡</string>"))
    }

    @Test
    fun tagsAreCompared() {
        // Case and blanks do not matter (BCP 47 tags as LocaleList.toLanguageTags gives them).
        assertNull(policy.overrideTags(app = listOf(" zh-cn"), current = listOf("zh-CN", "en-US"), system = listOf("en-US")))
        assertEquals(listOf("zh-CN", "en-US"), policy.clean(listOf("zh-cn", "zh-CN", "", "und", "EN-us")))
        // A script makes it a different language (zh-Hant-TW is not zh-CN).
        assertEquals(listOf("zh-Hant-TW", "zh-CN"), policy.overrideTags(listOf("zh-Hant-TW"), listOf("zh-CN"), listOf("zh-CN")))
        // The first tag of the result is the language the copy is rendered in (uiLocaleOf, the same as the screens).
        assertEquals(UiLocale.ZH_CN, uiLocaleOf(Locale.forLanguageTag(policy.overrideTags(listOf("zh-CN"), listOf("en-US"), listOf("en-US"))!!.first())))
        assertEquals(UiLocale.EN_US, uiLocaleOf(Locale.forLanguageTag(policy.overrideTags(listOf("en-US"), listOf("zh-CN"), listOf("zh-CN"))!!.first())))
    }

    /**
     * The cache of [AppLanguageContext.refresh] (the decision is pure and tested here; the ContextWrapper itself
     * needs real Configuration / LocaleList objects, which plain JVM tests stub).
     */
    @Test
    fun refreshRebuildsTheResourcesOnlyWhenTheLanguageOrTheConfigurationChanged() {
        val zh = listOf("zh-CN", "en-US")
        // No change: the resources built last time are kept (no new createConfigurationContext per notification).
        assertTrue(policy.reuse(previousTags = zh, tags = zh, sameBaseConfig = true))
        // The per-app language changed while the process lives (zh-CN -> zh-Hant-TW): rebuilt.
        assertFalse(policy.reuse(previousTags = zh, tags = listOf("zh-Hant-TW", "en-US"), sameBaseConfig = true))
        // The phone's languages after it changed (zh-CN, en-US -> zh-CN, fr-FR): rebuilt.
        assertFalse(policy.reuse(previousTags = zh, tags = listOf("zh-CN", "fr-FR"), sameBaseConfig = true))
        // Font scale, dark theme, orientation ... changed (the process configuration is not the copied one): rebuilt.
        assertFalse(policy.reuse(previousTags = zh, tags = zh, sameBaseConfig = false))
        // Switched to "System default", or an Activity made the process follow the app language: the override is dropped
        // (the process's own resources are used).
        assertFalse(policy.reuse(previousTags = zh, tags = null, sameBaseConfig = true))
        // A first override after none was needed: built.
        assertFalse(policy.reuse(previousTags = null, tags = zh, sameBaseConfig = true))
        assertFalse(policy.reuse(previousTags = null, tags = null, sameBaseConfig = true))
        // End to end with the policy: phone en-US, app zh-CN, then "System default".
        val first = policy.overrideTags(listOf("zh-CN"), listOf("en-US"), listOf("en-US"))
        assertTrue(policy.reuse(first, policy.overrideTags(listOf("zh-CN"), listOf("en-US"), listOf("en-US")), sameBaseConfig = true))
        assertFalse(policy.reuse(first, policy.overrideTags(emptyList(), listOf("en-US"), listOf("en-US")), sameBaseConfig = true))
    }

    /** The Android side: every notification text, the overlay chip, the tile label and the coordinator's locale use it. */
    @Test
    fun theNonActivityTextsUseTheAppLanguage() {
        val helper = source("platform/locale/AppLanguage.kt")
        assertTrue(helper.contains("context.getSystemService(LocaleManager::class.java)?.applicationLocales"))
        assertTrue(helper.contains("if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()"))
        assertTrue(helper.contains("override fun getResources(): Resources = state.resources"))
        // The cache decision is the tested pure function, before "no override" falls back to the process's resources.
        val resolve = helper.substringAfter("private fun resolve(previous: State?): State {").substringBefore("\n    }\n")
        val reuse = resolve.indexOf("AppLanguagePolicy.reuse(previous.tags, tags, previous.baseConfig == baseConfig)")
        assertTrue(resolve, reuse >= 0 && reuse < resolve.indexOf("if (tags == null) return State(null, baseConfig, base.resources)"))
        // The one locale override in the app (AppBundleLocaleChanges suppressed there only, with its reason).
        assertEquals(1, Regex("""setLocales?\(""").findAll(helper).count())
        assertEquals(1, Regex("""@SuppressLint\("AppBundleLocaleChanges"\)""").findAll(helper).count())
        val main = File(root(), "com/cognitivefirewall/android").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "AppLanguage.kt" }
        for (f in main) {
            val text = f.readText()
            assertFalse("${f.name} overrides the locale", Regex("""\.setLocales?\(|LocaleList\.setDefault|Locale\.setDefault""").containsMatchIn(text))
            assertFalse("${f.name} suppresses AppBundleLocaleChanges", text.contains("AppBundleLocaleChanges\")"))
        }

        // One snapshot per build: refreshed, then fixed, so a refresh on another thread cannot change the
        // language in the middle of a notification.
        val snapshot = helper.substringAfter("fun snapshot(): Context {").substringBefore("\n    }\n")
        assertTrue(snapshot, snapshot.contains("val s = resolve(state)") && snapshot.contains("override fun getResources(): Resources = frozen"))
        assertFalse(snapshot, snapshot.contains("state.resources"))
        // Review fix 2: with no override the state holds the process's live Resources, which a configuration change
        // updates in place; the snapshot then takes a copy fixed at that configuration.
        assertTrue(snapshot, snapshot.contains("val frozen = if (s.tags == null) frozenResources(s.baseConfig) else s.resources"))
        assertTrue(helper.contains("private fun frozenResources(config: Configuration): Resources = baseContext.createConfigurationContext(Configuration(config)).resources"))

        val notif = source("platform/notifications/ProtectionNotifications.kt")
        val notifClass = notif.substringAfter("class ProtectionNotifications(").substringBefore("private class PostedNudge(")
        assertTrue(notif.contains("private val context = AppLanguageContext(base)"))
        // Every notification (and the channel set) is built from ONE snapshot taken at its start: the entry points that
        // read strings.
        for (
            entry in listOf(
                "fun createChannels() {", "fun buildStatus(model: StatusModel?): Notification {", "private fun postStartCta(title: Int, text: Int) {",
                "override fun showReconsentPrompt() {", "fun showAppPrompt(", "fun showSensitiveConfirmationNeeded(token: String) {",
                "fun showNudge(", "private fun postNudge(", "is PostedAlert -> {", "private fun notifyLockedAlert(",
            )
        ) {
            val body = notif.substringAfter(entry).substringBefore("\n    }\n")
            val snap = body.indexOf("val texts = context.snapshot()")
            assertTrue("$entry takes a snapshot of the language", snap >= 0)
            assertEquals("$entry: one snapshot", 1, Regex("""context\.snapshot\(\)""").findAll(body).count())
            assertTrue("$entry reads a string only after the snapshot", body.indexOf("getString(").let { it < 0 || it > snap })
            for (first in listOf("copyLocale(", "nudgeContent(", "publicVersion(", "NotificationCompat.Builder(", "buildPromptText(")) {
                assertTrue("$entry: $first after the snapshot", body.indexOf(first).let { it < 0 || it > snap })
            }
        }
        // Nothing in the class reads a text from the live context any more; the copy and the question / reasons / prompt
        // language come from the same snapshot.
        for (live in listOf("context.refresh()", "context.getString(", "NotificationCompat.Builder(context,", "ResourceNotificationCopy(context)", "context.resources")) {
            assertFalse("ProtectionNotifications uses $live", notifClass.contains(live))
        }
        assertTrue(notif.contains("private fun copyLocale(texts: Context): UiLocale = uiLocaleOf(texts.resources.configuration.locales[0])"))
        assertEquals(2, Regex("""ResourceNotificationCopy\(texts\)""").findAll(notifClass).count())
        // The "Chosen apps only" prompt: title and buttons built at post time from the same snapshot as the
        // body, from the app's sanitized label, never a PromptText captured at service connect.
        val prompt = notif.substringAfter("fun showAppPrompt(").substringBefore("\n    }\n")
        assertTrue(prompt, prompt.startsWith("appId: String, appLabel: String, sensitiveNow: Boolean, confirmToken: () -> String): Boolean {"))
        assertTrue(prompt, prompt.indexOf("val text = buildPromptText(copyLocale(texts), appLabel)") > prompt.indexOf("val texts = context.snapshot()"))
        assertTrue(prompt, prompt.contains(".setContentText(texts.getString(R.string.prompt_body))") && prompt.contains(".setContentTitle(text.title)"))
        assertFalse(Regex("""\bPromptText\b""").containsMatchIn(notif))
        val monitor = source("platform/accessibility/ForegroundMonitor.kt")
        assertTrue(monitor.contains("fun show(appId: String, appLabel: String, sensitiveNow: Boolean): Boolean"))
        assertTrue(monitor.contains("prompts.show(appId, sanitizeAppLabel(observation.appLabel, appId), sensitiveNow)"))
        assertFalse(monitor, monitor.contains("text: PromptText") || monitor.contains("import com.cognitivefirewall.android.core.gating.PromptText"))

        val graph = source("app/AppGraph.kt")
        // The coordinator's language, fixed at process start, is one property; the chip's app name uses it too.
        assertTrue(graph.contains("val textLocale: UiLocale = uiLocaleOf(appLanguageLocale(app))"))
        assertTrue(graph.contains("config = ScanCoordinatorConfig(locale = textLocale)"))
        assertFalse(graph.contains("Locale.getDefault()"))
        assertTrue(graph.contains("notifications.showAppPrompt(appId, appLabel, sensitiveNow) {"))
        // decision.promptText (the cross-platform contract) in the app language at the last refresh (it was EN_US); both
        // constructions use the helper.
        assertTrue(graph.contains(".copy(locale = uiLocaleOf(appLanguageLocale(app)))"))
        // Both constructions also carry the reading / literature apps (never-scan list).
        assertTrue(graph.contains("private var selectiveConfig: SelectiveAppsConfig = runtimeSelectiveConfig(readingNeverScan())"))
        assertTrue(graph.contains("selectiveConfig = runtimeSelectiveConfig(runtimeNeverScan() + readingNeverScan())"))
        assertEquals(1, Regex("""DEFAULT_SELECTIVE_APPS_CONFIG\.withRuntimeSurfaces\(""").findAll(graph).count())
        // The overlay chip: its app name in the coordinator's language, the language of its label, never
        // the live process or per-app language (one language per chip, also after a service reconnect in the same process).
        val chip = source("platform/overlay/AccessibilityOverlayChip.kt")
        assertTrue(chip.contains("private val appName: String = resourcesIn(service.applicationContext, textLocale).getString(R.string.app_name)"))
        assertTrue(chip.contains("text = listOf(appName, event.label.text).joinToString(\" · \")"))
        for (live in listOf("AppLanguageContext", "service.getString(", "texts.", "resources.getString(")) assertFalse("chip uses $live", chip.contains(live))
        assertTrue(source("platform/accessibility/CfAccessibilityService.kt").contains("textLocale = graph.textLocale,"))
        assertTrue(helper.contains("fun resourcesIn(base: Context, locale: UiLocale): Resources = localizedResources(base, listOf(languageTagOf(locale)))"))
        val tile = source("platform/tile/RecordingTileService.kt")
        assertTrue(tile.contains("label = AppLanguageContext(applicationContext).getString(R.string.tile_recording_label)"))
    }

    private fun root(): File = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
        .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")

    private fun source(path: String): String = File(root(), "com/cognitivefirewall/android/$path").readText().replace("\r\n", "\n")
}
