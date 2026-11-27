package com.cognitivefirewall.android.platform.ondevice

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.edit
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.freetier.PowerState
import com.cognitivefirewall.android.debug.freetier.FreeTierAssets
import com.cognitivefirewall.android.freetier.AnalysisTier
import com.cognitivefirewall.android.freetier.OnDeviceAnalyzer
import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.SentenceEncoder

/**
 * Debug builds only (release has its own file).
 *
 * READING FLOW (the default automatic path): the student runtime ([studentRuntime]: the runtime on the model bundled in the
 * APK, BundledStudentRuntime) when it is ready, or —
 * only after the shell-only debug command `cmd fake_read --es mode live` (ReminderSampleReceiver) — the FAKE student
 * (FakeStudentModel: it does not read the text; every result is marked sample = true and labelled on every screen). Off by
 * default: a fresh debug install reads nothing automatically until a model is there or the fake is switched on.
 *
 * SINGLE-CLAIM TIER (kept for the legacy caption / video-subtitle experiments and the bench): the model is
 * installed by the developer into app-private storage; the tier is switched with the shell-only FreeTierBenchReceiver
 * (`cmd tier`).
 */
internal object FreeTierBinding {
    fun installed(context: Context): Boolean = FreeTierAssets.modelFile(context)?.isFile == true
    fun analyzer(context: Context): OnDeviceAnalyzer? = FreeTierAssets.analyzer(context)
    fun tier(context: Context): AnalysisTier = FreeTierAssets.tier(context)

    /** Battery Saver, level and charging, read when a post qualifies (a sticky broadcast read; no receiver kept). */
    fun power(context: Context): PowerState? = try {
        val pm = context.getSystemService(PowerManager::class.java)
        val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1; val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        PowerState(pm?.isPowerSaveMode == true, if (level >= 0 && scale > 0) level * 100 / scale else -1, plugged)
    } catch (e: RuntimeException) { null }

    // ---- reading flow ----

    /**
     * The two-layer runtime on the bundled model files (the same object in the release file) — or, only after the shell-only
     * `cmd rehearsal --es v on` (ReminderSampleReceiver), a separate runtime that also loads the drop-in REHEARSAL bundle
     * (FAKE random-weight students, tools/dev/android/drop-in-model.sh --allow-fake); its results are labelled fake.
     */
    fun studentRuntime(context: Context): StudentRuntime =
        if (RehearsalSwitch.on(context)) RehearsalSwitch.runtime(context) else BundledStudentRuntime.get(context)

    fun readingModelStatus(context: Context): StudentRuntimeStatus =
        if (FakeReadingSwitch.on(context)) StudentRuntimeStatus(StudentRuntimeStatus.State.READY, layers = 1) else studentRuntime(context).status()

    fun readingModelReady(context: Context): Boolean = readingModelStatus(context).ready

    /** The reading flow's analyzer: the FAKE student when switched on, else the runtime's; null = not ready. */
    fun readingAnalyzer(context: Context): UnitAnalyzer? {
        if (FakeReadingSwitch.on(context)) {
            val law = ReadingAnalyzers.lawProgram(context)
            val spec = MultiClaimSpec.fromLawPack(law.pack)
            val fake = FakeStudentModel(spec).let { m -> FakeReadingSwitch.sample(context)?.takeIf { it in m.names }?.let(m::with) ?: m }
            return OnDeviceUnitAnalyzer(MultiClaimDecoder(spec, law), SentenceEncoder { FakeStudentModel.encode(it) }, fake)
        }
        return studentRuntime(context).open()?.analyzer
    }
}

/** Debug only: the shell-only switch that puts the FAKE student on the real read path (ReminderSampleReceiver `fake_read`). */
internal object FakeReadingSwitch {
    private const val PREFS = "freetier_debug"

    fun on(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("fake_reading", false)

    fun sample(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("fake_sample", null)

    fun set(context: Context, on: Boolean, sample: String?) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
        putBoolean("fake_reading", on)
        if (sample == null) remove("fake_sample") else putString("fake_sample", sample)
    }
}

/**
 * Debug only: lets the debug build load a FAKE rehearsal bundle on the real read path (drop-in rehearsal; ReminderSampleReceiver
 * `rehearsal`). Off by default; the runtime is a separate instance (BundledStudentRuntime.create with allowFakeStudent), so the
 * process-wide one keeps refusing FAKE students. Release builds have no such switch.
 */
internal object RehearsalSwitch {
    private const val PREFS = "freetier_debug"
    @Volatile private var rt: BundledStudentRuntime? = null

    fun on(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("rehearsal_bundle", false)

    fun set(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean("rehearsal_bundle", on) }

    fun runtime(context: Context): BundledStudentRuntime = rt ?: synchronized(this) {
        rt ?: BundledStudentRuntime.create(context, allowFakeStudent = true).also { rt = it }
    }
}
