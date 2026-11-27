package com.cognitivefirewall.android.debug.freetier

import android.content.Context
import androidx.core.content.edit
import com.cognitivefirewall.android.freetier.AnalysisTier
import com.cognitivefirewall.android.freetier.FreeTierAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.model.StudentManifest
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import java.io.File
import java.security.MessageDigest

/**
 * Debug builds only: loads the free tier once per process. Law pack and manifest from assets/freetier; tokenizer from the
 * debug assets; the ONNX model from app-private storage (files/freetier/<manifest model file>), checked against the
 * manifest's sha256 before the first session is created.
 */
object FreeTierAssets {
    private const val PREFS = "freetier_debug"
    @Volatile private var loaded: Loaded? = null

    class Loaded(val manifest: StudentManifest, val law: LawEngine, val tokenizer: MmBertTokenizer, val runner: OrtStudentRunner, val analyzer: FreeTierAnalyzer, val timings: Map<String, Long>)

    @Volatile private var manifestCache: StudentManifest? = null
    fun manifest(context: Context): StudentManifest = manifestCache ?: StudentManifest.parse(context.assets.open("freetier/student-manifest.json").use { it.readBytes().toString(Charsets.UTF_8) }).also { manifestCache = it }

    fun modelFile(context: Context): File? = try { File(File(context.filesDir, "freetier"), manifest(context).modelFile) } catch (e: Exception) { null }

    fun tier(context: Context): AnalysisTier =
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on_device", false)) AnalysisTier.ON_DEVICE else AnalysisTier.NONE

    fun setTier(context: Context, onDevice: Boolean) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean("on_device", onDevice) }

    /** Gate settings for the app path (token cap, idle unload); FreeTierGateConfig defaults. */
    var gateConfig = com.cognitivefirewall.android.freetier.FreeTierGateConfig()
    @Volatile private var lastUse = 0L
    private val idleTimer = java.util.Timer("freetier-idle", true)
    @Volatile private var idleArmed = false

    /** The analyzer for the app path: loaded on first use, unloaded after gateConfig.idleUnloadMs without a run. */
    fun analyzer(context: Context): com.cognitivefirewall.android.freetier.OnDeviceAnalyzer? {
        val l = load(context, maxLen = gateConfig.maxTokens) ?: return null
        lastUse = System.currentTimeMillis(); armIdle()
        return com.cognitivefirewall.android.freetier.OnDeviceAnalyzer { text, lang -> lastUse = System.currentTimeMillis(); l.analyzer.analyze(text, lang) }
    }

    @Synchronized private fun armIdle() {
        val idle = gateConfig.idleUnloadMs
        if (idle <= 0 || idleArmed) return
        idleArmed = true
        idleTimer.schedule(object : java.util.TimerTask() {
            override fun run() {
                synchronized(this@FreeTierAssets) {
                    idleArmed = false
                    if (loaded == null) return
                    if (System.currentTimeMillis() - lastUse >= idle) unload() else armIdle()
                }
            }
        }, idle)
    }

    @Synchronized
    fun load(context: Context, ort: OrtConfig = OrtConfig(), verify: Boolean = true, modelOverride: String? = null, maxLen: Int? = null): Loaded? {
        loaded?.let { return it }
        val t = LinkedHashMap<String, Long>()
        var t0 = System.nanoTime()
        val manifest = manifest(context)
        val law = LawEngine.load(LawPack.parse(context.assets.open("freetier/${manifest.lawPack}").use { it.readBytes().toString(Charsets.UTF_8) }))
        t["law_ms"] = (System.nanoTime() - t0) / 1_000_000; t0 = System.nanoTime()
        val tokenizer = context.assets.open("freetier/${manifest.tokenizerFile}").use { MmBertTokenizer.load(it) }
        t["tokenizer_ms"] = (System.nanoTime() - t0) / 1_000_000; t0 = System.nanoTime()
        val model = (if (modelOverride != null) File(File(context.filesDir, "freetier"), modelOverride) else modelFile(context))?.takeIf { it.isFile } ?: return null
        if (verify && modelOverride == null) {
            val sha = sha256(model)
            check(sha == manifest.modelSha256) { "model sha256 $sha != manifest ${manifest.modelSha256}" }
            t["verify_ms"] = (System.nanoTime() - t0) / 1_000_000; t0 = System.nanoTime()
        }
        val runner = OrtStudentRunner(model, manifest, ort)
        t["session_ms"] = (System.nanoTime() - t0) / 1_000_000
        val analyzer = FreeTierAnalyzer(manifest, law, MmBertEncoder(tokenizer, maxLen ?: manifest.maxLen), runner)
        return Loaded(manifest, law, tokenizer, runner, analyzer, t).also { loaded = it }
    }

    @Synchronized
    fun unload() { loaded?.runner?.close(); loaded = null }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val buf = ByteArray(1 shl 20); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
