package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.policy.ProblemCategory
import com.cognitivefirewall.android.core.scoring.localizeSelfQuestion
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Notification content against the REAL en + zh-CN resources: which item, up to 3 problem categories, the small
 * "存疑" / "Unverified" label and the large evidence-gap number, the self-question; the scam alert's own score; the
 * standard title / text fallback ("存疑 82 · 微博"), the accessibility description ("存疑 82 分，满分 100") and the lock-screen
 * public version ("1 条阅读提醒"). Plus static checks of the layouts and of the platform wiring. Fake texts only.
 */
class ReadingNotificationContentTest {
    private val resRoot: File = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res"))
        .firstOrNull { it.isDirectory } ?: error("res not found from ${File(".").absolutePath}")

    private fun unescape(s: String): String = s.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")

    private fun load(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(resRoot, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i -> (nodes.item(i) as Element).let { it.getAttribute("name") to unescape(it.textContent) } }
    }

    private class Copy(val strings: Map<String, String>) : NotificationCopy {
        override fun text(key: NotificationCopyKey): String = strings[key.resName] ?: error("missing ${key.resName}")

        override fun format(key: NotificationCopyKey, vararg args: Any): String = String.format(Locale.ROOT, text(key), *args)
    }

    private val en = Copy(load("values"))
    private val zh = Copy(load("values-zh-rCN"))

    private val signals = listOf(
        EpistemicSignal.UNSOURCED_CLAIM,
        EpistemicSignal.RUMOR_OR_HEARSAY,
        EpistemicSignal.CAUSAL_LEAP,
        EpistemicSignal.ABSOLUTE_CERTAINTY,
        EpistemicSignal.EMOTIONAL_OVER_EVIDENCE,
    )
    private val zhExcerpt = "研究表明每天喝两杯咖啡的人平均多活十年，专家呼吁所有人立刻开…"
    private val zhQuestion = localizeSelfQuestion(EpistemicSignal.UNSOURCED_CLAIM, UiLocale.ZH_CN)

    @Test
    fun everyCopyKeyExistsInBothLocalesAndThePlatformMapsEachToItsResource() {
        for (key in NotificationCopyKey.entries) {
            assertTrue("en ${key.resName}", en.strings.containsKey(key.resName))
            assertTrue("zh ${key.resName}", zh.strings.containsKey(key.resName))
        }
        val src = source("platform/notifications/ProtectionNotifications.kt")
        for (key in NotificationCopyKey.entries) {
            assertTrue("notificationCopyRes maps ${key.name}", src.contains("NotificationCopyKey.${key.name} -> R.string.${key.resName}"))
        }
        for (c in ProblemCategory.entries) assertEquals("problem_${c.code}", problemCopyKey(c).resName)
        // The History card names the problems with the same resources.
        val labels = source("ui/text/Labels.kt")
        for (c in ProblemCategory.entries) assertTrue(labels.contains("ProblemCategory.${c.name} -> R.string.problem_${c.code}"))
    }

    @Test
    fun zhNudgeNamesTheItemTheProblemsTheUnverifiedScoreAndTheQuestion() {
        val c = nudgeNotificationContent(zh, UiLocale.ZH_CN, 82, signals, zhQuestion, "微博", zhExcerpt)!!
        assertEquals("微博 · $zhExcerpt", c.itemLine)
        assertEquals("存疑", c.scoreLabel)
        assertEquals(82, c.score)
        assertEquals("存疑 82 分，满分 100", c.scoreDescription)
        // Up to 3 categories, strongest first; two source signals count once.
        assertEquals("来源不明 · 推理跳跃 · 说得太绝对", c.summary)
        assertEquals("发现的问题：来源不明 · 推理跳跃 · 说得太绝对", c.details)
        assertEquals(zhQuestion, c.question)
        assertEquals("初步估计 · 未经事实核查", c.note)
        // The standard fallback is understandable on its own.
        assertEquals("存疑 82 · 微博", c.fallbackTitle)
        assertEquals("$zhExcerpt —— $zhQuestion", c.fallbackText)
        // The system header's sub text marks every form (collapsed, pop-up, expanded, standard) as a preliminary estimate.
        assertEquals("初步估计", c.subText)
        assertFalse(c.toString().contains("研究"))
    }

    @Test
    fun enNudgeAndTheFallbacksWithoutAppOrExcerpt() {
        val q = localizeSelfQuestion(EpistemicSignal.NUMBERS_WITHOUT_CONTEXT, UiLocale.EN_US)
        val c = nudgeNotificationContent(en, UiLocale.EN_US, 77, listOf(EpistemicSignal.NUMBERS_WITHOUT_CONTEXT), q, "Weibo", "Studies show 80% recover in…")!!
        assertEquals("Weibo · Studies show 80% recover in…", c.itemLine)
        assertEquals("Unverified", c.scoreLabel)
        assertEquals("Unverified 77 out of 100", c.scoreDescription)
        assertEquals("Numbers without context", c.summary)
        assertEquals("Problems found: Numbers without context", c.details)
        assertEquals("Unverified 77 · Weibo", c.fallbackTitle)
        assertEquals("Studies show 80% recover in… — $q", c.fallbackText)
        assertEquals("Preliminary estimate · Not fact-checked", c.note)
        assertEquals("Preliminary estimate", c.subText)

        // Recording mode (no app id): the score alone, still understandable.
        val noApp = nudgeNotificationContent(zh, UiLocale.ZH_CN, 90, signals, zhQuestion, null, zhExcerpt)!!
        assertEquals("存疑 90", noApp.fallbackTitle)
        assertEquals(zhExcerpt, noApp.itemLine)
        val noExcerpt = nudgeNotificationContent(zh, UiLocale.ZH_CN, 90, signals, zhQuestion, "微博", null)!!
        assertEquals("微博", noExcerpt.itemLine)
        assertEquals(zhQuestion, noExcerpt.fallbackText)
        // Nothing to show without a valid score or a question: the caller posts nothing.
        assertNull(nudgeNotificationContent(zh, UiLocale.ZH_CN, null, signals, zhQuestion, "微博", zhExcerpt))
        assertNull(nudgeNotificationContent(zh, UiLocale.ZH_CN, 101, signals, zhQuestion, "微博", zhExcerpt))
        assertNull(nudgeNotificationContent(zh, UiLocale.ZH_CN, 82, signals, " ", "微博", zhExcerpt))
        // No signal with a category: no problems line (never an empty "Problems found:").
        val none = nudgeNotificationContent(en, UiLocale.EN_US, 80, emptyList(), q, "Weibo", null)!!
        assertNull(none.summary)
        assertNull(none.details)
    }

    @Test
    fun scamAlertsShowTheirOwnScamScoreNeverTheEvidenceGap() {
        val reasons = "要求付款或转账；催促立即行动或要求保密"
        val c = alertNotificationContent(zh, UiLocale.ZH_CN, AlertKind.POSSIBLE_SCAM, 95, reasons, "微信", "您的包裹被扣留，请立即支付 [PHONE] 处…")!!
        assertEquals("疑似诈骗", c.scoreLabel)
        assertEquals(95, c.score)
        assertEquals("疑似诈骗 95 分，满分 100", c.scoreDescription)
        assertEquals("疑似诈骗 95 · 微信", c.fallbackTitle)
        assertEquals(reasons, c.summary)
        assertNull(c.question)
        assertEquals("您的包裹被扣留，请立即支付 [PHONE] 处… —— $reasons", c.fallbackText)
        assertEquals("初步估计", c.subText)
        val e = alertNotificationContent(en, UiLocale.EN_US, AlertKind.POSSIBLE_SCAM, 88, "Asks for money or a transfer", null, null)!!
        assertEquals("Possible scam 88", e.fallbackTitle)
        assertEquals("Possible scam 88 out of 100", e.scoreDescription)
        // A v2.4-style alert of an unassessed result keeps the neutral "Suspicion" label.
        assertEquals("可疑度", alertNotificationContent(zh, UiLocale.ZH_CN, AlertKind.POTENTIALLY_MISLEADING, 81, reasons, null, null)!!.scoreLabel)
        assertNull(alertNotificationContent(zh, UiLocale.ZH_CN, AlertKind.POSSIBLE_SCAM, null, reasons, null, null))
    }

    /**
     * Review fix (no mixed languages): after a language change while the process lives, the coordinator still writes in
     * its start-up language; the notification re-renders the question and the scam reasons from their codes in the
     * language of the rest of its copy.
     */
    @Test
    fun theQuestionAndTheReasonsFollowTheNotificationLanguage() {
        val risk = com.cognitivefirewall.android.core.pipeline.nudgeV2Risk(82)
        val enQuestion = com.cognitivefirewall.android.core.policy.formatInstantNudge(risk, UiLocale.EN_US).selfQuestion!!
        assertEquals(localizeSelfQuestion(risk.signals.first(), UiLocale.ZH_CN), nudgeQuestionIn(risk, UiLocale.ZH_CN, enQuestion))
        assertEquals(enQuestion, nudgeQuestionIn(risk, UiLocale.EN_US, "unused"))
        val c = nudgeNotificationContent(zh, UiLocale.ZH_CN, 82, risk.signals, nudgeQuestionIn(risk, UiLocale.ZH_CN, enQuestion), "微博", zhExcerpt)!!
        assertFalse(c.fallbackText, c.fallbackText.contains(enQuestion))
        val scam = com.cognitivefirewall.android.core.pipeline.scamRisk()
        assertEquals(com.cognitivefirewall.android.core.policy.formatAlert(scam, UiLocale.ZH_CN).body, alertReasonsIn(scam, UiLocale.ZH_CN))
        assertTrue(alertReasonsIn(scam, UiLocale.ZH_CN) != alertReasonsIn(scam, UiLocale.EN_US))
    }

    /** The onboarding example is built by the same function as the real notification, from the example resources. */
    @Test
    fun onboardingPreviewIsTheRealNotificationContent() {
        val z = com.cognitivefirewall.android.ui.onboarding.instantNudgePreview(zh, UiLocale.ZH_CN, zh.strings.getValue("nudge_preview_app"), zh.strings.getValue("nudge_preview_excerpt"))
        assertEquals("存疑 82 · 新闻应用", z.fallbackTitle)
        assertEquals("新闻应用 · 研究表明这种茶三天就能治好感冒，医生都…", z.itemLine)
        assertEquals("发现的问题：来源不明 · 数字缺少参照", z.details)
        assertEquals("这个说法出自哪里？", z.question)
        val e = com.cognitivefirewall.android.ui.onboarding.instantNudgePreview(en, UiLocale.EN_US, en.strings.getValue("nudge_preview_app"), en.strings.getValue("nudge_preview_excerpt"))
        assertEquals("Unverified 82 · News app", e.fallbackTitle)
        assertEquals("Unverified 82 out of 100", e.scoreDescription)
        assertEquals("Where does this claim come from?", e.question)
        // The example excerpts are what itemExcerptOf would build (at most ~30 characters plus the ellipsis).
        for (copy in listOf(en, zh)) {
            val ex = copy.strings.getValue("nudge_preview_excerpt")
            assertTrue(ex, com.cognitivefirewall.android.core.text.graphemeClusters(ex.removeSuffix("…")).size <= 30)
        }
    }

    /**
     * Lock screen: while locked a nudge is "1 条阅读提醒" only (its locked form; no score, no excerpt, no
     * custom view, LockScreenNudgeGuardTest), its full form is VISIBILITY_SECRET. A scam alert likewise, as the app
     * name and "诈骗风险提醒" / "Scam risk alert" (LockScreenAlertGuardTest); no public versions any more.
     */
    @Test
    fun lockScreenPublicVersionIsOnlyTheFixedTitle() {
        assertEquals("1 条提醒", zh.text(NotificationCopyKey.NUDGE_PUBLIC_TITLE))
        assertEquals("1 nudge", en.text(NotificationCopyKey.NUDGE_PUBLIC_TITLE))
        val src = source("platform/notifications/ProtectionNotifications.kt")
        val locked = src.substringAfter("private fun notifyLockedAlert(").substringBefore("\n    }\n")
        assertTrue(locked, locked.contains(".setContentTitle(texts.getString(R.string.app_name))") && locked.contains(".setContentText(texts.getString(R.string.alert_public_text))"))
        for (forbidden in listOf("setCustom", "setStyle", "excerpt", "score", "setTicker", "setSubText")) assertFalse(locked, locked.contains(forbidden))
        val show = src.substringAfter("fun showNudge(").substringBefore("private fun shownAlerts(")
        assertTrue(show.contains("setVisibility(NotificationCompat.VISIBILITY_SECRET)") && show.contains(".setContentTitle(texts.getString(R.string.nudge_public_title))"))
        assertFalse("a nudge has no public version: its locked form is the minimal notification", show.contains("setPublicVersion"))
        val alert = src.substringAfter("private fun postAlert(").substringBefore("private fun postAlertLocked(")
        assertTrue(alert.contains("setVisibility(NotificationCompat.VISIBILITY_SECRET)") && !alert.contains("VISIBILITY_PRIVATE"))
        assertFalse("no public version helper any more", src.contains("private fun publicVersion("))
        // Review fixes: never bridged to a paired watch (every form), no system-generated actions, no ticker (AOSP adds it
        // to the accessibility event even while locked), a scam alert lives no longer than its excerpt, and both are
        // written in the language of their own self-question / reasons.
        val alertCommon = src.substringAfter("private fun alertBuilder(").substringBefore("\n\n")
        for (b in listOf(show, alertCommon)) {
            assertTrue(b.contains(".setLocalOnly(true)") && b.contains(".setAllowSystemGeneratedContextualActions(false)"))
        }
        assertTrue(src.contains("lifetimeMs = HISTORY_EXCERPT_TTL_MS") && alert.contains("builder.setTimeoutAfter(timeoutMs)"))
        // The nudge lives 10 minutes; a re-render keeps what is left of them (LockScreenNudgeGuard).
        assertTrue(show.contains(".setTimeoutAfter(timeoutMs)") && show.contains("NUDGE_TIMEOUT_MS"))
        assertFalse("no ticker anywhere", src.contains("setTicker"))
        // One language per notification: the question and the reasons are re-rendered in the resources' language now.
        assertTrue(show.contains("nudgeQuestionIn(nudge.risk, locale, nudge.selfQuestion)") && alert.contains("alertReasonsIn(alert.risk, locale)"))
        // No locale override of its own (AppBundleLocaleChanges): the only one is the stored per-app language applied by
        // platform/locale/AppLanguage.kt (AppLanguageTest).
        assertFalse("no runtime locale override (AppBundleLocaleChanges)", src.contains("setLocale("))
        assertTrue(src.contains("private val context = AppLanguageContext(base)"))
        // Both delete actions remove every posted nudge and scam alert (the excerpt's copies in the shade).
        val cancel = src.substringAfter("fun cancelReadingNotifications(").substringBefore("\n    }\n")
        assertTrue(cancel, cancel.contains("NotificationIds.CHANNEL_ALERTS, NudgeChannels.POP_UP, NudgeChannels.QUIET") && cancel.contains("manager.cancel(sbn.tag, sbn.id)"))
        // Both use the reading layout: DecoratedCustomViewStyle, collapsed + heads-up + expanded custom views, standard fallback.
        val layout = src.substringAfter("private fun applyReadingLayout(").substringBefore("private fun readingViews(")
        for (call in listOf("setContentTitle(content.fallbackTitle)", "setContentText(content.fallbackText)", "setSubText(content.subText)", "DecoratedCustomViewStyle()", "setCustomContentView(", "setCustomHeadsUpContentView(", "setCustomBigContentView(")) {
            assertTrue(call, layout.contains(call))
        }
        assertTrue(show.contains("applyReadingLayout(texts, builder, content)") && alert.contains("applyReadingLayout(texts, builder, content)"))
        assertTrue(src.contains("v.setContentDescription(R.id.cf_score_block, c.scoreDescription)"))
    }

    /**
     * Notification layout rules: (3) the second line of the collapsed and pop-up view
     * is the problems found; (4) the approved category names; (6) the plain-text fallback keeps the excerpt; (7) a scam
     * alert's lock-screen title is the app name.
     */
    @Test
    fun notificationLayoutRulesHold() {
        // (4) the seven category names, en + zh-CN.
        val names = ProblemCategory.entries.associateWith { en.text(problemCopyKey(it)) to zh.text(problemCopyKey(it)) }
        assertEquals(
            mapOf(
                ProblemCategory.SOURCE to ("Source unclear" to "来源不明"),
                ProblemCategory.NUMBERS to ("Numbers without context" to "数字缺少参照"),
                ProblemCategory.REASONING to ("Reasoning leap" to "推理跳跃"),
                ProblemCategory.EMOTION to ("Emotion over evidence" to "情绪多于依据"),
                ProblemCategory.CERTAINTY to ("Too certain" to "说得太绝对"),
                ProblemCategory.EXTRAORDINARY to ("Extraordinary claim" to "说法惊人"),
                ProblemCategory.CONTEXT to ("Context missing" to "缺少背景"),
            ),
            names,
        )
        // (3) the collapsed / pop-up second line is the summary = the problems found (question only without problems).
        val c = nudgeNotificationContent(zh, UiLocale.ZH_CN, 82, signals, zhQuestion, "微博", zhExcerpt)!!
        assertEquals("来源不明 · 推理跳跃 · 说得太绝对", c.summary)
        val src = source("platform/notifications/ProtectionNotifications.kt")
        val views = src.substringAfter("private fun readingViews(").substringBefore("private fun setOrHide(")
        assertTrue(views, views.substringAfter("} else {").contains("v.setTextViewText(R.id.cf_summary, c.summary ?: c.question ?: c.note)"))
        assertTrue(src.contains("setCustomHeadsUpContentView(readingViews(collapsedLayout(texts), content, expanded = false))"))
        // (6) the standard text keeps the excerpt (then the question).
        assertEquals("$zhExcerpt —— $zhQuestion", c.fallbackText)
        assertTrue(src.substringAfter("private fun applyReadingLayout(").substringBefore("private fun collapsedLayout(").contains(".setContentText(content.fallbackText)"))
        // (7) the scam alert's lock-screen title is the app name (its locked form, with "诈骗风险提醒").
        assertTrue(src.substringAfter("private fun notifyLockedAlert(").substringBefore("\n    }\n").contains(".setContentTitle(texts.getString(R.string.app_name))"))
    }

    /** System notification text styles and colors only; the score block is one accessibility item. */
    @Test
    fun layoutsUseSystemNotificationTextStylesOnly() {
        for (name in listOf("notification_reading_collapsed", "notification_reading_collapsed_large", "notification_reading_expanded")) {
            val f = File(resRoot, "layout/$name.xml")
            val xml = f.readText()
            val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f)
            val texts = doc.getElementsByTagName("TextView")
            assertTrue(texts.length >= 4)
            for (i in 0 until texts.length) {
                val e = texts.item(i) as Element
                val appearance = e.getAttributeNS(ANDROID_NS, "textAppearance")
                assertTrue("$name ${e.getAttributeNS(ANDROID_NS, "id")}: $appearance", appearance.startsWith("@style/TextAppearance.Compat.Notification"))
            }
            for (forbidden in listOf("textColor", "android:background", "#", "fontFamily", "textStyle")) assertFalse("$name uses $forbidden", xml.contains(forbidden))
            for (id in listOf("cf_item", "cf_score_block", "cf_score_label", "cf_score")) assertTrue("$name lacks $id", xml.contains("@+id/$id\""))
            val block = xml.substringAfter("@+id/cf_score_block\"").substringBefore("</LinearLayout>")
            assertTrue(block.contains("android:importantForAccessibility=\"yes\""))
            assertEquals(2, Regex("""android:importantForAccessibility="no"""").findAll(block).count())
        }
        assertTrue(File(resRoot, "layout/notification_reading_collapsed.xml").readText().contains("@+id/cf_summary\""))
        // Large font sizes: the item line keeps the full width; the same ids, so the same content goes in.
        val large = File(resRoot, "layout/notification_reading_collapsed_large.xml").readText()
        assertTrue(large.contains("@+id/cf_summary\"") && large.indexOf("@+id/cf_item\"") < large.indexOf("@+id/cf_score_block\""))
        val src = source("platform/notifications/ProtectionNotifications.kt")
        assertTrue(src.contains("fontScale > LARGE_FONT_SCALE) R.layout.notification_reading_collapsed_large else R.layout.notification_reading_collapsed"))
        assertTrue(src.contains("setCustomContentView(readingViews(collapsedLayout(texts), content, expanded = false))"))
        assertTrue(src.contains("setCustomHeadsUpContentView(readingViews(collapsedLayout(texts), content, expanded = false))"))
        val expanded = File(resRoot, "layout/notification_reading_expanded.xml").readText()
        for (id in listOf("cf_note", "cf_details", "cf_question")) assertTrue(expanded.contains("@+id/$id\""))
    }

    @Test
    fun copyIsHonestAndNeverAVerdict() {
        for (copy in listOf(en, zh)) {
            for (key in NotificationCopyKey.entries) {
                val v = copy.text(key)
                assertFalse("${key.resName}: $v", Regex("(?i)\\b(false|fake|lie|true)\\b").containsMatchIn(v))
                assertFalse("${key.resName}: $v", v.contains("虚假") || v.contains("谣言") || v.contains("属实"))
            }
        }
        assertTrue(en.text(NotificationCopyKey.PRELIMINARY).contains("Not fact-checked"))
        assertTrue(zh.text(NotificationCopyKey.PRELIMINARY).contains("未经事实核查"))
        assertNotNull(zh.strings["notif_unverified_label"])
        assertEquals("存疑", zh.strings["notif_unverified_label"])
        assertEquals("Unverified", en.strings["notif_unverified_label"])
    }

    private fun source(path: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")
        return File(root, "com/cognitivefirewall/android/$path").readText().replace("\r\n", "\n")
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
