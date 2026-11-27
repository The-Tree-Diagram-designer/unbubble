package com.cognitivefirewall.android.debug.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.freetier.law.LawEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shell-only (DUMP permission) control of the reminder screens' SAMPLE data, debug builds only:
 *   am broadcast -n app.unbubble/com.cognitivefirewall.android.debug.reminder.ReminderSampleReceiver -a app.unbubble.debug.REMINDER_SAMPLES \
 *     --es cmd load --es lang zh|en          put the invented sample posts (SampleReminders) into the reminder record
 *     --es cmd manual_card --es v <case>     open the manual result card with SYNTHETIC verdicts (ManualCardSampleActivity;
 *                                            the app must be in the foreground; cases listed there)
 *     --es cmd load_lookups --es lang zh|en  add the extra look-up samples (T1n, T2, T4, T5, T6, located incidental level 5)
 *     --es cmd deliver --es lang zh|en --es post <id> [--el hold <ms>]   deliver one sample post as the core would (optionally held)
 *     --es cmd digest                        post today's digest notification now (if there is anything to count)
 *     --es cmd clear                         delete the whole reminder record
 *     --es cmd fake_read --es lang zh|en [--es v <FakeStudentModel sample>]   run the REAL reading flow on an invented post with
 *                                            the FAKE student (FakeReading) and deliver what comes out
 *     --es cmd fake_read --es mode live [--es v <sample>]   put the FAKE student on the REAL read path (accessibility
 *                                            service -> coordinator -> reading flow) until `--es mode off`; results are sample posts
 *     --es cmd fake_read --es mode off       take the FAKE student off the real read path again
 *     --es cmd reading_stats                 counts only: the reading flow's counters, the record size, held notifications
 *     --es cmd picker_demo --es v on|off     add / remove three invented reading-app rows in the app picker (DemoInstalledApps)
 *     --es cmd secure --es v review|on       `review` lets the reminder screens be screenshotted (wording review on the
 *                                            emulator; FLAG_SECURE is applied the next time a screen opens), `on` restores it
 *     --es cmd model_status                  the on-device model state (state, layers, failure check name; no text)
 *     --es cmd model_read --es lang zh|en [--ez deliver true]   the REAL reading flow on the invented post with the BUNDLED model's
 *                                            real chain (copy + load on first use, then split -> layer 1 -> FWD-1 -> layer 2 -> law);
 *                                            counts and milliseconds only; delivered to the reminder screens only with deliver=true
 *     --es cmd rehearsal --es v on|off       drop-in rehearsal: let this debug build load a FAKE bundle (results labelled fake)
 * Sample and fake posts are marked sample = true; nothing here reads anything on screen. The broadcast result carries counts only.
 */
class ReminderSampleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BuildConfig.APPLICATION_ID + ".debug.REMINDER_SAMPLES") return
        val graph = (context.applicationContext as CfApplication).graph
        val lang = if (intent.getStringExtra("lang") == "zh") "zh" else "en"
        val cmd = intent.getStringExtra("cmd")
        val value = intent.getStringExtra("v")
        val postId = intent.getStringExtra("post")?.takeIf { ID.matches(it) }
        val pending = goAsync()
        graph.appScope.launch {
            try {
                pending.resultData = withTimeoutOrNull(if (cmd == "model_read") MODEL_BUDGET_MS else BUDGET_MS) {
                    graph.reminderRecords.load()
                    graph.reminderSettings.load()
                    when (cmd) {
                        "load" -> {
                            val posts = SampleReminders.posts(lang, System.currentTimeMillis())
                            posts.forEach { graph.reminderRecords.add(it) }
                            "reminder_samples loaded ${posts.size} posts"
                        }
                        "manual_card" -> {
                            // Debug wording review: the manual result card from SYNTHETIC verdicts (ManualCardSampleActivity).
                            val case = value?.takeIf { com.cognitivefirewall.android.debug.manual.ManualCardSampleActivity.CASE.matches(it) } ?: "all"
                            context.startActivity(
                                android.content.Intent(context, com.cognitivefirewall.android.debug.manual.ManualCardSampleActivity::class.java)
                                    .putExtra(com.cognitivefirewall.android.debug.manual.ManualCardSampleActivity.EXTRA_CASE, case)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK),
                            )
                            "reminder_samples manual_card $case"
                        }
                        "load_lookups" -> {
                            val posts = SampleReminders.extraPosts(lang, System.currentTimeMillis())
                            posts.forEach { graph.reminderRecords.add(it) }
                            "reminder_samples loaded ${posts.size} look-up posts"
                        }
                        "deliver" -> {
                            val now = System.currentTimeMillis()
                            val post = (SampleReminders.posts(lang, now) + SampleReminders.extraPosts(lang, now)).firstOrNull { it.id == postId }
                            if (post == null) "reminder_samples unknown post" else "reminder_samples delivered ${graph.deliverReminder(post, intent.getLongExtra("hold", 0L))}"
                        }
                        "digest" -> "reminder_samples digest posted=${graph.postDailyDigestNow()}"
                        "clear" -> { graph.reminderRecords.clear(); "reminder_samples cleared" }
                        "fake_read" -> when (intent.getStringExtra("mode")) {
                            "live", "off" -> {
                                val live = intent.getStringExtra("mode") == "live"
                                com.cognitivefirewall.android.platform.ondevice.FakeReadingSwitch.set(context, live, value?.takeIf { ID.matches(it) })
                                graph.invalidateReadingModel()
                                "reading_flow fake_live=$live ready=${graph.readingModelStatus().ready}"
                            }
                            else -> fakeRead(context, graph, lang, value)
                        }
                        "reading_stats" -> readingStats(graph)
                        "picker_demo" -> {
                            DemoInstalledApps.set(value == "on")
                            graph.installedApps.refresh()
                            "reminder_samples picker_demo ${value == "on"}"
                        }
                        "secure" -> {
                            com.cognitivefirewall.android.ui.components.SecureScreens.screenshotsForReview = value == "review"
                            "reminder_samples secure screenshots_for_review=${value == "review"}"
                        }
                        "model_status" -> modelStatus(context)
                        "model_read" -> modelRead(context, graph, lang, intent.getBooleanExtra("deliver", false))
                        "rehearsal" -> {
                            com.cognitivefirewall.android.platform.ondevice.RehearsalSwitch.set(context, value == "on")
                            graph.invalidateReadingModel()
                            "reminder_samples rehearsal=${value == "on"} " + modelStatus(context)
                        }
                        else -> "reminder_samples: cmd load|load_lookups|manual_card|deliver|digest|clear|fake_read|reading_stats|picker_demo|secure|model_status|model_read|rehearsal"
                    }
                } ?: "reminder_samples timeout"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                pending.resultData = "reminder_samples failed ${e.javaClass.simpleName}"
            } finally {
                pending.finish()
            }
        }
    }

    /** FAKE: the invented post through the real reading flow, then the same delivery a real read will use. Counts only. */
    private suspend fun fakeRead(context: Context, graph: com.cognitivefirewall.android.app.AppGraph, lang: String, sample: String?): String {
        val name = sample?.takeIf { ID.matches(it) } ?: FakeReading.DEFAULT_SAMPLE
        val pack = context.assets.open("freetier/" + LawEngine.LAUNCH_LAW_PACK).bufferedReader().use { it.readText() }
        val now = System.currentTimeMillis()
        val posts = FakeReading.run(pack, lang, "org.example.cfdemo.feed", if (lang == "zh") "示例信息流" else "Demo feed", "dbg" + java.lang.Long.toString(now, 36) + "s", now, name)
        val shown = posts.mapNotNull { it.post }
        val outcomes = shown.map { graph.deliverReminder(it) }
        val dropped = posts.flatMap { it.dropped.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        return "reminder_samples fake_read sample=$name posts=${shown.size} items=${shown.sumOf { it.claims.size }} scamWarning=${posts.count { it.scamWarning }} dropped=$dropped delivered=$outcomes"
    }

    private fun modelStatus(context: Context): String {
        val rt = com.cognitivefirewall.android.platform.ondevice.FreeTierBinding.studentRuntime(context)
        val b = rt as? com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime
        val s = rt.status()
        return "model_status state=${s.state} layers=${s.layers} ready=${s.ready} loaded=${b?.runtime != null} " +
            "mode=${b?.runtime?.status?.mode} reason=${b?.runtime?.status?.reason} failure=${b?.failureDetail} " +
            "rehearsal=${com.cognitivefirewall.android.platform.ondevice.RehearsalSwitch.on(context)}"
    }

    /** The invented post through the real reading flow with the BUNDLED model (not the FAKE student). Counts and ms only. */
    private suspend fun modelRead(context: Context, graph: com.cognitivefirewall.android.app.AppGraph, lang: String, deliver: Boolean): String {
        val rt = com.cognitivefirewall.android.platform.ondevice.FreeTierBinding.studentRuntime(context)
        val t0 = android.os.SystemClock.elapsedRealtime()
        val parts = rt.open() ?: return "reminder_samples model_read not_ready " + modelStatus(context)
        val openMs = android.os.SystemClock.elapsedRealtime() - t0
        val pack = context.assets.open("freetier/" + LawEngine.LAUNCH_LAW_PACK).bufferedReader().use { it.readText() }
        val now = System.currentTimeMillis()
        val t1 = android.os.SystemClock.elapsedRealtime()
        val posts = FakeReading.run(pack, lang, "org.example.cfdemo.feed", if (lang == "zh") "示例信息流" else "Demo feed", "dbg" + java.lang.Long.toString(now, 36) + "m", now, realAnalyzer = parts.analyzer)
        val readMs = android.os.SystemClock.elapsedRealtime() - t1
        val shown = posts.mapNotNull { it.post }
        val outcomes = if (deliver) shown.map { graph.deliverReminder(it) } else emptyList()
        val dropped = posts.flatMap { it.dropped.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        val stats = (rt as? com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime)?.runtime?.stats?.snapshot().orEmpty()
            .filterKeys { it in setOf("units", "l1_runs", "l2_forwarded", "l2_runs", "l2_used", "l2_skipped_memory", "l2_mode_off", "tokens_l1", "tokens_l2") }
        return "reminder_samples model_read model=${parts.modelId} fake=${parts.fake} open_ms=$openMs read_ms=$readMs posts=${shown.size} " +
            "items=${shown.sumOf { it.claims.size }} scamWarning=${posts.count { it.scamWarning }} dropped=$dropped delivered=$outcomes stats=$stats"
    }

    /** Numbers only: what the real read path did (no text, no app ids). */
    private fun readingStats(graph: com.cognitivefirewall.android.app.AppGraph): String {
        val c = graph.readingFlow.current?.counters?.snapshot().orEmpty().filterValues { it > 0 }
        val p = graph.pipeline.counters().filterKeys { it.startsWith("reading_") }.filterValues { it > 0 }
        val posts = graph.reminderRecords.posts.value
        return "reading_stats ready=${graph.readingModelStatus().ready} built=${graph.readingFlow.current != null} " +
            "seen=${graph.readingFlow.current?.seen?.size ?: -1} delivered_keys=${graph.readingFlow.current?.deliveredKeys()?.size ?: -1} " +
            "record_posts=${posts.size} reading_posts=${posts.count { it.id.startsWith("rd_") }} held=${graph.reminderHolds.heldCount} " +
            "coordinator=$p flow=$c"
    }

    private companion object {
        const val BUDGET_MS = 8_000L
        /** model_read may copy (~0.75 GB) and load the model on first use; stays under the 60 s background-broadcast limit. */
        const val MODEL_BUDGET_MS = 50_000L
        val ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
