package com.cognitivefirewall.android.platform.ondevice

import android.content.Context
import androidx.annotation.WorkerThread
import com.cognitivefirewall.android.app.AppEdition
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.runtime.DeviceMemoryProbe
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.LayerPolicy
import com.cognitivefirewall.android.freetier.runtime.ModelRunStats
import com.cognitivefirewall.android.freetier.runtime.ModelSessionFactory
import com.cognitivefirewall.android.freetier.runtime.SessionOptions
import com.cognitivefirewall.android.platform.models.AssetModelProvider
import com.cognitivefirewall.android.platform.models.ModelAssetProvider
import com.cognitivefirewall.android.platform.models.ModelBundle
import com.cognitivefirewall.android.platform.models.ModelLayer
import com.cognitivefirewall.android.platform.models.ModelPrepareResult
import com.cognitivefirewall.android.platform.models.PreparedModel
import java.io.File
import com.cognitivefirewall.android.freetier.runtime.StudentRuntime as TwoLayerRuntime

/**
 * The [StudentRuntime] implementation: the two-layer runtime ([TwoLayerRuntime]: manifests, tokenizers, ORT sessions by
 * reflection, layer 2 on demand, the low-memory rule, FWD-1), fed with the model files that [ModelAssetProvider] copies out of
 * the APK on first use (sha256-checked while copying). Debug and release use the same object (FreeTierBinding.studentRuntime).
 * Nothing is downloaded.
 *
 * - [status] is cheap (no copy, no load): no bundle or the packaging placeholder = NOT_BUNDLED ("model not ready", nothing is
 *   read); a real bundle not yet loaded = READY with the layers this phone WILL run (layer 2 only when it is bundled and the
 *   device rule says two layers); after loading, the runtime's own layer status; a failed copy / check / load = the
 *   failure, kept for the life of the process (no retry loop on a broken file).
 * - [open] (the coordinator's thread, first use) copies what this phone runs (layer 1; layer 2 only in two-layer mode, else its
 *   private copy is deleted), loads the runtime, and returns the reading flow's analyzer. Layer 2 failing its copy or checks
 *   leaves layer 1 running (status: one layer). [prepareFiles] does the copy ahead of time off the coordinator's thread.
 * - sha256: the provider hashes every file against the bundle index while copying and writes its marker last; the runtime's
 *   own file check (manifest sha256) then accepts a file whose index entry names the SAME sha256 and size without hashing it
 *   again ([CopyVerifier]): re-hashing ~0.75 GB at every process start would cost seconds of CPU on the phones that have least
 *   of it, and the copy sits in app-private no-backup storage. Any file the index does not vouch for is hashed as before.
 * - FAKE students: a bundle whose layer-1 student is FAKE (the drop-in rehearsal kit, tools/dev/android/drop-in-model.sh
 *   --allow-fake) is refused (LOAD_FAILED) unless [allowFakeStudent]; only the debug build's shell-only rehearsal switch sets it
 *   (src/debug FreeTierBinding), and then every result is labelled fake ([StudentParts.fake]). The release binding never does
 *   and also drops fake parts.
 * - Editions: [create] passes [editionPolicy]. In the lite edition the bundle carries no layer 2 and
 *   the policy says LAYER1_ONLY / LITE_EDITION on every phone, so layer 2 is never copied or loaded (an old copy is released).
 */
class BundledStudentRuntime(
    private val provider: ModelAssetProvider,
    private val lawPackJson: () -> String,
    private val sessions: () -> ModelSessionFactory,
    private val memory: DeviceMemoryProbe,
    private val policy: LayerPolicy = LayerPolicy(),
    private val options: SessionOptions = SessionOptions(),
    /** Debug rehearsal only (see the class comment): load a FAKE bundle and label its results fake. */
    private val allowFakeStudent: Boolean = false,
    /** Stage counters of the loaded chain (counts only); the bench passes one with a memory sampler. */
    private val stats: ModelRunStats = ModelRunStats(),
) : StudentRuntime {
    private val lock = Any()
    @Volatile private var loaded: TwoLayerRuntime? = null
    @Volatile private var parts: StudentParts? = null
    @Volatile private var failure: StudentRuntimeStatus.State? = null

    /** Why loading failed (file names and check names only, never text); for debug status lines. */
    @Volatile var failureDetail: String? = null
        private set

    /** The loaded runtime (bench / debug status), null before [open] succeeded. */
    val runtime: TwoLayerRuntime? get() = loaded

    override fun status(): StudentRuntimeStatus {
        failure?.let { return StudentRuntimeStatus(it) }
        val b = realBundle() ?: return StudentRuntimeStatus(StudentRuntimeStatus.State.NOT_BUNDLED)
        loaded?.let { return StudentRuntimeStatus(StudentRuntimeStatus.State.READY, layers = if (it.status.mode == LayerMode.TWO_LAYERS) 2 else 1) }
        return StudentRuntimeStatus(StudentRuntimeStatus.State.READY, layers = plannedLayers(b))
    }

    override fun open(): StudentParts? {
        parts?.let { return it }
        synchronized(lock) {
            parts?.let { return it }
            if (failure != null) return null
            val b = realBundle() ?: return null
            return try {
                build(b)
            } catch (e: IllegalArgumentException) {
                fail(if (e.message.orEmpty().contains("sha256")) StudentRuntimeStatus.State.CHECKSUM_MISMATCH else StudentRuntimeStatus.State.LOAD_FAILED, e)
            } catch (e: Exception) {
                fail(StudentRuntimeStatus.State.LOAD_FAILED, e) // ORT missing (ClassNotFoundException), session errors, I/O
            } catch (e: LinkageError) {
                fail(StudentRuntimeStatus.State.LOAD_FAILED, e) // ORT's native library cannot load on this CPU
            } catch (e: OutOfMemoryError) {
                fail(StudentRuntimeStatus.State.LOAD_FAILED, e)
            }
        }
    }

    /** Copies the layers this phone will run (no model load). Blocking I/O: call it off the main and coordinator threads. */
    @WorkerThread
    fun prepareFiles() {
        val b = realBundle() ?: return
        if (failure != null || loaded != null) return
        provider.prepare(ModelLayer.L1)
        if (plannedLayers(b) == 2) provider.prepare(ModelLayer.L2) else provider.release(ModelLayer.L2)
    }

    private fun realBundle(): ModelBundle? = provider.bundle()?.takeIf { !it.placeholder && it.layer(ModelLayer.L1) != null }

    private fun plannedLayers(b: ModelBundle): Int =
        if (b.layer(ModelLayer.L2) != null && policy.deviceStatus(memory.read(), layer2Installed = true).mode == LayerMode.TWO_LAYERS) 2 else 1

    private fun build(b: ModelBundle): StudentParts? {
        val l1 = prepared(ModelLayer.L1, fatal = true) ?: return null
        val l2 = if (plannedLayers(b) == 2) prepared(ModelLayer.L2, fatal = false) else { provider.release(ModelLayer.L2); null }
        val l2Files = l2?.let { runCatching { files(it) }.getOrNull() } // a broken layer 2 leaves layer 1 running
        val rt = TwoLayerRuntime.load(
            lawPackJson(), files(l1), l2Files, sessions(), memory, policy, options, stats = stats,
            verifier = CopyVerifier(listOfNotNull(l1, l2)),
        )
        if (rt.layer1.model.fake && !allowFakeStudent) { rt.close(); return failWith(StudentRuntimeStatus.State.LOAD_FAILED, "bundled layer 1 is a FAKE student") }
        loaded = rt
        return StudentParts(rt.analyzer(), rt.layer1.model.id, fake = rt.layer1.model.fake).also { parts = it }
    }

    private fun prepared(layer: ModelLayer, fatal: Boolean): PreparedModel? {
        val state = when (val r = provider.prepare(layer)) {
            is ModelPrepareResult.Ready -> return r.model
            is ModelPrepareResult.Placeholder, ModelPrepareResult.NotBundled -> StudentRuntimeStatus.State.NOT_BUNDLED
            is ModelPrepareResult.NotEnoughStorage -> StudentRuntimeStatus.State.LOAD_FAILED
            is ModelPrepareResult.Failed ->
                if (r.reason == ModelPrepareResult.Reason.HASH_MISMATCH) StudentRuntimeStatus.State.CHECKSUM_MISMATCH else StudentRuntimeStatus.State.LOAD_FAILED
        }
        if (fatal) failWith(state, "${layer.key}: prepare -> $state")
        return null
    }

    /** One layer's files for the runtime; the index's student id must equal the manifest's. */
    private fun files(p: PreparedModel): TwoLayerRuntime.LayerFiles {
        val text = p.manifest.readText()
        val m = StudentManifest2.parse(text)
        require(m.student == p.student) { "${p.layer.key}: index student ${p.student} != manifest ${m.student}" }
        val app = requireNotNull(m.app) { "${p.layer.key}: manifest has no app block" }
        val tok = p.files.firstOrNull { it.role == ModelBundle.ROLE_TOKENIZER && it.file.name == app.tokenizerFile }?.file
            ?: throw IllegalArgumentException("${p.layer.key}: tokenizer ${app.tokenizerFile} not in the bundle index")
        return TwoLayerRuntime.LayerFiles(text, { tok.inputStream() }, p.model)
    }

    private fun fail(state: StudentRuntimeStatus.State, e: Throwable): StudentParts? = failWith(state, "${e.javaClass.simpleName}: ${e.message}")

    private fun failWith(state: StudentRuntimeStatus.State, detail: String): StudentParts? {
        failure = state
        failureDetail = detail.take(300)
        return null
    }

    /** Accepts a file the bundle index vouches for (same path, size and sha256, verified while copying); hashes anything else. */
    internal class CopyVerifier(private val layers: List<PreparedModel>) : TwoLayerRuntime.FileVerifier() {
        override fun verify(f: File, sha256: String) {
            val vouched = layers.any { l -> l.files.any { it.file.absolutePath == f.absolutePath && it.sha256 == sha256 && it.bytes == f.length() } }
            if (!vouched) super.verify(f, sha256)
        }
    }

    companion object {
        @Volatile private var instance: BundledStudentRuntime? = null

        /** The process-wide runtime (one model in memory, whatever asks for it). */
        fun get(context: Context): BundledStudentRuntime = instance ?: synchronized(this) {
            instance ?: create(context).also { instance = it }
        }

        /**
         * The layer policy of this APK's edition: the full edition keeps the low-memory rule;
         * the lite edition runs layer 1 only on every phone (reason LITE_EDITION; layer 2 is never prepared, and a private copy left
         * by a full edition installed before is deleted by [prepareFiles] / [open]).
         */
        fun editionPolicy(edition: AppEdition = AppEdition.current): LayerPolicy = LayerPolicy(liteEdition = edition.layer1Only)

        /**
         * A new runtime over the APK's bundle (not the process-wide one): [get] uses it; the debug bench and the debug rehearsal
         * switch build their own ([allowFakeStudent], [stats]). Release code only ever goes through [get].
         */
        fun create(context: Context, allowFakeStudent: Boolean = false, stats: ModelRunStats = ModelRunStats(), options: SessionOptions = SessionOptions()): BundledStudentRuntime {
            val app = context.applicationContext
            return BundledStudentRuntime(
                provider = AssetModelProvider.create(app),
                lawPackJson = { app.assets.open("freetier/" + LawEngine.LAUNCH_LAW_PACK).use { it.readBytes().toString(Charsets.UTF_8) } },
                sessions = { OrtReflectSessionFactory() },
                memory = AndroidDeviceMemory(app),
                policy = editionPolicy(),
                options = options,
                allowFakeStudent = allowFakeStudent,
                stats = stats,
            )
        }
    }
}
