package com.cognitivefirewall.android.platform.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The bundle index `assets/models/<bundle>/model-bundle.json` (schema [SCHEMA]): every file of every layer that ships in the
 * APK, with its size and sha256. Only files this index lists may be bundled (enforced by ExperimentGatingTest and by
 * the build's verify<Variant>ApkModels task, which also checks the sha256 of every packaged model file). The semantics of a
 * model (heads, encoding, thresholds) live in the layer's own student manifest, which is one of the listed files.
 *
 * Layout (paths are relative to `assets/models/<bundle>/`, one directory per layer so a model's external-data file stays next
 * to it under the name recorded inside the model):
 * ```
 * models/student-05/model-bundle.json
 * models/student-05/l1/<student manifest>.json, <model>.onnx, <tokenizer>
 * models/student-05/l2/<student manifest>.json, <model>.onnx, <model>.onnx.data, <tokenizer>
 * ```
 */
@Serializable
data class ModelBundle(
    val schema: String,
    /** Bundle id = its directory name under assets/models (e.g. `student-05`). */
    val bundle: String,
    /** Changes with every new model export; part of the private copy's directory name. */
    val version: String,
    /** True for the packaging placeholder (tiny text files, no model); [ModelAssetProvider.prepare] then answers Placeholder. */
    val placeholder: Boolean = false,
    val note: String? = null,
    /** By layer key ([ModelLayer.key]). */
    val layers: Map<String, BundledLayer>,
) {
    /** The layer's entry, or null when this bundle does not carry it. */
    fun layer(layer: ModelLayer): BundledLayer? = layers[layer.key]

    /** Problems that make this index unusable (empty = valid). Paths must be safe relative paths inside their layer directory. */
    fun problems(): List<String> {
        val out = ArrayList<String>()
        if (schema != SCHEMA) out += "schema $schema != $SCHEMA"
        if (!SAFE_NAME.matches(bundle)) out += "bundle id"
        if (!SAFE_NAME.matches(version)) out += "version"
        if (layers.isEmpty()) out += "no layers"
        val keys = ModelLayer.entries.map { it.key }.toSet()
        for ((key, layer) in layers) {
            if (key !in keys) out += "unknown layer $key"
            if (!SAFE_NAME.matches(layer.student)) out += "$key: student id"
            if (layer.files.isEmpty()) out += "$key: no files"
            if (layer.files.map { it.path }.toSet().size != layer.files.size) out += "$key: duplicate path"
            for (f in layer.files) {
                if (!safePath(f.path) || !f.path.startsWith("$key/")) out += "$key: unsafe path ${f.path}"
                if (!SHA256.matches(f.sha256)) out += "$key: sha256 of ${f.path}"
                if (f.bytes < 0) out += "$key: bytes of ${f.path}"
                if (f.role !in ROLES) out += "$key: role ${f.role}"
            }
            if (layer.files.count { it.role == ROLE_MODEL } != 1) out += "$key: exactly one model file"
            if (layer.files.count { it.role == ROLE_MANIFEST } != 1) out += "$key: exactly one manifest file"
            if (layer.files.none { it.path == layer.manifest && it.role == ROLE_MANIFEST }) out += "$key: manifest ${layer.manifest} not listed"
        }
        return out
    }

    companion object {
        const val SCHEMA = "model-bundle-1"
        const val INDEX_FILE = "model-bundle.json"

        /** The asset directory that holds the bundle (exactly one bundle directory under it). */
        const val ASSET_ROOT = "models"

        const val ROLE_MANIFEST = "manifest"
        const val ROLE_MODEL = "model"
        const val ROLE_EXTERNAL_DATA = "external_data"
        const val ROLE_TOKENIZER = "tokenizer"
        val ROLES = setOf(ROLE_MANIFEST, ROLE_MODEL, ROLE_EXTERNAL_DATA, ROLE_TOKENIZER)

        private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,191}")

        /** A relative path of plain segments: no absolute path, no `..`, no backslash, no empty or dot-only segment. */
        fun safePath(path: String): Boolean = path.split('/').let { parts -> parts.size in 2..4 && parts.all { SEGMENT.matches(it) && it != "." && it != ".." } }

        private val json = Json { ignoreUnknownKeys = true }

        /** Parses an index; null when it is not valid JSON of this schema or [problems] is not empty. */
        fun parse(text: String): ModelBundle? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.problems().isEmpty() }
    }
}

/** One layer of the bundle. */
@Serializable
data class BundledLayer(
    /** The student id (must equal the `student` field of the layer's manifest). */
    val student: String,
    /** Path of the layer's student manifest (one of [files]). */
    val manifest: String,
    val files: List<BundledFile>,
)

/** One bundled file: path relative to the bundle directory, exact size and lowercase hex sha256, and its role. */
@Serializable
data class BundledFile(val path: String, val bytes: Long, val sha256: String, val role: String)
