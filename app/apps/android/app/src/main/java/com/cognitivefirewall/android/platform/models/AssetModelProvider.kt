package com.cognitivefirewall.android.platform.models

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager
import android.os.storage.StorageManager
import androidx.annotation.WorkerThread
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * [ModelAssetProvider] that copies the bundled models out of the APK into `noBackupFilesDir/models/<bundle>-<version>/<layer>/`
 * (app-private, never in a cloud or device-transfer backup). Pure JVM apart from [create]: the asset source, the target root
 * and the free-space probe are injected so the copy logic is unit-tested without Android.
 *
 * Copy: each file streams through SHA-256 into `<name>.part`, is synced to disk, compared with the index (size and sha256) and
 * only then renamed to its final name. When every file of the layer is in place a marker (`.verified`, the layer's index
 * entry) is written last. [isPrepared] / a later [prepare] trust a matching marker plus the file sizes (no re-hashing on every
 * start; the files are in app-private storage and were verified when copied). Copies of other bundle versions are deleted on
 * the next [prepare]. One process-wide lock serialises prepare / release / clear.
 */
class AssetModelProvider(
    private val assets: AssetSource,
    private val root: File,
    /** Bytes the app may still write where [root] lives (production: StorageManager.getAllocatableBytes). */
    private val freeBytes: (File) -> Long,
) : ModelAssetProvider {

    /** Read access to the APK's assets (relative to the assets root). */
    interface AssetSource {
        /** Names directly under [dir] (empty when it is missing). */
        fun list(dir: String): List<String>

        /** Opens one asset for streaming; throws IOException when it is missing. */
        fun open(path: String): InputStream
    }

    @Volatile private var cached: Lookup? = null

    private class Lookup(val bundle: ModelBundle?)

    override fun bundle(): ModelBundle? = (cached ?: Lookup(readBundle()).also { cached = it }).bundle

    private fun readBundle(): ModelBundle? {
        val dirs = assets.list(ModelBundle.ASSET_ROOT)
        if (dirs.size != 1) return null
        val text = runCatching { assets.open("${ModelBundle.ASSET_ROOT}/${dirs.single()}/${ModelBundle.INDEX_FILE}").use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrNull()
        return text?.let { ModelBundle.parse(it) }?.takeIf { it.bundle == dirs.single() }
    }

    private fun bundleDir(b: ModelBundle) = File(root, "${b.bundle}-${b.version}")

    private fun layerDir(b: ModelBundle, layer: ModelLayer) = File(bundleDir(b), layer.key)

    private fun markerText(b: ModelBundle, entry: BundledLayer): String =
        (listOf("${ModelBundle.SCHEMA} ${b.bundle} ${b.version} ${entry.student}") + entry.files.map { "${it.sha256} ${it.bytes} ${it.role} ${it.path}" }).joinToString("\n")

    private fun inPlace(b: ModelBundle, layer: ModelLayer, entry: BundledLayer): Boolean {
        val dir = bundleDir(b)
        val marker = File(layerDir(b, layer), MARKER)
        if (!marker.isFile || runCatching { marker.readText() }.getOrNull() != markerText(b, entry)) return false
        return entry.files.all { File(dir, it.path).let { f -> f.isFile && f.length() == it.bytes } }
    }

    private fun prepared(b: ModelBundle, layer: ModelLayer, entry: BundledLayer): PreparedModel {
        val dir = bundleDir(b)
        return PreparedModel(layer, b.bundle, b.version, entry.student, layerDir(b, layer),
            entry.files.map { PreparedFile(it.path, it.role, File(dir, it.path), it.sha256, it.bytes) })
    }

    private fun answer(b: ModelBundle, model: PreparedModel): ModelPrepareResult =
        if (b.placeholder) ModelPrepareResult.Placeholder(model) else ModelPrepareResult.Ready(model)

    override fun isPrepared(layer: ModelLayer): Boolean {
        val b = bundle() ?: return false
        val entry = b.layer(layer) ?: return false
        synchronized(LOCK) { return inPlace(b, layer, entry) }
    }

    @WorkerThread
    override fun prepare(layer: ModelLayer, onProgress: ((done: Long, total: Long) -> Unit)?): ModelPrepareResult {
        val b = bundle() ?: return if (assets.list(ModelBundle.ASSET_ROOT).isEmpty()) ModelPrepareResult.NotBundled
        else ModelPrepareResult.Failed(ModelPrepareResult.Reason.BAD_INDEX, ModelBundle.INDEX_FILE)
        val entry = b.layer(layer) ?: return ModelPrepareResult.NotBundled
        synchronized(LOCK) {
            deleteOtherVersions(b)
            if (inPlace(b, layer, entry)) return answer(b, prepared(b, layer, entry))
            val dir = layerDir(b, layer)
            dir.deleteRecursively()
            val total = entry.files.sumOf { it.bytes }
            if (!dir.mkdirs() && !dir.isDirectory) return ModelPrepareResult.Failed(ModelPrepareResult.Reason.IO, null)
            val free = freeBytes(dir)
            if (free < total + SPACE_MARGIN) {
                dir.deleteRecursively()
                return ModelPrepareResult.NotEnoughStorage(total + SPACE_MARGIN, free)
            }
            var done = 0L
            for (f in entry.files) {
                val target = File(bundleDir(b), f.path)
                val failure = copyOne(b, f, target) { n -> done += n; onProgress?.invoke(done, total) }
                if (failure != null) {
                    dir.deleteRecursively()
                    return failure
                }
            }
            val marker = File(dir, MARKER)
            val part = File(dir, "$MARKER.part")
            try {
                part.writeText(markerText(b, entry))
                if (!part.renameTo(marker)) throw IOException("marker rename")
            } catch (_: IOException) {
                dir.deleteRecursively()
                return ModelPrepareResult.Failed(ModelPrepareResult.Reason.IO, null)
            }
            return answer(b, prepared(b, layer, entry))
        }
    }

    /** Copies one file through SHA-256; null on success, else the failure (the partial file is removed). */
    private fun copyOne(b: ModelBundle, f: BundledFile, target: File, progress: (Long) -> Unit): ModelPrepareResult? {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${target.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            assets.open("${ModelBundle.ASSET_ROOT}/${b.bundle}/${f.path}").use { input ->
                // A model copy, never a frame or screen text (app-private, no backup). FileOutputStream is the one write API
                // NodeAccessSourceAuditTest allows here (platform/models/ only, and no screen-content type may appear in this
                // package). fd.sync() = on disk before the rename.
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                        if (size > f.bytes) break
                        progress(n.toLong())
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
        } catch (_: IOException) {
            part.delete()
            return ModelPrepareResult.Failed(ModelPrepareResult.Reason.IO, f.path)
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (size != f.bytes || hex != f.sha256) {
            part.delete()
            return ModelPrepareResult.Failed(ModelPrepareResult.Reason.HASH_MISMATCH, f.path)
        }
        if (!part.renameTo(target)) {
            part.delete()
            return ModelPrepareResult.Failed(ModelPrepareResult.Reason.IO, f.path)
        }
        return null
    }

    private fun deleteOtherVersions(b: ModelBundle) {
        val keep = bundleDir(b).name
        root.listFiles().orEmpty().filter { it.name != keep }.forEach { it.deleteRecursively() }
    }

    @WorkerThread
    override fun release(layer: ModelLayer) {
        val b = bundle() ?: return
        synchronized(LOCK) { layerDir(b, layer).deleteRecursively() }
    }

    @WorkerThread
    override fun clear() {
        synchronized(LOCK) { root.deleteRecursively() }
    }

    companion object {
        /** The marker written after every file of a layer is verified. */
        const val MARKER = ".verified"

        /** Free space kept beyond the layer's size before copying (other app data, the filesystem's own reserve). */
        const val SPACE_MARGIN: Long = 64L * 1024 * 1024

        private const val BUFFER = 1 shl 20

        /** One lock for every instance in the process (the about page and the runner may each hold one). */
        private val LOCK = Any()

        /** The product provider: APK assets -> `noBackupFilesDir/models`. */
        fun create(context: Context): AssetModelProvider {
            val app = context.applicationContext
            val storage = app.getSystemService(StorageManager::class.java)
            // Allocatable = free space plus cache the system may clear for us (API 26+); the copy itself is ordinary file I/O.
            val free: (File) -> Long = { dir -> runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }.getOrElse { plainFreeSpace(dir) } }
            return AssetModelProvider(AndroidAssets(app.assets), File(app.noBackupFilesDir, ModelBundle.ASSET_ROOT), free)
        }

        /** Fallback when StorageManager cannot answer for this path (free space without clearable cache). */
        @SuppressLint("UsableSpace")
        private fun plainFreeSpace(dir: File): Long = dir.usableSpace
    }

    private class AndroidAssets(private val manager: AssetManager) : AssetSource {
        override fun list(dir: String): List<String> = runCatching { manager.list(dir)?.toList() }.getOrNull().orEmpty()
        override fun open(path: String): InputStream = manager.open(path, AssetManager.ACCESS_STREAMING)
    }
}
