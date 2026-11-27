package com.cognitivefirewall.android.platform.models

import androidx.annotation.WorkerThread
import java.io.File

/**
 * The on-device models bundled in the APK (both layers ship inside the installer; the product never downloads).
 *
 * The model runner depends on this interface only: it asks for a layer, gets back files it can open BY PATH
 * (ONNX Runtime's `createSession(path)`; a model's external-data file sits in the same directory under the name recorded inside
 * the model), and never touches APK assets itself.
 *
 * Why copy instead of memory-mapping the APK entry: ONNX Runtime can only memory-map a model's weights when it opens the model
 * from a file path (external-data initializers are mapped from the file next to the model). An asset inside the APK has no path;
 * the only in-memory entry point (`createSession(ByteBuffer)`) parses the whole protobuf, copies every weight into the heap and
 * cannot resolve an external-data file at all. For the 0.6 GB second layer that would mean roughly twice the model in RAM at
 * load time on exactly the phones that have least of it. So each layer is copied ONCE (first use after install or
 * update) into app-private no-backup storage, checked against the sha256 in the bundle index while copying, and opened by path
 * from then on. The price is disk space (each prepared layer also occupies its size in app storage) and a one-time copy of a
 * few seconds; a layer that will not run on this phone (low memory: layer 1 only) is never copied ([prepare] is per
 * layer) and [release] frees a copy that is no longer wanted. The assets are stored uncompressed (`noCompress`) so the copy
 * needs no inflating and a later move to direct mapping stays possible.
 */
interface ModelAssetProvider {
    /** The bundle index read from the APK (a few KB; nothing is copied). Null when this APK carries no valid model bundle. */
    fun bundle(): ModelBundle?

    /**
     * Makes [layer] ready to open by path: copies its files out of the APK if they are not already there for this bundle
     * version, checking each file's sha256 against the index while copying (an interrupted or mismatching copy is never left
     * under its final name). Blocking file I/O: call it off the main thread. [onProgress] gets (bytes copied, bytes to copy)
     * and is not called when nothing needs copying.
     */
    @WorkerThread
    fun prepare(layer: ModelLayer, onProgress: ((done: Long, total: Long) -> Unit)? = null): ModelPrepareResult

    /** True when [layer] is already copied for this bundle version (cheap: marker file and sizes, no hashing). */
    fun isPrepared(layer: ModelLayer): Boolean

    /** Deletes the private copy of [layer] (e.g. a phone that runs layer 1 only); a later [prepare] copies it again. */
    @WorkerThread
    fun release(layer: ModelLayer)

    /** Deletes every private model copy, of this and of older bundle versions. */
    @WorkerThread
    fun clear()
}

/** The two model layers: layer 1 = the mmBERT student, layer 2 = the 0.6B student. Keys as in the bundle index. */
enum class ModelLayer(val key: String) {
    L1("l1"),
    L2("l2"),
}

/** One prepared file in app-private storage. [path] is relative to the bundle directory (e.g. `l2/model.int8.onnx`). */
data class PreparedFile(val path: String, val role: String, val file: File, val sha256: String, val bytes: Long)

/** A layer ready to open. Every file of the layer is in [dir]; [model] is the file to pass to ONNX Runtime. */
data class PreparedModel(
    val layer: ModelLayer,
    /** Bundle id, e.g. `student-05`. */
    val bundle: String,
    /** Bundle version (changes with every new model export). */
    val version: String,
    /** The student id of this layer, as the index names it (equal to the `student` field of the layer's manifest). */
    val student: String,
    val dir: File,
    val files: List<PreparedFile>,
) {
    /** The layer's student manifest (student-manifest-2, parsed by the runner). */
    val manifest: File get() = files.single { it.role == ModelBundle.ROLE_MANIFEST }.file

    /** The ONNX model to open by path. */
    val model: File get() = files.single { it.role == ModelBundle.ROLE_MODEL }.file

    /** The files of one role (e.g. [ModelBundle.ROLE_TOKENIZER]). */
    fun role(role: String): List<File> = files.filter { it.role == role }.map { it.file }
}

/** The outcome of [ModelAssetProvider.prepare]. */
sealed interface ModelPrepareResult {
    /** Copied and verified: open [model]. */
    data class Ready(val model: PreparedModel) : ModelPrepareResult

    /**
     * The bundle is the PACKAGING PLACEHOLDER (no model exported yet): the files were copied and verified like real ones, but
     * they are tiny text files, NOT models. Never pass them to ONNX Runtime; treat the layer as absent.
     */
    data class Placeholder(val model: PreparedModel) : ModelPrepareResult

    /** This APK carries no model bundle, or no entry for this layer. */
    data object NotBundled : ModelPrepareResult

    /** Not enough free space in app storage to copy the layer (nothing was copied). */
    data class NotEnoughStorage(val neededBytes: Long, val freeBytes: Long) : ModelPrepareResult

    /** Something is wrong with the bundle or the copy; nothing usable was left behind. [path] names the file, if one. */
    data class Failed(val reason: Reason, val path: String?) : ModelPrepareResult

    enum class Reason {
        /** The bundle index is missing fields, malformed or names an unsafe path. */
        BAD_INDEX,

        /** A file read from the APK does not match the size or sha256 the index names (a broken build). */
        HASH_MISMATCH,

        /** Reading the asset or writing the copy failed. */
        IO,
    }
}
