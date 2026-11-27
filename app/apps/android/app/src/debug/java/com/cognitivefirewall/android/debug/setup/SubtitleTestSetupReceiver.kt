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
import com.cognitivefirewall.android.data.DataStoreGrantPersistence
import com.cognitivefirewall.android.data.protectionPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * DUMP-protected by the debug manifest, like SUBTITLE_ARM. Writes a fixture while disconnected; the caller must
 * restart the process, then enable the real OS service. Does not alter onboarding or manufacture a live session.
 */
class SubtitleTestSetupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BuildConfig.APPLICATION_ID + ".debug.SUBTITLE_TEST_SETUP") return
        if (intent.getStringExtra("cmd")?.startsWith("product_") == true && intent.getStringExtra("cmd") != "product_prepare") {
            try {
                when (intent.getStringExtra("cmd")) {
                    "product_start" -> {
                        check(BuildConfig.SUBTITLE_OCR_ENABLED)
                        Class.forName("ai.onnxruntime.OrtEnvironment", false, context.classLoader)
                        val appGraph = (context.applicationContext as CfApplication).graph
                        check(appGraph.captureFeatures.value.videoSubtitles && appGraph.pipeline.automaticAnalysisAvailable)
                        check(appGraph.controller.gates().canAutoAnalyze)
                        ProductCaptureTrace.start(context, intent.getStringExtra("run").orEmpty())
                    }
                    "product_mark" -> ProductCaptureTrace.mark(intent.getStringExtra("screen").orEmpty(), intent.getStringExtra("phase").orEmpty())
                    "product_stop" -> ProductCaptureTrace.stop()
                    else -> error("invalid control")
                }
                resultData = "product_ok"
            } catch (_: Exception) { resultData = "product_failed"; resultCode = 1 }
            return
        }
        val pending = goAsync()
        val graph = (context.applicationContext as CfApplication).graph
        graph.appScope.launch {
            try {
                withTimeout(7_000) {
                    graph.controller.state.first { it.booted }
                    graph.grantStore.loaded.first { it }
                    check(!graph.accessibilityState.isServiceConnected()) { "disconnect service before setup" }
                    val settings = SubtitleTestSettings.protection()
                    val grants = SubtitleTestSettings.grants(
                        IsoTime.formatMillis(System.currentTimeMillis()), graph.selectiveConfig(),
                    )
                    // Synchronous persistence, before am broadcast completes; a restart loads only these grants.
                    DataStoreGrantPersistence(context).save(grants, emptyList())
                    graph.settingsStore.save(settings)
                    if (intent.getStringExtra("cmd") == "product_prepare") {
                        graph.settingsStore.set(graph.settingsStore.features.value.copy(method = com.cognitivefirewall.android.app.CaptureMethod.READING_COMPANION, videoSubtitles = true,
                            videoConsentVersion = com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION))
                    }
                    graph.settingsStore.setNudgePreferences(DEFAULT_NUDGE_PREFERENCES)
                    graph.settingsStore.setSetupStep(null)
                    context.protectionPrefs.edit {
                        it.remove(stringPreferencesKey("setup_step"))
                        if (intent.getStringExtra("cmd") == "product_prepare")
                            it.remove(stringPreferencesKey(com.cognitivefirewall.android.data.VideoResultCodec.STORE_KEY))
                    }
                    File(context.noBackupFilesDir, "subtitle-test-setup.txt").writeText(
                        "source=${SubtitleTestSettings.SOURCE}\nconsent_policy_version=${settings.disclosureAcceptedVersion}\n",
                    )
                    pending.setResult(0, "test_setup restart_required", null)
                }
            } catch (_: Exception) {
                pending.setResult(1, "test_setup failed (service must be disconnected)", null)
            } finally {
                pending.finish()
            }
        }
    }
}
