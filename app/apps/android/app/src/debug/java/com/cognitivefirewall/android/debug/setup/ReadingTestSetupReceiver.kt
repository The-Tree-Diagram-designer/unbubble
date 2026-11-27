package com.cognitivefirewall.android.debug.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.platform.experiment.ReadingTraceBinding
import com.cognitivefirewall.android.data.DataStoreGrantPersistence
import com.cognitivefirewall.android.data.protectionPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Shell-only disposable fixture. No fabricated OS session. There is no relay to enroll with; "status" reports the
 * pipeline's automaticAnalysisAvailable as bit 3.
 */
class ReadingTestSetupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BuildConfig.APPLICATION_ID + ".debug.READING_TEST_SETUP") return
        val pending = goAsync()
        val graph = (context.applicationContext as CfApplication).graph
        // `--es app <package>` grants that app instead of the testbed (e.g. a browser for the real read path check).
        val target = intent.getStringExtra("app")?.takeIf { com.cognitivefirewall.android.core.gating.isWellFormedPackageName(it) } ?: SubtitleTestSettings.TESTBED
        graph.appScope.launch {
            try {
                withTimeout(7_000) {
                    graph.controller.state.first { it.booted }
                    graph.grantStore.loaded.first { it }
                    if (intent.getStringExtra("cmd") == "diagnostics") {
                        ReadingTraceBinding.beginDiagnostics(intent.getLongExtra("run", 0))
                        pending.setResult(0, "reading_setup diagnostic_ready", null)
                    } else if (intent.getStringExtra("cmd") == "status") {
                        val snapshot = graph.controller.snapshot
                        val grants = graph.grantStore.grants.value
                        val status = resolveGrantStatus(target, grants,
                            System.currentTimeMillis(), graph.selectiveConfig()).status
                        val checks = listOf(
                            graph.accessibilityState.isServiceConnected(),
                            snapshot.session.state == CaptureSessionState.ACTIVE &&
                                snapshot.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY,
                            graph.controller.gates().canAutoAnalyze,
                            graph.pipeline.automaticAnalysisAvailable,
                            status == AppGrantStatus.ALLOWED,
                            snapshot.selectiveApps,
                            grants.keys == setOf(target),
                        )
                        ReadingTraceBinding.diagnostic(1, checks.withIndex().fold(0L) { mask, check ->
                            if (check.value) mask or (1L shl check.index) else mask
                        })
                        ReadingTraceBinding.diagnostic(12, status.ordinal.toLong())
                        val ready = checks.all { it }
                        pending.setResult(if (ready) 0 else 1, if (ready) "reading_setup ready" else "reading_setup waiting", null)
                    } else {
                        check(!graph.accessibilityState.isServiceConnected())
                        DataStoreGrantPersistence(context).save(
                            ReadingTestSettings.grants(IsoTime.formatMillis(System.currentTimeMillis()), graph.selectiveConfig(), target),
                            emptyList(),
                        )
                        graph.settingsStore.save(ReadingTestSettings.protection())
                        graph.settingsStore.setNudgePreferences(DEFAULT_NUDGE_PREFERENCES)
                        graph.settingsStore.setPopUpNudges(false)
                        // `--es step <OnboardingStep name>` leaves setup at that step (to check one step's screen).
                        val step = intent.getStringExtra("step")?.takeIf { it.matches(Regex("[A-Z_]{3,32}")) }
                        graph.settingsStore.setSetupStep(step)
                        if (step == null) context.protectionPrefs.edit { it.remove(stringPreferencesKey("setup_step")) }
                        pending.setResult(0, "reading_setup restart_required", null)
                    }
                }
            } catch (_: Exception) {
                ReadingTraceBinding.diagnostic(20, 1)
                pending.setResult(1, "reading_setup failed", null)
            } finally {
                pending.finish()
            }
        }
    }
}
