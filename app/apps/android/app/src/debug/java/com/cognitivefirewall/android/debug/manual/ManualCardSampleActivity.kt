package com.cognitivefirewall.android.debug.manual

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.IncidentalSentence
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.ui.CfViewModels
import com.cognitivefirewall.android.ui.manual.Limitation
import com.cognitivefirewall.android.ui.manual.ManualAnalysisScreen
import com.cognitivefirewall.android.ui.manual.ManualAnalysisViewModel
import com.cognitivefirewall.android.ui.manual.ManualJudgment
import com.cognitivefirewall.android.ui.manual.ManualResultUi
import com.cognitivefirewall.android.ui.manual.ManualUiState
import com.cognitivefirewall.android.ui.manual.ManualVerdict
import com.cognitivefirewall.android.ui.manual.manualVerdictUiOf
import com.cognitivefirewall.android.ui.reminder.ClaimJudgment
import com.cognitivefirewall.android.ui.reminder.LawReminderMapper
import com.cognitivefirewall.android.ui.reminder.LookUpLauncher
import com.cognitivefirewall.android.ui.reminder.ReminderViewModel
import com.cognitivefirewall.android.ui.reminder.lookUpSearch
import com.cognitivefirewall.android.ui.theme.CfTheme

/**
 * DEBUG BUILDS ONLY (src/debug; neither the class nor its manifest entry exists in release). Wording review:
 * the real "Analyze This Content" screen with a SYNTHETIC result card. The fake student's results are never shown as manual
 * analysis (ManualVerdictCapture drops them), so the card's states cannot be reached by analysing text with the stand-in model;
 * this activity builds a [ManualJudgment] from invented verdicts and passes it through the real mapping ([manualVerdictUiOf]).
 * The input box shows an invented example text; nothing is analysed, stored or logged. A banner says it is a debug sample.
 *
 * Not exported: opened only by the shell-only debug receiver while the app is in the foreground
 *   am broadcast -n app.unbubble/com.cognitivefirewall.android.debug.reminder.ReminderSampleReceiver -a app.unbubble.debug.REMINDER_SAMPLES \
 *     --es cmd manual_card --es v <case>
 *   <case> = located | a | b | b_lookup | b_both | c | all | nothing | not_judged | scam | lk_located | lk_t6 | lk_unlocated | lk_clue
 */
class ManualCardSampleActivity : ComponentActivity() {
    private val graph get() = (application as CfApplication).graph
    private val provider: ViewModelProvider by lazy { ViewModelProvider(this, CfViewModels.factory(graph)) }
    private val vm: ManualAnalysisViewModel by lazy { provider[ManualAnalysisViewModel::class.java] }
    private val reminderVm: ReminderViewModel by lazy { provider[ReminderViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val case = intent.getStringExtra(EXTRA_CASE)?.takeIf { CASE.matches(it) } ?: "all"
        val zh = resources.configuration.locales[0].language == "zh"
        val sample = Samples(zh)
        val state = ManualUiState(text = sample.body, result = sample.result(case))
        setContent {
            CfTheme {
                val reminderState by reminderVm.state.collectAsStateWithLifecycle()
                val lookUp = LookUpLauncher { _, _, _ -> }
                // The background fills the whole window (behind the status and navigation bars); only the content is inset.
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                        Text(
                            if (zh) "调试预览（合成示例，不是真实分析）：$case" else "Debug preview (synthetic sample, not a real analysis): $case",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF3F51B5))
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                        ManualAnalysisScreen(
                            vm, state, onChooseImage = {},
                            search = lookUpSearch(reminderVm, reminderState, lookUp),
                            // Show the "How it decides" link in the preview (the guide page itself opens from the app).
                            onHowItDecides = {},
                        )
                    }
                }
            }
        }
    }

    /** Invented sentences only (a fictional town); no real person, post or record. */
    private class Samples(private val zh: Boolean) {
        val s1 = if (zh) "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。" else "A notice from the fictional town of Bluestone says the water mill will run only six hours a day from next month."
        val s2 = if (zh) "据说镇医院已经开始用这种草药代替降压药。" else "Word is the town clinic has already swapped blood pressure pills for this herb."
        val s3 = if (zh) "镇议会上周已经投票取消了所有渡船补贴。" else "The town council voted last week to end all ferry subsidies."
        val body = listOf(s1, s2, s3).joinToString(if (zh) "" else " ")

        private fun at(s: String, index: Int): SentencePosition {
            val i = body.indexOf(s)
            return SentencePosition(index, "s%02d".format(index), i, i + s.length, false)
        }

        private fun lost(index: Int) = SentencePosition(index, "s%02d".format(index), -1, -1, false)

        private fun nudge(s: String?, idx: Int, claim: Int, impact: String, f7: String = "L_none", f2: String = "asserts_own", level: Int = 5) =
            ClaimVerdict(
                ClaimVerdictKind.NUDGE, claim, 3, ClaimScope.MAIN_CLAIM, if (s != null) at(s, idx) else lost(idx), s, level, "nudge.unsourced_claim", null, true, claim == 0,
                impact = impact, f2 = f2, f7 = f7, f8 = "not_specific", f9 = "none",
            )

        private fun trace(s: String?, idx: Int, claim: Int, f8: String, lead: SearchLead, impact: String = "act_on_rules_or_vote") =
            ClaimVerdict(
                ClaimVerdictKind.NEEDS_TRACE, claim, 3, ClaimScope.MAIN_CLAIM, if (s != null) at(s, idx) else lost(idx), s, 4, "trace.public_record", lead, true, false,
                impact = impact, f2 = "asserts_own", f7 = "L_none", f8 = f8, f9 = "none",
            )

        private val incidental = ClaimVerdict(
            ClaimVerdictKind.NUDGE, 0, 3, ClaimScope.INCIDENTAL_SENTENCE, null, null, 5, "nudge.incidental_level5", null, true, false,
            impact = "ordinary_choice", incidentalSentence = IncidentalSentence.NOT_LOCATED,
        )
        private val scamWarning = ClaimVerdict(ClaimVerdictKind.SCAM_WARNING, null, 1, ClaimScope.POST, null, null, null, "scam.warning", null, null, false)
        private val scamVerify = ClaimVerdict(ClaimVerdictKind.SCAM_VERIFY, null, 1, ClaimScope.POST, null, null, null, "scam.verify", SearchLead.PUBLIC_CHANNEL, null, false)

        private val limits = listOf(Limitation.SUBMITTED_TEXT_ONLY)

        private fun card(post: String?, vararg v: ClaimVerdict): ManualResultUi =
            manualVerdictUiOf(ManualJudgment(post, v.toList()), limits, System.currentTimeMillis(), postId = "debug_preview")

        fun result(case: String): ManualResultUi = when (case) {
            "located" -> card("nudge", nudge(s2, 2, 1, "med_drugs", f7 = "L_hearsay"), trace(s3, 3, 2, "public_record_expected", SearchLead.PUBLIC_RECORD))
            "a" -> card("scam_verify", scamVerify)
            "b" -> card("nudge", nudge(null, 2, 1, "med_drugs"))
            "b_lookup" -> card("needs_trace", trace(null, 3, 2, "public_record_expected", SearchLead.PUBLIC_RECORD))
            "b_both" -> card("nudge", nudge(null, 2, 1, "med_drugs"), trace(null, 3, 2, "public_record_expected", SearchLead.PUBLIC_RECORD))
            "c" -> card("nudge", incidental)
            "all" -> card(
                "nudge",
                nudge(s2, 2, 0, "med_drugs", f7 = "L_hearsay"),
                trace(s3, 3, 1, "public_record_expected", SearchLead.PUBLIC_RECORD),
                nudge(null, 1, 2, "hostility", level = 4),
                trace(null, 1, 2, "named_primary_source", SearchLead.NAMED_SOURCE),
                incidental,
                scamVerify,
            )
            "nothing" -> card("no_nudge")
            "not_judged" -> card("not_judged")
            "scam" -> card("scam_warning", scamWarning, nudge(s2, 2, 1, "med_drugs"))
            // Look-up lines through the real mapping. Located: T1n (named source, no clue), T3 (public record), T5 (who posted it).
            "lk_located" -> card(
                "needs_trace",
                trace(s1, 1, 0, "named_primary_source", SearchLead.NAMED_SOURCE),
                trace(s3, 3, 1, "public_record_expected", SearchLead.PUBLIC_RECORD),
                trace(s2, 2, 2, "attribution_doubt", SearchLead.ATTRIBUTION),
            )
            // T6 (quotes part of a document) located and unlocated.
            "lk_t6" -> card(
                "needs_trace",
                trace(s1, 1, 0, "named_primary_source", SearchLead.SHOWN_ORIGINAL),
                trace(null, 3, 1, "named_primary_source", SearchLead.SHOWN_ORIGINAL),
            )
            // Unlocated ("this claim" set): T1n, T3, T5.
            "lk_unlocated" -> card(
                "needs_trace",
                trace(null, 1, 0, "named_primary_source", SearchLead.NAMED_SOURCE),
                trace(null, 3, 1, "public_record_expected", SearchLead.PUBLIC_RECORD),
                trace(null, 2, 2, "attribution_doubt", SearchLead.ATTRIBUTION),
            )
            // Unlocated items WITH a clue (T1 / T2 / T4 need one; the reading flow carries no clue, so this one is built from
            // the UI mapper directly): shows the claim-worded T1 / T2 / T4 lines and the "Look it up" box.
            "lk_clue" -> {
                fun u(i: Int, f7: String, f8: String, clue: String, report: Boolean = false) = LawReminderMapper.unlocatedItem(
                    ClaimJudgment("needs_trace", "", null, i, 4, "act_on_rules_or_vote", f2 = "asserts_own", f7 = f7, f8 = f8, f9 = "none", clue = clue, clueIsReport = report),
                    "debug_u$i",
                )!!
                val clueDoc = if (zh) "《青石镇水车管理办法》" else "the Bluestone Mill Rules"
                ManualResultUi.Verdict(
                    ManualVerdict.ITEMS, null, limits,
                    unlocated = listOf(
                        u(0, "L_none", "named_primary_source", clueDoc),
                        u(1, "L_none", "named_primary_source", if (zh) "青石镇日报" else "the Bluestone Daily", report = true),
                        u(2, "L_unseen_media", "not_specific", if (zh) "镇广场的监控录像" else "the square's camera footage"),
                    ),
                )
            }
            else -> card("nudge")
        }

    }

    companion object {
        const val EXTRA_CASE = "case"
        val CASE = Regex("[a-z0-9_]{1,24}")
    }
}
