package com.cognitivefirewall.android.platform.models

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both model layers ship inside the APK, and only files the bundle index lists with the same size and
 * sha256 may be bundled. This checks the source tree (the build re-checks the packaged APK in verify<Variant>ApkModels):
 * exactly one bundle directory, the production parser accepts its index, every file in it is listed and matches, each layer's
 * manifest names the same student as the index, and a placeholder bundle really is only placeholders (and a real one has none).
 */
class ModelBundleGuardTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found from ${File(".").absolutePath}")

    private val modelsDir = File(appDir, "src/main/assets/models")

    private fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun bundleDir(): File {
        val top = modelsDir.listFiles().orEmpty().toList()
        assertEquals("exactly one bundle directory under assets/models: ${top.map { it.name }}", 1, top.size)
        assertTrue(top.single().isDirectory)
        return top.single()
    }

    private fun index(dir: File): ModelBundle {
        val bundle = ModelBundle.parse(File(dir, ModelBundle.INDEX_FILE).readText())
        assertNotNull("model-bundle.json is not a valid ${ModelBundle.SCHEMA} index", bundle)
        return bundle!!
    }

    @Test
    fun onlyListedFilesWithMatchingSizeAndSha256AreBundled() {
        val dir = bundleDir()
        val bundle = index(dir)
        assertEquals(dir.name, bundle.bundle)
        assertEquals(emptyList<String>(), bundle.problems())
        val listed = bundle.layers.values.flatMap { it.files }
        val present = dir.walkTopDown().filter { it.isFile && it.name != ModelBundle.INDEX_FILE }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        assertEquals("files in the bundle directory = files the index lists", listed.map { it.path }.toSet(), present)
        for (f in listed) {
            val file = File(dir, f.path)
            assertEquals(f.path, f.bytes, file.length())
            assertEquals(f.path, f.sha256, sha256(file))
        }
        // both layers ship in the full edition; the lite edition needs layer 1 and may stage
        // layer 1 only (drop-in-model.sh --l1-only) or both (the build leaves layer 2 out of the lite APK)
        if (com.cognitivefirewall.android.app.AppEdition.current.layer1Only) {
            assertTrue(bundle.layers.keys.toString(), "l1" in bundle.layers.keys && bundle.layers.keys.all { it in setOf("l1", "l2") })
        } else assertEquals(setOf("l1", "l2"), bundle.layers.keys)
    }

    @Test
    fun eachLayerManifestNamesTheSameStudent() {
        val dir = bundleDir()
        val bundle = index(dir)
        for ((key, layer) in bundle.layers) {
            val manifest = Json.parseToJsonElement(File(dir, layer.manifest).readText()).jsonObject
            assertEquals("$key: manifest student", layer.student, manifest["student"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun aPlaceholderBundleHoldsOnlyPlaceholdersAndARealOneNone() {
        val dir = bundleDir()
        val bundle = index(dir)
        val files = bundle.layers.values.flatMap { it.files }.map { File(dir, it.path) }
        if (bundle.placeholder) {
            assertTrue("placeholder version", bundle.version.startsWith("placeholder"))
            for (f in files) {
                assertTrue("${f.name}: a placeholder is tiny", f.length() < 4096)
                assertTrue("${f.name}: marked PLACEHOLDER", f.readText().contains("PLACEHOLDER", ignoreCase = true) || f.readText().contains("\"placeholder\": true"))
            }
        } else {
            assertFalse(bundle.version.startsWith("placeholder"))
            for (layer in bundle.layers.values) {
                val model = File(dir, layer.files.single { it.role == ModelBundle.ROLE_MODEL }.path)
                assertTrue("${model.name}: a real model is not a few bytes", model.length() > 1_000_000)
                assertFalse("${model.name}: no placeholder text", model.readBytes().copyOf(64).toString(Charsets.ISO_8859_1).contains("PLACEHOLDER"))
            }
        }
    }

    @Test
    fun theBuildChecksTheBundleAndThePackagedApk() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        assertTrue(gradle.contains("noCompress += listOf(\"onnx\", \"onnx.data\")"))
        assertTrue(gradle.contains("tasks.matching { it.name == \"preDebugBuild\" || it.name == \"preReleaseBuild\" }.configureEach { dependsOn(verifyModelBundle) }"))
        assertTrue(gradle.contains("tasks.matching { it.name == \"assemble\$cap\" }.configureEach { dependsOn(verify) }"))
        assertTrue(gradle.contains("check(z.method == ZipEntry.STORED"))
        assertTrue(gradle.contains("check(!requireRealModels)"))
    }
}
