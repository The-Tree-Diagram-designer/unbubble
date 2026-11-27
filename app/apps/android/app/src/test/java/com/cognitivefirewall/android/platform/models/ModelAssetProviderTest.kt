package com.cognitivefirewall.android.platform.models

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first-run copy of the bundled models: sha256-checked, atomic, per layer, version-scoped. JVM only (fake assets). */
class ModelAssetProviderTest {
    private val tmp: File = Files.createTempDirectory("model-assets").toFile()
    private val assetsRoot = File(tmp, "apk-assets")
    private val target = File(tmp, "nobackup/models")

    @After
    fun cleanup() {
        tmp.deleteRecursively()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A fake APK asset tree; counts opens of model files. */
    private inner class Assets : AssetModelProvider.AssetSource {
        var opens = 0
        override fun list(dir: String): List<String> = File(assetsRoot, dir).list()?.toList().orEmpty()
        override fun open(path: String): InputStream {
            val f = File(assetsRoot, path)
            if (!f.isFile) throw FileNotFoundException(path)
            if (!path.endsWith(ModelBundle.INDEX_FILE)) opens++
            return f.inputStream()
        }
    }

    private data class Spec(val path: String, val role: String, val content: ByteArray, val listedSha: String? = null, val listedBytes: Long? = null)

    private fun bundle(version: String = "v1", placeholder: Boolean = false, layers: Map<String, List<Spec>> = defaultLayers()): String {
        val dir = File(assetsRoot, "models/student-05")
        dir.deleteRecursively()
        val json = StringBuilder("{\"schema\":\"model-bundle-1\",\"bundle\":\"student-05\",\"version\":\"$version\",\"placeholder\":$placeholder,\"layers\":{")
        json.append(layers.entries.joinToString(",") { (key, specs) ->
            for (s in specs) File(dir, s.path).apply { parentFile.mkdirs() }.writeBytes(s.content)
            val manifest = specs.single { it.role == "manifest" }.path
            "\"$key\":{\"student\":\"student05-$key-test\",\"manifest\":\"$manifest\",\"files\":[" + specs.joinToString(",") { s ->
                "{\"path\":\"${s.path}\",\"bytes\":${s.listedBytes ?: s.content.size},\"sha256\":\"${s.listedSha ?: sha(s.content)}\",\"role\":\"${s.role}\"}"
            } + "]}"
        })
        json.append("}}")
        File(dir, ModelBundle.INDEX_FILE).writeText(json.toString())
        return json.toString()
    }

    private fun defaultLayers() = mapOf(
        "l1" to listOf(Spec("l1/m.json", "manifest", "{\"student\":\"student05-l1-test\"}".toByteArray()), Spec("l1/model.onnx", "model", ByteArray(3_000_000) { (it % 251).toByte() })),
        "l2" to listOf(
            Spec("l2/m.json", "manifest", "{\"student\":\"student05-l2-test\"}".toByteArray()),
            Spec("l2/big.onnx", "model", ByteArray(1000) { 7 }),
            Spec("l2/big.onnx.data", "external_data", ByteArray(2_500_000) { (it % 13).toByte() }),
        ),
    )

    private fun provider(assets: Assets = Assets(), free: Long = Long.MAX_VALUE) = AssetModelProvider(assets, target) { free }

    @Test
    fun copiesOneLayerVerifiesItAndOpensItByPath() {
        bundle()
        val p = provider()
        val progress = ArrayList<Pair<Long, Long>>()
        val r = p.prepare(ModelLayer.L2) { d, t -> progress += d to t }
        assertTrue(r is ModelPrepareResult.Ready)
        val m = (r as ModelPrepareResult.Ready).model
        assertEquals("student05-l2-test", m.student)
        assertEquals(File(target, "student-05-v1/l2"), m.dir)
        assertEquals(File(m.dir, "big.onnx"), m.model)
        assertEquals(m.model.parentFile, m.role(ModelBundle.ROLE_EXTERNAL_DATA).single().parentFile)
        assertEquals(2_500_000L, m.role(ModelBundle.ROLE_EXTERNAL_DATA).single().length())
        assertTrue(File(m.dir, AssetModelProvider.MARKER).isFile)
        assertTrue(m.dir.walkTopDown().none { it.name.endsWith(".part") })
        assertEquals(progress.last().first, progress.last().second)
        // layer 1 is untouched until asked for (a low-memory phone never copies what it will not run)
        assertFalse(File(target, "student-05-v1/l1").exists())
        assertTrue(p.isPrepared(ModelLayer.L2))
        assertFalse(p.isPrepared(ModelLayer.L1))
    }

    @Test
    fun aPreparedLayerIsNotCopiedOrHashedAgain() {
        bundle()
        val assets = Assets()
        val p = provider(assets)
        assertTrue(p.prepare(ModelLayer.L1) is ModelPrepareResult.Ready)
        val opens = assets.opens
        var called = false
        assertTrue(AssetModelProvider(assets, target) { Long.MAX_VALUE }.prepare(ModelLayer.L1) { _, _ -> called = true } is ModelPrepareResult.Ready)
        assertEquals(opens, assets.opens)
        assertFalse(called)
    }

    @Test
    fun aDamagedCopyIsCopiedAgain() {
        bundle()
        val p = provider()
        val m = (p.prepare(ModelLayer.L1) as ModelPrepareResult.Ready).model
        m.model.writeBytes(ByteArray(10))
        assertFalse(p.isPrepared(ModelLayer.L1))
        val again = (p.prepare(ModelLayer.L1) as ModelPrepareResult.Ready).model
        assertEquals(3_000_000L, again.model.length())
    }

    @Test
    fun aMismatchingAssetLeavesNothingBehind() {
        val layers = defaultLayers().toMutableMap()
        layers["l1"] = listOf(layers.getValue("l1")[0], Spec("l1/model.onnx", "model", ByteArray(5000) { 1 }, listedSha = "0".repeat(64)))
        bundle(layers = layers)
        val r = provider().prepare(ModelLayer.L1)
        assertEquals(ModelPrepareResult.Failed(ModelPrepareResult.Reason.HASH_MISMATCH, "l1/model.onnx"), r)
        assertFalse(File(target, "student-05-v1/l1").exists())
        // a size mismatch (asset longer than listed) is refused the same way
        layers["l1"] = listOf(layers.getValue("l1")[0], Spec("l1/model.onnx", "model", ByteArray(5000) { 1 }, listedBytes = 4000))
        bundle(layers = layers)
        assertEquals(ModelPrepareResult.Failed(ModelPrepareResult.Reason.HASH_MISMATCH, "l1/model.onnx"), provider().prepare(ModelLayer.L1))
    }

    @Test
    fun notEnoughStorageCopiesNothing() {
        bundle()
        val r = provider(free = 1_000_000).prepare(ModelLayer.L1)
        assertTrue(r is ModelPrepareResult.NotEnoughStorage)
        assertEquals(3_000_000L + "{\"student\":\"student05-l1-test\"}".length + AssetModelProvider.SPACE_MARGIN, (r as ModelPrepareResult.NotEnoughStorage).neededBytes)
        assertFalse(File(target, "student-05-v1/l1").exists())
    }

    @Test
    fun aNewBundleVersionReplacesTheOldCopies() {
        bundle(version = "v1")
        assertTrue(provider().prepare(ModelLayer.L1) is ModelPrepareResult.Ready)
        bundle(version = "v2")
        val r = provider().prepare(ModelLayer.L1)
        assertTrue(r is ModelPrepareResult.Ready)
        assertEquals("v2", (r as ModelPrepareResult.Ready).model.version)
        assertEquals(listOf("student-05-v2"), target.list()!!.toList())
    }

    @Test
    fun thePlaceholderBundleIsCopiedButNeverReady() {
        bundle(version = "placeholder-0", placeholder = true)
        val r = provider().prepare(ModelLayer.L1)
        assertTrue(r is ModelPrepareResult.Placeholder)
        assertTrue((r as ModelPrepareResult.Placeholder).model.model.isFile)
    }

    @Test
    fun releaseAndClearDeleteTheCopies() {
        bundle()
        val p = provider()
        p.prepare(ModelLayer.L1)
        p.prepare(ModelLayer.L2)
        p.release(ModelLayer.L2)
        assertTrue(p.isPrepared(ModelLayer.L1))
        assertFalse(File(target, "student-05-v1/l2").exists())
        p.clear()
        assertFalse(target.exists())
    }

    @Test
    fun noBundleAndBadIndexes() {
        assertEquals(ModelPrepareResult.NotBundled, provider().prepare(ModelLayer.L1))
        assertNull(provider().bundle())
        // a layer the bundle does not carry
        bundle(layers = mapOf("l1" to defaultLayers().getValue("l1")))
        assertEquals(ModelPrepareResult.NotBundled, provider().prepare(ModelLayer.L2))
        // unsafe paths, a wrong schema or a missing model are refused by the parser
        val good = bundle()
        assertNotNull(ModelBundle.parse(good))
        for (bad in listOf(good.replace("\"l1/model.onnx\"", "\"../model.onnx\""), good.replace("\"l1/model.onnx\"", "\"/l1/model.onnx\""),
            good.replace("\"l1/model.onnx\"", "\"l2/model.onnx\""), good.replace("model-bundle-1", "model-bundle-0"),
            good.replace("\"role\":\"model\"", "\"role\":\"tokenizer\""), good.replace("\"l1\":", "\"l3\":"), "{}", "not json")) {
            assertNull(bad, ModelBundle.parse(bad))
        }
        File(assetsRoot, "models/student-05/${ModelBundle.INDEX_FILE}").writeText(good.replace("model-bundle-1", "model-bundle-0"))
        assertEquals(ModelPrepareResult.Failed(ModelPrepareResult.Reason.BAD_INDEX, ModelBundle.INDEX_FILE), provider().prepare(ModelLayer.L1))
    }
}
