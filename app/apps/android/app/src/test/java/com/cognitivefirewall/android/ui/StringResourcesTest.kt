package com.cognitivefirewall.android.ui

import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.wireName
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * English default + Simplified Chinese resources: same keys, same format arguments, the core copy
 * verbatim, and the risk copy identical to the TypeScript reference (scoring/strings.ts) when the
 * repository checkout is available.
 */
class StringResourcesTest {
    private val resRoot: File = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res"))
        .firstOrNull { it.isDirectory } ?: error("res not found from ${File(".").absolutePath}")

    private fun load(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(resRoot, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as Element
            e.getAttribute("name") to e.textContent
        }
    }

    private val en = load("values")
    private val zh = load("values-zh-rCN")

    @Test
    fun bothLocalesHaveTheSameKeys() {
        assertEquals("keys missing in zh-rCN", emptySet<String>(), en.keys - zh.keys)
        assertEquals("keys missing in values (default)", emptySet<String>(), zh.keys - en.keys)
    }

    @Test
    fun formatArgumentsMatch() {
        val arg = Regex("""%\d\$[sd]""")
        for ((k, v) in en) {
            assertEquals("format args differ for $k", arg.findAll(v).map { it.value }.sorted().toList(), arg.findAll(zh.getValue(k)).map { it.value }.sorted().toList())
        }
    }

    /** Core copy, verbatim except the product rename (product name, "Automatic Mode", no "protection" wording). */
    @Test
    fun specCopyIsVerbatim() {
        val expected = mapOf(
            "onboarding_title" to "Choose a Mode",
            "mode_global_title" to "Automatic Mode",
            "mode_global_body" to "With your permission, Unbubble can check visible screen content during an active session, even when another app is open. This can include banking, messages and other sensitive content. Everything is processed on this phone: sensitive details are removed as well as possible before Unbubble’s own model checks the text, and nothing is sent anywhere. Filtering is not guaranteed. You can stop it at any time.",
            "mode_private_title" to "Private Mode",
            "mode_private_body" to "No passive screen recording. Analyze only the text, links, images or screenshots you deliberately share.",
            "review_privacy_details" to "Review Privacy Details",
            "selective_onboarding_title" to "Choose Apps to Monitor",
            "selective_onboarding_body" to "No apps are monitored until you allow them.",
            "app_not_approved" to "Monitoring is off for this app.",
            "manual_title" to "Analyze This Content",
            "action_check_on_device" to "Check on this phone",
            "result_not_analyzed_no_text" to "Not analyzed — no accessible text",
            "result_no_fact_check" to "No independent fact-check performed",
            "result_suspicion" to "Checked for signs of a scam · Not fact-checked",
            "global_experimental_label" to "Automatic Mode is experimental on this device",
            // Review fix: the lock stop is documented for Android 15 QPR1+ only and unverified on device.
            "lock_note" to "On Android 15 and later, Android may end screen sharing when the screen locks. If it does, tap Start again after unlocking.",
            "disclosure_agree" to "I understand and agree",
            "global_unavailable" to "Automatic Mode is not available on this OS or device. Private Mode and manual analysis remain available.",
            "result_not_ported_body" to "Nothing left this phone. No independent fact-check performed.",
            "settings_threshold_default" to "Default: 80",
        )
        for ((k, v) in expected) assertEquals(k, v, en[k])
    }

    /**
     * Review fixes: every accessibility disclosure must cover BOTH uses of the service (Selective Apps
     * text and Wake Apps foreground metadata) and the data shared with Jev; consent buttons must be
     * affirmative; the notification must be able to say analysis is not in this build.
     */
    @Test
    fun accessibilityDisclosuresAreCompleteAndConsentIsAffirmative() {
        for (k in listOf("a11y_service_description", "guide_a11y_body")) {
            val v = en.getValue(k)
            assertTrue("$k must mention Wake Apps", v.contains("Wake Apps"))
            assertTrue("$k must mention Chosen apps only", v.contains("Chosen apps only"))
            assertTrue("$k zh must mention 仅限所选应用", zh.getValue(k).contains("仅限所选应用"))
            assertTrue("$k zh must mention 唤醒应用", zh.getValue(k).contains("唤醒应用"))
        }
        // Neither the in-app guide nor the system description names Jev any more; both say nothing is sent.
        assertFalse(en.getValue("guide_a11y_body").contains("Jev") || zh.getValue("guide_a11y_body").contains("Jev"))
        assertTrue(en.getValue("guide_a11y_body").contains("Unbubble has no internet permission and sends nothing"))
        assertTrue(zh.getValue("guide_a11y_body").contains("戳泡泡没有联网权限，不发送任何内容"))
        val os = en.getValue("a11y_service_description")
        val zhOs = zh.getValue("a11y_service_description")
        assertFalse(os.contains("Jev") || zhOs.contains("Jev"))
        assertTrue(os.contains("Unbubble has no internet permission and sends nothing.") && zhOs.contains("戳泡泡没有联网权限，不发送任何内容。"))
        assertTrue(os.contains("It keeps only the sentences it marks, on this phone, and you can delete them in the app."))
        assertTrue(zhOs.contains("它只保存标出的句子，存在这台手机上，你可以在 App 里删除。"))
        for (k in listOf("preconsent_a11y_body", "preconsent_a11y_connected_body", "preconsent_capture_body")) {
            assertTrue("$k must say nothing leaves the phone", en.getValue(k).contains("sends nothing") || en.getValue(k).contains("nothing is sent anywhere"))
            assertTrue("$k zh must say nothing leaves the phone", zh.getValue(k).contains("不发送任何内容"))
            assertFalse("$k must not name Jev", en.getValue(k).contains("Jev") || zh.getValue(k).contains("Jev"))
        }
        assertEquals("Agree and Continue", en["action_agree_continue"])
        assertTrue(en.getValue("guide_a11y_open").startsWith("Agree"))
        assertEquals("Analysis: model not ready", en["status_analysis_unavailable"])
        // The status no longer says "experimental".
        assertFalse("no experimental label on the status", en.getValue("status_scope_global").contains("experimental"))
        // The relay and every relay screen are gone, so no relay copy remains.
        assertTrue(en.keys.none { it.startsWith("relay_") || it.startsWith("msg_enroll") || it.startsWith("msg_relay") })
        // ML Kit is gone; the privacy text says the app has no internet permission.
        assertFalse(en.getValue("privacy_no_analytics").contains("ML Kit") || zh.getValue("privacy_no_analytics").contains("ML Kit"))
        assertTrue(en.getValue("privacy_no_analytics").contains("no internet permission") && zh.getValue("privacy_no_analytics").contains("没有联网权限"))
    }

    /** Disclosures cover text reading, window screenshots, live captions, overlay labels and the local digest. */
    @Test
    fun v25DisclosuresCoverEveryNewDataUse() {
        val capture = en.getValue("disclosure_capture_body")
        assertTrue(capture.contains("All apps except sensitive") && capture.contains("Chosen apps only"))
        assertTrue(capture.contains("screenshot of only that app window"))
        assertTrue(capture.contains("secure are never captured"))
        assertTrue(en.getValue("disclosure_local_body").contains("Daily digest") && en.getValue("disclosure_local_body").contains("Nothing is uploaded"))
        assertTrue(en.getValue("disclosure_captions_body").contains("never records or receives audio"))
        // Overlay labels are disclosed (off by default, own confirmation, never cover input fields).
        assertTrue(en.getValue("disclosure_overlay_body").contains("never covers input fields"))
        assertTrue(en.getValue("dialog_overlay_body").contains("never covers input fields"))
        // The disclosure says protection keeps running in the background, also after a restart, until paused/stopped.
        val agree = en.getValue("disclosure_agree_note")
        assertTrue(agree.contains("keeps running in the background") && agree.contains("after the phone restarts") && agree.contains("pause or stop"))
        assertTrue(agree.contains("no permanent notification"))
        assertTrue(zh.getValue("disclosure_agree_note").contains("重启后也会继续"))
        assertEquals("Read system live captions (experimental)", en["settings_live_captions"])
        assertTrue(en.getValue("dialog_live_captions_body").contains("never records or receives audio"))
        assertTrue(zh.getValue("dialog_live_captions_body").contains("从不录制"))
        for (k in listOf("a11y_service_description", "guide_a11y_body", "preconsent_a11y_body", "preconsent_a11y_connected_body")) {
            assertTrue("$k must disclose window screenshots", en.getValue(k).contains("screenshot"))
        }
        assertEquals("Agree", en["action_agree"])
        assertEquals("Tap to resume", en["resume_title"])
        assertEquals("轻点以恢复", zh["resume_title"])
        assertEquals("Start screen recording mode", en["tile_recording_label"])
    }

    /** v2.5 UX copy: the picker's blocked reason, the messenger warning and the disclosure items. */
    @Test
    fun v25OnboardingCopyIsCompleteAndHonest() {
        assertEquals("Not available: banking, payment, password and authenticator apps are never read", en["picker_blocked_finance"])
        val warn = en.getValue("picker_warn_body")
        assertTrue(warn.contains("private conversations") && warn.contains("best-effort"))
        assertTrue(zh.getValue("picker_warn_body").contains("私人对话") && zh.getValue("picker_warn_body").contains("尽力而为"))
        // Purpose first (anti-cocoon), never a truth verdict.
        assertTrue(en.getValue("onboarding_purpose").contains("never decides what is true"))
        // The background disclosure: keeps running after a restart, nothing in the status bar, how to stop.
        val bg = en.getValue("disclosure_background_body")
        assertTrue(bg.contains("after the phone restarts") && bg.contains("Nothing is shown in the status bar") && bg.contains("pause or stop"))
        assertTrue(en.getValue("disclosure_agree_note").contains("nothing in the status bar"))
        assertTrue(zh.getValue("disclosure_background_body").contains("状态栏"))
        // Pixel notes: restricted settings path, Advanced Protection, Play Protect "Install anyway".
        assertTrue(en.getValue("guide_restricted_body").contains("Allow restricted settings"))
        assertTrue(en.getValue("pixel_note_advanced").contains("Advanced Protection"))
        assertTrue(en.getValue("pixel_note_play").contains("Install anyway"))
        assertTrue(en.getValue("brand_pixel_steps").contains("No extra step"))
        // Brand guides are labelled as untested.
        assertTrue(en.getValue("battery_guide_unverified").contains("have not been tested"))
        // Every topic has a label in both locales.
        for (t in com.cognitivefirewall.android.core.contracts.Topic.entries) {
            val key = "topic_" + t.name.lowercase()
            assertTrue("missing $key", en.containsKey(key) && zh.containsKey(key))
        }
    }

    /**
     * Regressions: the sensitive-tier copy once said banking/payment/password apps could be allowed after a
     * confirmation (they are never selectable); the analysis line must say that there is no relay and no engine yet;
     * the experimental note joined zh sentences with an ASCII ". ".
     */
    @Test
    fun emulatorCopyFindingsStayFixed() {
        val tierKeys = listOf(
            "a11y_service_description", "disclosure_capture_body", "preconsent_a11y_body", "preconsent_a11y_connected_body",
            "grants_sensitive_default_note", "scope_all_apps_body", "dialog_all_apps_body", "home_scope_all_apps",
        )
        for (k in tierKeys) {
            val v = en.getValue(k)
            assertTrue("$k must say blocked apps are never read/allowed: $v", v.contains("never read") || v.contains("never be allowed"))
            assertFalse("$k must not offer banking after a confirmation: $v", v.contains("(banking, payments, messages, passwords) are excluded unless"))
            assertTrue("$k zh must say 从不/永远不能: ${zh.getValue(k)}", zh.getValue(k).contains("从不被读取") || zh.getValue(k).contains("永远不能"))
        }
        // Without a model the line says the on-device model is not ready (no engine, no relay, no pretend analysis).
        assertTrue(en.getValue("analysis_engine_unavailable").contains("the on-device model is not ready yet"))
        assertFalse(en.getValue("analysis_engine_unavailable").contains("relay"))
        assertTrue(zh.getValue("analysis_engine_unavailable").contains("手机上的模型还没就绪"))
        assertFalse(zh.getValue("analysis_engine_unavailable").contains("中继"))
        assertEquals("%1\$s. %2\$s", en["global_experimental_joined"])
        assertEquals("%1\$s。%2\$s", zh["global_experimental_joined"])
        assertTrue(en.getValue("recording_text_paused_companion").startsWith("Paused"))
        assertFalse("the resume CTA names the real button", en.getValue("resume_text").contains("Start Protection"))
    }

    /**
     * The topic names and the topic-list copy in the resources are exactly the core tables (themselves
     * pinned to strings.ts by TopicCopyTest); `&` is written `&amp;` in XML and read back as `&`.
     */
    @Test
    fun topicCopyMatchesTheCoreTables() {
        for ((topic, copy) in com.cognitivefirewall.android.core.scoring.TOPIC_LABELS) {
            val key = "topic_" + topic.name.lowercase()
            assertEquals("en $key", copy.en, en[key])
            assertEquals("zh $key", copy.zh, zh[key])
        }
        val ui = mapOf(
            com.cognitivefirewall.android.core.scoring.TopicUiString.TOPICS_TITLE to "topics_title",
            com.cognitivefirewall.android.core.scoring.TopicUiString.TOPICS_INTRO to "topics_intro",
            com.cognitivefirewall.android.core.scoring.TopicUiString.TOPICS_ESTIMATED to "topics_estimated",
            com.cognitivefirewall.android.core.scoring.TopicUiString.SCAM_ALL_TOPICS to "topics_scam_all",
            com.cognitivefirewall.android.core.scoring.TopicUiString.SERIOUS_NEWS_PRESET to "topics_preset_serious",
            com.cognitivefirewall.android.core.scoring.TopicUiString.ALL_TOPICS_PRESET to "topics_preset_all",
            com.cognitivefirewall.android.core.scoring.TopicUiString.TOPIC_OFF_FOR_AUTOMATIC to "topic_off_for_automatic",
        )
        assertEquals(com.cognitivefirewall.android.core.scoring.TopicUiString.entries.toSet(), ui.keys)
        for ((k, res) in ui) {
            assertEquals("en $res", k.copy.en, en[res])
            assertEquals("zh $res", k.copy.zh, zh[res])
        }
        assertEquals("What should we check?", en["topics_step_title"])
        assertTrue(en.getValue("topics_step_note").contains("never uploaded"))
    }

    /**
     * The nudge copy says the default of 75 balances catching more claims against an occasional unneeded
     * prompt, that raising it gives fewer prompts, and that it covers fact-style and mixed text; it no longer says only
     * statements presented as fact are prompted (en + zh). The scam copy (80) is unchanged.
     */
    @Test
    fun thresholdCopyExplainsTheDefaults() {
        val nudge = en.getValue("settings_nudge_threshold_desc")
        assertTrue(nudge, nudge.contains("default of 75") && nudge.contains("balances catching more claims") && nudge.contains("occasional prompt"))
        assertTrue(nudge, nudge.contains("Raise it for fewer prompts") && nudge.contains("mixes opinion with claims"))
        assertFalse(nudge, nudge.contains("Only statements presented as fact"))
        val zhNudge = zh.getValue("settings_nudge_threshold_desc")
        assertTrue(zhNudge, zhNudge.contains("默认值 75") && zhNudge.contains("取得平衡") && zhNudge.contains("偶尔") && zhNudge.contains("调高可减少提示"))
        assertTrue(zhNudge, zhNudge.contains("观点与说法混在一起的内容都适用"))
        assertFalse(zhNudge, zhNudge.contains("只对以事实口吻陈述的内容提示") || zhNudge.contains("不提示。"))
        assertTrue(en.getValue("settings_threshold_tradeoff").contains("fewer, more certain warnings"))
        assertTrue(zh.getValue("settings_threshold_tradeoff").contains("更少、更有把握的提醒"))
        for (k in listOf("settings_nudge_threshold_desc", "settings_threshold_tradeoff")) {
            for (old in listOf("60", "95")) assertFalse("$k still says $old", en.getValue(k).contains(old) || zh.getValue(k).contains(old))
        }
    }

    /**
     * Final review: the notification-permission guide and the status channel description must not say that
     * notifications show whether analysis is on — the reading companion has no persistent indicator; only screen
     * recording mode has the ongoing notification with Pause and Stop. The guide names the real uses (nudges without
     * sound or vibration, scam warnings, start / resume), en + zh.
     */
    @Test
    fun notificationCopyMatchesTheNoPersistentIndicatorRule() {
        val guide = en.getValue("guide_notifications_body")
        assertFalse(guide, guide.contains("show whether recording and analysis are on"))
        assertTrue(guide, guide.contains("nudges without sound or vibration") && guide.contains("scam warnings") && guide.contains("not fact-checked"))
        assertTrue(guide, guide.contains("Accessibility mode shows no permanent notification") && guide.contains("only screen recording mode"))
        val zhGuide = zh.getValue("guide_notifications_body")
        assertFalse(zhGuide, zhGuide.contains("显示录制和分析是否开启"))
        assertTrue(zhGuide, zhGuide.contains("无声音、无振动的提醒") && zhGuide.contains("诈骗提醒") && zhGuide.contains("无障碍模式不显示常驻通知"))
        assertTrue(en.getValue("channel_status_desc").startsWith("Screen recording mode only"))
        assertTrue(en.getValue("channel_status_desc").contains("Accessibility mode never shows this notification"))
        assertTrue(zh.getValue("channel_status_desc").startsWith("仅用于屏幕录制模式") && zh.getValue("channel_status_desc").contains("无障碍模式从不显示此通知"))
    }

    /**
     * Instant nudges pop up by default without sound or vibration, video nudges too, and
     * "Pop-up nudges" switches back to quiet delivery. No nudge copy may still call them silent or low-priority.
     */
    @Test
    fun nudgeCopySaysPopUpWithoutSoundAndOffersQuietDelivery() {
        val nudgeKeys = listOf(
            "channel_nudges_name", "channel_nudges_desc", "channel_nudges_quiet_name", "channel_nudges_quiet_desc",
            "settings_instant_nudges", "settings_instant_nudges_desc", "settings_popup_nudges", "settings_popup_nudges_desc",
            "nudges_need_notifications", "guide_notifications_body", "mode_global_lead",
        )
        // One key set for both languages: the named nudge copy plus every key about nudges (a future nudge string is
        // covered too; strings about other things may still use these words).
        val nudgeCopy = (nudgeKeys + en.keys.filter { "nudge" in it }).distinct()
        val enSilent = Regex("(?i)silent|low-priority")
        for (k in nudgeCopy) {
            val v = en.getValue(k)
            assertFalse("$k still says silent: $v", enSilent.containsMatchIn(v))
            val z = zh.getValue(k)
            assertFalse("$k zh still says 静默: $z", z.contains("静默") || z.contains("低优先级"))
        }
        // CH1: still a pop-up without sound or vibration; no score.
        assertTrue(en.getValue("channel_nudges_desc").contains("Pops up") && en.getValue("channel_nudges_desc").contains("No sound or vibration"))
        assertTrue(zh.getValue("channel_nudges_desc").contains("弹出") && zh.getValue("channel_nudges_desc").contains("不出声，不振动"))
        assertFalse(en.getValue("channel_nudges_desc").contains("score") || zh.getValue("channel_nudges_desc").contains("分数"))
        assertEquals("Pop-up nudges", en["settings_popup_nudges"])
        assertEquals("弹出提示", zh["settings_popup_nudges"])
        val popUp = en.getValue("settings_popup_nudges_desc")
        assertTrue(popUp, popUp.contains("without sound or vibration") && popUp.contains("also while a video plays") && popUp.contains("Off:") && popUp.contains("Scam warnings are not affected"))
        val zhPopUp = zh.getValue("settings_popup_nudges_desc")
        assertTrue(zhPopUp, zhPopUp.contains("无声音、无振动") && zhPopUp.contains("播放视频时也会") && zhPopUp.contains("关闭") && zhPopUp.contains("诈骗提醒不受影响"))
        // The pop-up is not promised unconditionally: Do Not Disturb or the phone's own settings can still keep it down.
        assertTrue(popUp, popUp.contains("Do Not Disturb") && popUp.contains("can still keep it from popping up"))
        assertTrue(zhPopUp, zhPopUp.contains("“勿扰”模式") && zhPopUp.contains("仍可能不让它弹出"))
        // The lock-screen public version of a nudge is "1 条提醒" only (no score, no excerpt), without the word "reading".
        assertEquals("1 条提醒", zh["nudge_public_title"])
        assertEquals("1 nudge", en["nudge_public_title"])
        // The quiet channel holds nudges that don't pop up, no sound.
        assertTrue(en.getValue("channel_nudges_quiet_desc").contains("no pop-up and no sound"))
        assertTrue(zh.getValue("channel_nudges_quiet_desc").contains("不弹出，不出声"))
        assertTrue(en.getValue("settings_instant_nudges_desc").contains(en.getValue("settings_popup_nudges")))
        assertTrue(zh.getValue("settings_instant_nudges_desc").contains(zh.getValue("settings_popup_nudges")))
        // The pacing copy is unchanged.
        assertTrue(en.getValue("settings_instant_nudges_desc").contains("At most one every 2 minutes and 10 per hour, once per item."))
        assertTrue(zh.getValue("settings_instant_nudges_desc").contains("每 2 分钟最多一条、每小时最多 10 条，同一内容只提示一次。"))
    }

    /**
     * The texts say the flagged sentence is kept on this
     * phone for up to 90 days, never uploaded or backed up, that it appears in notifications and the notification history,
     * and that deleting is possible at any time. (The 24-hour excerpt is not written by the reading flow any more; the
     * dead History screen's own intro still describes it.)
     */
    @Test
    fun keptSentenceCopyIsTruthfulEverywhere() {
        for (k in listOf("privacy_history_body", "settings_history_note", "nudges_step_note", "disclosure_kept_body")) {
            assertTrue("$k must say 90 days: ${en[k]}", en.getValue(k).contains("90 days"))
            assertTrue("$k zh must say 90 天: ${zh[k]}", zh.getValue(k).contains("90 天"))
        }
        for (k in listOf("disclosure_local_body", "privacy_history_body", "settings_history_note")) {
            assertTrue(k, en.getValue(k).contains("Nothing is uploaded or backed up"))
            assertTrue(k, zh.getValue(k).contains("不上传，不进云备份"))
        }
        assertTrue(en.getValue("disclosure_kept_body").contains("notification history") && zh.getValue("disclosure_kept_body").contains("通知记录"))
        assertTrue(en.getValue("disclosure_kept_body").contains("watch") && zh.getValue("disclosure_kept_body").contains("手表"))
        assertTrue(en.getValue("disclosure_kept_body").contains("Look it up") && zh.getValue("disclosure_kept_body").contains("去查一下"))
        assertTrue(en.getValue("disclosure_local_body").contains("no internet permission") && zh.getValue("disclosure_local_body").contains("没有联网权限"))
        assertTrue(en.getValue("history_intro").contains("24 hours") && zh.getValue("history_intro").contains("24 小时"))
        // Nothing still promises that history or notifications never hold text.
        for ((k, v) in en) {
            assertFalse("$k: $v", v.contains("It never keeps text") || v.contains("Never text or images") || v.contains("Notifications never contain screen text"))
        }
        for ((k, v) in zh) assertFalse("$k: $v", v.contains("从不保存文字或图片") || v.contains("通知中从不包含屏幕文字"))
        // Delete paths name the reminder record (the flagged sentences) and, for "all", the waiting notifications too.
        assertTrue(en.getValue("dialog_delete_all_body").contains("reminder record") && zh.getValue("dialog_delete_all_body").contains("提醒记录"))
        assertTrue(en.getValue("dialog_delete_all_body").contains("waiting to be shown") && zh.getValue("dialog_delete_all_body").contains("还没弹出的通知"))
        assertTrue(en.getValue("dialog_delete_history_body").contains("reminder record") && zh.getValue("dialog_delete_history_body").contains("提醒记录"))
        // The notification guide says what a nudge shows and what the lock screen shows.
        assertTrue(en.getValue("guide_notifications_body").contains("1 nudge") && zh.getValue("guide_notifications_body").contains("1 条提醒"))
        // Labels: a small "存疑" / "Unverified" label; "Not fact-checked" next to every score.
        assertEquals("存疑", zh["notif_unverified_label"])
        assertEquals("Unverified", en["notif_unverified_label"])
        assertEquals("%1\$s %2\$d 分，满分 100", zh["notif_score_description"])
        assertTrue(en.getValue("notif_preliminary").contains("Not fact-checked") && zh.getValue("notif_preliminary").contains("未经事实核查"))
        assertTrue(en.getValue("channel_nudges_desc").contains("which sentence") && zh.getValue("channel_nudges_desc").contains("是哪一句"))
    }

    /**
     * The product is "Unbubble" in English and "戳泡泡" in Chinese (never the other
     * language's name), the status line uses the name ("Unbubble: On / Paused / Stopped", "戳泡泡：开启 / 已暂停 / 已停止"),
     * the buttons are just Start / Pause / Stop (开启 / 暂停 / 停止), and no copy describes the product as "protection"
     * (保护 / 防护) or a "reading companion" (阅读伴侣). Android's own feature names (Advanced Protection / 高级保护,
     * Google Play Protect / Play 保护机制) are not the product and stay.
     */
    @Test
    fun a19ProductNameAndWording() {
        assertEquals("Unbubble", en["app_name"])
        assertEquals("戳泡泡", zh["app_name"])
        val enOsNames = Regex("Advanced Protection|Play Protect")
        for ((k, v) in en) {
            for (old in listOf("Cognitive Firewall", "Global Protection", "Selective Apps", "戳泡泡")) assertFalse("$k: $old: $v", v.contains(old))
            assertFalse("$k: reading companion: $v", v.contains("reading companion", ignoreCase = true))
            assertFalse("$k: protection wording: $v", enOsNames.replace(v, "").contains("protect", ignoreCase = true))
        }
        val zhOsNames = Regex("高级保护|Play 保护机制")
        for ((k, v) in zh) {
            for (old in listOf("Cognitive Firewall", "Unbubble", "阅读伴侣", "全局保护", "选择性应用", "防护")) assertFalse("$k: $old: $v", v.contains(old))
            assertFalse("$k: 保护: $v", zhOsNames.replace(v, "").contains("保护"))
            // The Start button is "开启" in zh-CN; copy that names the button must use it.
            assertFalse("$k names the Start button as 开始: $v", v.contains("轻点“开始”") || v.contains("“开始”使用"))
        }
        assertEquals("Unbubble: %1\$s", en["strip_status"])
        assertEquals("戳泡泡：%1\$s", zh["strip_status"])
        // The recording notification's title is the status line too (no bare "Unbubble" title).
        assertFalse(en.containsKey("status_title") || zh.containsKey("status_title"))
        assertEquals("Unbubble: On (screen recording mode)", en.getValue("strip_status").format(en.getValue("companion_recording")))
        assertEquals("戳泡泡：开启（屏幕录制模式）", zh.getValue("strip_status").format(zh.getValue("companion_recording")))
        // The accessibility guide does not say "the apps you choose": with All apps except sensitive the user picks none.
        assertTrue(en.getValue("guide_a11y_body").contains("the apps your scope permits (Chosen apps only, or All apps except sensitive)"))
        assertTrue(zh.getValue("guide_a11y_body").contains("你的范围所允许的应用中的可见文字"))
        assertFalse(en.getValue("guide_a11y_body").contains("apps you choose") || zh.getValue("guide_a11y_body").contains("你所选应用中"))
        assertEquals(listOf("On", "Paused", "Stopped"), listOf("companion_on", "companion_paused", "companion_off").map { en[it] })
        assertEquals(listOf("开启", "已暂停", "已停止"), listOf("companion_on", "companion_paused", "companion_off").map { zh[it] })
        assertEquals(listOf("Start", "Pause", "Stop"), listOf("action_start", "action_pause", "action_stop").map { en[it] })
        assertEquals(listOf("开启", "暂停", "停止"), listOf("action_start", "action_pause", "action_stop").map { zh[it] })
        assertEquals("Unbubble status", en["channel_status_name"])
        assertEquals("戳泡泡状态", zh["channel_status_name"])
        assertEquals("Automatic Mode" to "自动模式", en["mode_global_title"] to zh["mode_global_title"])
        assertEquals("Chosen apps only" to "仅限所选应用", en["scope_selective_title"] to zh["scope_selective_title"])
        assertEquals("Accessibility mode (recommended)" to "无障碍模式（推荐）", en["method_reading_title"] to zh["method_reading_title"])
        // The safety and privacy truths survive the rename.
        assertTrue(en.getValue("onboarding_purpose").contains("never decides what is true") && zh.getValue("onboarding_purpose").contains("从不判定真假"))
        // settings_about_body is gone (it named Jev); the About page carries "Not fact-checked" (AboutPagesTest).
        assertFalse(en.containsKey("settings_about_body") || en.containsKey("settings_third_party_licenses"))
        // The "not a fact-check, never judges stances" statement moved with the offline text (disclosure_local_body).
        assertTrue(en.getValue("disclosure_local_body").contains("It is not a fact-check") && zh.getValue("disclosure_local_body").contains("这不是事实核查"))
        assertTrue(en.getValue("disclosure_filter_body").contains("best-effort and not guaranteed") && zh.getValue("disclosure_filter_body").contains("无法保证"))
        for (k in listOf("reconsent_needed_note", "reconsent_text")) {
            // Nothing is sent any more, so the re-consent text names reading and keeping only.
            assertTrue("$k names what is kept too", en.getValue(k).contains("reads or keeps") && zh.getValue(k).contains("读取或保存"))
        }
    }

    /**
     * While the phone is locked a nudge shows only "1 reading nudge" /
     * "1 条阅读提醒", whatever the system lock-screen setting, and the whole nudge after unlock (LockScreenNudgeGuard). The
     * guide says exactly that; a scam warning still follows the system setting (answer (7): the app name).
     */
    @Test
    fun lockScreenCopyMatchesTheLockedNudgeForm() {
        val guide = en.getValue("guide_notifications_body")
        assertTrue(guide, guide.contains("While your phone is locked, a nudge shows only “1 nudge”, whatever your lock-screen setting; the whole nudge appears after you unlock."))
        // A scam warning too, as the app name and "Scam risk alert".
        assertTrue(guide, guide.contains("A scam warning shows only “Unbubble · Scam risk alert” while your phone is locked, also whatever your lock-screen setting; the whole warning appears after you unlock (in screen recording mode, once recording runs again: Android may end it when the screen locks)."))
        assertFalse(guide, guide.contains("otherwise Android shows the whole warning there"))
        assertEquals("Scam risk alert", en["alert_public_text"])
        assertEquals("诈骗风险提醒", zh["alert_public_text"])
        assertEquals("Unbubble", en["app_name"])
        assertEquals("戳泡泡", zh["app_name"])
        val zhGuide = zh.getValue("guide_notifications_body")
        assertTrue(zhGuide, zhGuide.contains("手机锁定时，提醒只显示“1 条提醒”，不受锁屏通知设置影响，解锁后才显示完整内容。"))
        assertTrue(zhGuide, zhGuide.contains("诈骗提醒在手机锁定时也只显示“戳泡泡 · 诈骗风险提醒”，同样不受锁屏通知设置影响，解锁后才显示完整提醒（屏幕录制模式下要等录制重新开始：锁屏时 Android 可能会结束录制）。"))
        assertFalse(zhGuide, zhGuide.contains("否则 Android 会在锁屏上显示完整提醒"))
        // No copy still says that a NUDGE follows the system setting on the lock screen.
        for ((k, v) in en) assertFalse("$k: $v", v.contains("otherwise Android shows the whole notification there") || v.contains("only “1 reading nudge” (or the app name for a scam warning)"))
        for ((k, v) in zh) assertFalse("$k: $v", v.contains("否则 Android 会在锁屏上显示完整通知") || v.contains("只显示“1 条阅读提醒”（诈骗提醒显示应用名称）"))
        assertEquals("1 nudge", en["nudge_public_title"])
        assertEquals("1 条提醒", zh["nudge_public_title"])
    }

    /**
     * The v6 consent text: every string is offline-true (no Jev, TypeSafe, relay or ML Kit anywhere), the capture text
     * excludes reading and literature apps, and the consent VERSION is v6 in Kotlin and TypeScript (packages/contracts
     * version.ts + vectors). Drift fails here.
     */
    @Test
    fun consentTextIsOfflineTrueAndMatchesTheVersion() {
        val cloud = Regex("""(?i)\bjev\b|typesafe|\brelay\b|中继|ml kit""")
        for ((k, v) in en) assertFalse("$k still names the cloud era: $v", cloud.containsMatchIn(v))
        for ((k, v) in zh) assertFalse("$k still names the cloud era: $v", cloud.containsMatchIn(v))
        assertTrue(en.getValue("disclosure_capture_body").contains("Reading and literature apps") && zh.getValue("disclosure_capture_body").contains("阅读和文学类 App"))
        assertTrue(en.getValue("a11y_service_description").contains("reading and literature apps are never read"))
        assertTrue(zh.getValue("a11y_service_description").contains("阅读和文学类应用从不被读取"))
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var repo: File? = null
        while (dir != null && repo == null) {
            if (File(dir, "packages/contracts/src/version.ts").isFile) repo = dir
            dir = dir.parentFile
        }
        assumeTrue("repository checkout not found (Android project built in isolation)", repo != null)
        val versionTs = File(repo, "packages/contracts/src/version.ts").readText()
        assertTrue(versionTs.contains("export const CONSENT_POLICY_VERSION = 'consent-2026-11-21.v6';"))
        assertEquals("consent-2026-11-21.v6", com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION)
    }

    @Test
    fun noCopyClaimsVerification() {
        val banned = Regex("""(?i)\bverified\b|fact check passed|fact-check passed|\bguaranteed safe\b|\bconfirmed (true|false|scam)\b""")
        for ((k, v) in en) assertFalse("$k claims verification: $v", banned.containsMatchIn(v))
        for ((k, v) in zh) assertFalse("$k claims verification: $v", v.contains("已核实") || v.contains("经过核查") || v.contains("已验证为真"))
    }

    @Test
    fun riskCopyMatchesTheTypeScriptReference() {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var ts: File? = null
        while (dir != null && ts == null) {
            File(dir, "packages/risk-core/src/scoring/strings.ts").takeIf { it.isFile }?.let { ts = it }
            dir = dir.parentFile
        }
        assumeTrue("scoring/strings.ts not found (Android project built in isolation)", ts != null)
        val source = ts!!.readText().replace("\r\n", "\n")
        // Parse each TS table on its own: since v2.5 strings.ts also holds SIGNAL_LABELS and
        // SELF_QUESTION_TEMPLATES, whose snake_case keys are not reason codes.
        fun table(name: String): Map<String, Pair<String, String>> {
            val start = source.indexOf("export const $name")
            assertTrue("missing $name in strings.ts", start >= 0)
            val end = listOf(source.indexOf("\n});", start), source.indexOf("\n} satisfies", start)).filter { it > start }.minOrNull() ?: -1
            assertTrue("unterminated $name in strings.ts", end > start)
            return Regex("""(\w+):\s*\{\s*'en-US':\s*'([^']*)',\s*'zh-CN':\s*'([^']*)',?\s*\}""")
                .findAll(source.substring(start, end)).associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
        }
        val reasons = table("RISK_REASON_TEMPLATES")
        val ui = table("RISK_UI_STRINGS")
        // Exactly one template per ReasonCode, each with an en + zh resource.
        val reasonCodes = ReasonCode.entries.map { it.wireName() }
        assertEquals("one reason template per ReasonCode", reasonCodes.toSet(), reasons.keys)
        assertEquals("expected all ${reasonCodes.size} reason templates", reasonCodes.size, reasons.size)
        // action_check_on_device (was action_analyze_with_jev) no longer mirrors the dead TS template "Analyze with Jev" (the button says "Check on
        // this phone"; the product has no Jev), so it is not in this mapping.
        val mapping = mapOf(
            "potentiallyMisleadingHeadline" to "headline_potentially_misleading",
            "possibleScamHeadline" to "headline_possible_scam",
            "noIndependentFactCheck" to "result_no_fact_check",
            "analyzeThisContent" to "manual_title",
            "notAnalyzedNoText" to "result_not_analyzed_no_text",
        )
        for ((tsKey, resKey) in mapping) {
            val (e, z) = ui[tsKey] ?: error("missing $tsKey in RISK_UI_STRINGS")
            assertEquals("en $resKey", e, en[resKey])
            assertEquals("zh $resKey", z, zh[resKey])
        }
        for ((code, copy) in reasons) {
            assertEquals("en reason_$code", copy.first, en["reason_$code"])
            assertEquals("zh reason_$code", copy.second, zh["reason_$code"])
        }
    }
}
