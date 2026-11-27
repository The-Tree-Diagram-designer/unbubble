package com.cognitivefirewall.android.platform.experiment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The testbed experiment and broadcasts remain DEBUG-ONLY. The shared local engine now lives in main behind
 * a default-off feature flag; it has no sender. The release experiment binding stays null. Patent, telemetry,
 * optional-runtime and testbed isolation guards remain part of the main JVM test suite.
 */
class ExperimentGatingTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found from ${File(".").absolutePath}")

    private fun kotlinFiles(dir: String): List<File> = File(appDir, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val binding = "java/com/cognitivefirewall/android/platform/experiment/ServiceExperimentBinding.kt"

    @Test
    fun releaseBindingIsNullAndNamesNoDebugCode() {
        val release = File(appDir, "src/release/$binding").readText()
        assertTrue(release.contains("fun create(host: () -> ServiceExperimentHost): ServiceExperiment? = null"))
        assertFalse(release.contains("import "))
        assertFalse(release.contains("subtitle", ignoreCase = true))
        // Exactly these source files exist outside main / test (no other build type or flavor brings code).
        val sets = File(appDir, "src").listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.toSet()
        assertEquals(setOf("main", "debug", "release", "test", "testDebug"), sets)
        val freeTier = File(appDir, "src/release/java/com/cognitivefirewall/android/platform/ondevice/FreeTierBinding.kt")
        val installedApps = File(appDir, "src/release/java/com/cognitivefirewall/android/platform/apps/InstalledAppsBinding.kt")
        assertEquals(listOf(File(appDir, "src/release/$binding").canonicalFile, freeTier.canonicalFile, installedApps.canonicalFile).sorted(), kotlinFiles("src/release").map { it.canonicalFile }.sorted())
        // The release installed-apps binding returns the real port unchanged (the debug one may add demo rows).
        val ia = installedApps.readText()
        assertTrue(ia.contains("fun wrap(port: InstalledAppsPort, scope: CoroutineScope): InstalledAppsPort = port"))
        assertFalse(ia.contains("import com.cognitivefirewall.android.debug") || ia.contains("Demo"))
        // the release free-tier binding: the NONE tier (NoAnalysisEngine) only, no analyzer, no debug code
        val ft = freeTier.readText()
        assertTrue(ft.contains("fun analyzer(context: Context): OnDeviceAnalyzer? = null") && ft.contains("fun tier(context: Context): AnalysisTier = AnalysisTier.NONE") && ft.contains("fun installed(context: Context): Boolean = false"))
        assertFalse(ft.contains("debug") || ft.contains("onnxruntime"))
    }

    @Test
    fun mainCodeReferencesOnlyTheNoOpSeam() {
        for (f in kotlinFiles("src/main/java")) {
            val s = f.readText()
            assertFalse("${f.path} names the debug arm", s.contains("debug.subtitle") || s.contains("SubtitleArm"))
        }
        val seam = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/experiment/ServiceExperiment.kt").readText()
        assertFalse("the seam lends no pipeline, relay or network access", Regex("import .*\\.(pipeline|net)\\.").containsMatchIn(seam))
        val service = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/accessibility/CfAccessibilityService.kt").readText()
        assertTrue(service.contains("ServiceExperimentBinding.create { experimentHost(graph, windowSampler, foreground) }"))
    }

    @Test
    fun theArmLivesOnlyInTheDebugSourceSetAndNeverSends() {
        val arm = kotlinFiles("src/debug/java/com/cognitivefirewall/android/debug/subtitle")
        assertTrue(arm.map { it.name }.containsAll(listOf("SubtitleArm.kt", "StripChange.kt", "PassPlanner.kt", "ArmControl.kt", "GpuCrop.kt")))
        for (f in arm) {
            val s = f.readText()
            // No relay client, no pipeline, no network, no OkHttp, no logcat of text (only counts are logged).
            assertFalse("${f.name} imports the pipeline / relay / network", Regex("import (com\\.cognitivefirewall\\.android\\.(core\\.pipeline|platform\\.net)|okhttp3|java\\.net)").containsMatchIn(s))
            assertFalse("${f.name} logs text to logcat", Regex("Log\\.[diwe]\\([^)]*text").containsMatchIn(s))
        }
        val main = File(appDir, "src/debug/java/com/cognitivefirewall/android/debug/subtitle/SubtitleArm.kt").readText()
        assertTrue("adb shell only", main.contains("Manifest.permission.DUMP, handler, ContextCompat.RECEIVER_EXPORTED"))
        assertTrue("testbed only", main.contains("setOf(\"com.cognitivefirewall.testbed\")"))
        assertTrue("redacted before the log", main.contains("redactSensitive("))
        assertTrue("app-private, no backup", main.contains("noBackupFilesDir"))
    }

    /**
     * Design rule: no subtitle region may be designated by repetition rate or display duration (our
     * engineering reading of claim 1 of US12236696B2, not a legal opinion). The band learner of the first prototype is
     * gone from every source set; fixed per-line geometry filtering precedes text de-duplication (TextLineTracker).
     */
    @Test
    fun noBandLearnerAnywhere() {
        val all = File(appDir, "src").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "ExperimentGatingTest.kt" }.toList()
        assertTrue(all.isNotEmpty())
        for (f in all) {
            val s = f.readText()
            for (word in listOf("RegionDetector", "BandKind", "staticMinSpan", "subtitleBands", "onStripPass")) {
                assertFalse("${f.path} still has the band learner ($word)", s.contains(word))
            }
        }
        assertFalse(File(appDir, "src/debug/java/com/cognitivefirewall/android/debug/subtitle/RegionDetector.kt").exists())
    }

    @Test
    fun noReleaseClassOfTheArm() {
        // Present after any release compile (e.g. :app:assembleRelease); the gate's tasks compile debug only.
        val dirs = listOf("build/tmp/kotlin-classes/release", "build/intermediates/javac/release",
            "build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes")
            .map { File(appDir, it) }.filter { it.isDirectory }
        for (d in dirs) {
            val bad = d.walkTopDown().filter { it.isFile && (it.invariantSeparatorsPath.contains("/debug/subtitle/") ||
                it.invariantSeparatorsPath.contains("/debug/setup/")) }.toList()
            assertTrue("arm classes in $d: $bad", bad.isEmpty())
        }
    }

    @Test
    fun testSetupBroadcastIsDumpProtectedAndDebugOnly() {
        val names = mapOf(
            "com.cognitivefirewall.android.debug.setup.SubtitleTestSetupReceiver" to "SUBTITLE_TEST_SETUP",
            "com.cognitivefirewall.android.debug.setup.ReadingTestSetupReceiver" to "READING_TEST_SETUP",
            // free tier: shell-only tier switch + benchmark
            "com.cognitivefirewall.android.debug.freetier.FreeTierBenchReceiver" to "FREETIER_BENCH",
            // Shell-only probe of the shared on-device OCR engine (fixture image in app-private storage)
            "com.cognitivefirewall.android.debug.ocr.OcrProbeReceiver" to "OCR_PROBE",
            // Shell-only SAMPLE reminder data and comparison switches
            "com.cognitivefirewall.android.debug.reminder.ReminderSampleReceiver" to "REMINDER_SAMPLES",
        )
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(File(appDir, "src/debug/AndroidManifest.xml"))
        val ns = "http://schemas.android.com/apk/res/android"
        val receivers = doc.getElementsByTagName("receiver")
        assertEquals(names.size, receivers.length)
        for (i in 0 until receivers.length) {
            val receiver = receivers.item(i) as org.w3c.dom.Element
            val action = names[receiver.getAttributeNS(ns, "name")] ?: error("unexpected receiver")
            assertEquals("true", receiver.getAttributeNS(ns, "exported"))
            assertEquals("android.permission.DUMP", receiver.getAttributeNS(ns, "permission"))
            assertEquals("\${applicationId}.debug.$action",
                (receiver.getElementsByTagName("action").item(0) as org.w3c.dom.Element).getAttributeNS(ns, "name"))
        }
        for (sourceSet in listOf("src/main", "src/release")) {
            for (file in File(appDir, sourceSet).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml") }) {
                val source = file.readText()
                assertFalse(file.path, names.any { (name, action) -> source.contains(action) || source.contains(name.substringAfterLast('.')) } ||
                    source.contains("debug.setup") || source.contains("SubtitleTestSettings") || source.contains("ReadingTestSettings"))
            }
        }
        assertTrue(File(appDir, "src/debug/java/com/cognitivefirewall/android/debug/setup/SubtitleTestSetupReceiver.kt").isFile)
        val merged = File(appDir, "build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml")
        if (merged.isFile) assertFalse("release merged manifest", names.any { (name, action) ->
            merged.readText().contains(name) || merged.readText().contains(action)
        })
    }

    /**
     * The release build runs R8 (code shrinking + resource shrinking) with keep rules for ONNX Runtime (JNI and
     * the OCR engine's reflection find its classes by name) and strips android.util.Log; main / release code does not log.
     */
    @Test
    fun releaseIsMinifiedWithKeepRulesAndMainCodeDoesNotLog() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        val release = gradle.substringAfter("buildTypes {").substringAfter("release {").substringBefore("\n        }")
        assertTrue(release.contains("isMinifyEnabled = true") && release.contains("isShrinkResources = true"))
        assertTrue(release.contains("proguardFiles(getDefaultProguardFile(\"proguard-android-optimize.txt\"), \"proguard-rules.pro\")"))
        assertFalse("never debuggable", release.contains("isDebuggable = true"))
        assertTrue(gradle.contains("includeInApk = false"))
        // Compose group-key mapping on; its tool's classpath stays on versions already in the build (no extra download).
        assertTrue(gradle.contains("includeComposeMappingFile.set(true)") && gradle.contains("requested.group == \"org.ow2.asm\" -> useVersion(\"9.9\")"))
        val rules = File(appDir, "proguard-rules.pro").readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue(rules.contains("-keep class ai.onnxruntime.** { *; }"))
        assertTrue(rules.contains("-assumenosideeffects class android.util.Log {"))
        assertFalse("no blanket -dontobfuscate / -dontshrink", rules.any { it == "-dontobfuscate" || it == "-dontshrink" || it == "-dontoptimize" })
        assertFalse("no blanket keep of our own code", rules.any { it.startsWith("-keep") && it.contains("com.cognitivefirewall") })
        for (set in listOf("src/main", "src/release")) for (f in kotlinFiles(set)) {
            val code = f.readLines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
            assertFalse("${f.path} logs", code.contains("import android.util.Log") || Regex("""\bLog\.(v|d|i|w|e|wtf|println)\(""").containsMatchIn(code))
        }
    }

    /**
     * Release signing: the release signing key is kept by the maintainer only and never in the repository. Gradle reads its location and
     * passwords from a properties file outside the repo ($UNBUBBLE_SIGNING_PROPERTIES or ~/.android-signing/keystore.properties);
     * without it the release APK stays unsigned. No keystore, properties file or password literal is checked in.
     */
    @Test
    fun releaseSigningIsReadFromOutsideTheRepository() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        assertTrue(gradle.contains("providers.environmentVariable(\"UNBUBBLE_SIGNING_PROPERTIES\")"))
        assertTrue(gradle.contains("\".android-signing/keystore.properties\""))
        assertTrue(gradle.contains("signingConfig = signingConfigs.findByName(\"release\")"))
        assertTrue("properties / keystore inside the repo are refused", gradle.contains("check(!releaseSigningProperties.insideRepo())") && gradle.contains("check(!store.insideRepo())"))
        assertFalse("no password literal", Regex("""(store|key)Password\s*=\s*"""").containsMatchIn(gradle))
        assertFalse("the debug key never signs release", gradle.contains("signingConfigs.getByName(\"debug\")"))
        val repo = appDir.resolve("../../..").canonicalFile
        val ignore = File(repo, ".gitignore").readLines().map { it.trim() }
        assertTrue(ignore.containsAll(listOf("*.keystore", "*.jks", "keystore.properties")))
        val keyFiles = File(repo, "apps/android").walkTopDown().onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && (it.extension in setOf("jks", "keystore", "p12") || it.name == "keystore.properties") }.toList()
        assertEquals("no key material in apps/android", emptyList<File>(), keyFiles)
        assertTrue(File(repo, "docs/dev/SIGNING_GUIDE_zh.md").isFile)
    }

    @Test
    fun onnxRuntimeIsPinnedInEveryBuildAndTheSubtitleCollectorIsOffByDefault() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        // ONE ONNX Runtime for the whole app (onnxruntime-android 1.31.1 from Maven Central) in EVERY build type
        // (PP-OCR v6-tiny is the only OCR engine; the free tier's student stays debug-only); exactly one configuration names
        // it, and the optional local AAR (ORT 1.30.0) is retired.
        val references = gradle.lineSequence().filter { it.contains("onnxruntime.android") || it.contains("Implementation(files(") }.map { it.trim() }.filter { !it.startsWith("//") }.toList()
        assertEquals(listOf("implementation(libs.onnxruntime.android)"), references)
        assertFalse(gradle.contains("subtitleOnnxAar"))
        assertFalse("ORT is no longer forbidden in release", gradle.contains("verifyReleaseOcrIsolation"))
        assertTrue(File(appDir, "../gradle/libs.versions.toml").readText().contains("onnxruntime = \"1.31.1\""))
        // the runtime guard of both variants: pinned to the AAR, both ARM ABIs, 16 KB-aligned JNI libraries
        assertTrue(gradle.contains("d4d50660300ed2c4f38ffdfd5ab5bfa3a22f995f282dda24f42ea3ea55467b49"))
        assertTrue(gradle.contains("dependsOn(verifyReleaseRuntime)") && gradle.contains("dependsOn(verifyDebugRuntime)"))
        // 64-bit ARM only; the AAR guard checks the shipped ABI, the APK check refuses any other native ABI.
        assertTrue(gradle.contains("val shippedAbis = listOf(\"arm64-v8a\")") && gradle.contains("for (abi in shippedAbis)") && gradle.contains("check(alignment >= 16384)"))
        assertTrue(gradle.contains("check(abis == shippedAbis.toSet())"))
        assertFalse("no 32-bit ARM", gradle.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.any { it.contains("armeabi") })
        assertTrue(gradle.contains("SUBTITLE_OCR_ENABLED"))
        // The build switch is on by default for the preview; the user switch stays off behind consent.
        assertTrue(gradle.contains("subtitle.ocr.enabled\").orNull?.toBooleanStrictOrNull()?.toString() ?: \"true\""))
        assertTrue(gradle.contains("abiFilters += setOf(\"arm64-v8a\")"))
        val prod = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/subtitle")
        assertTrue(File(prod, "PpOcrEngine.kt").isFile)
        assertTrue(File(prod, "OrtBridge.kt").readText().contains("getMethod(\"setTelemetry\", Boolean::class.javaPrimitiveType).invoke(environment, false)"))
        // the continuous video collector stays behind the build switch and the user's consent (user switch default off)
        assertTrue(File(prod, "ContinuousSubtitleCapture.kt").readText().contains("BuildConfig.SUBTITLE_OCR_ENABLED && ocr.available"))
        assertFalse("one shared engine, no second instance", File(prod, "BundledSubtitleOcr.kt").exists())
        val shared = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/ocr/SharedOcr.kt").readText()
        assertTrue(shared.contains("PpOcrEngine(Engine.V6_TINY, BundledOcrModels.prepare(context)"))
        // exactly one place constructs the product engine, and only AppGraph constructs the shared holder
        val mainSources = kotlinFiles("src/main/java")
        assertEquals(listOf("SharedOcr.kt"), mainSources.filter { Regex("""(?<!class )\bPpOcrEngine\(""").containsMatchIn(it.readText()) }.map { it.name })
        assertEquals(listOf("AppGraph.kt"), mainSources.filter { Regex("""\bSharedOcr\(app\)""").containsMatchIn(it.readText()) }.map { it.name })
        for (file in prod.walkTopDown().filter { it.extension == "kt" }) {
            assertFalse(file.path, Regex("import (okhttp3|java\\.net|com\\.cognitivefirewall\\.android\\.platform\\.net)").containsMatchIn(file.readText()))
        }
        // main / release code never imports ORT: the subtitle engine reaches it only by reflection (OrtBridge), so a build
        // without ORT on the classpath (release) compiles and the engine reports itself unavailable.
        for (set in listOf("src/main", "src/release")) for (f in kotlinFiles(set)) {
            assertFalse("${f.path} imports ORT", f.readText().contains("import ai.onnxruntime"))
        }
        val assets = File(appDir, "src/main/assets/subtitle-ocr")
        assertEquals(2, assets.walkTopDown().count { it.extension == "onnx" })
        assertTrue(File(assets, "PP-OCRv6_tiny_rec_onnx/inference.yml").isFile)
        // Both model layers ship INSIDE the APK, but only under src/main/assets/models/<bundle>/ and only files its model-bundle.json lists with the same size and sha256
        // (platform/models/ModelBundleGuardTest; on the packaged APK the build's verify<Variant>ApkModels). No model file in any
        // other assets folder of any source set (the pinned PP-OCR models above aside).
        val modelSuffixes = listOf(".onnx", ".onnx.data", ".ort", ".tflite", ".safetensors", ".gguf", ".pt", ".pth", ".ckpt", ".aar")
        val stray = File(appDir, "src").listFiles().orEmpty().map { File(it, "assets") }.filter { it.isDirectory }.flatMap { dir ->
            dir.walkTopDown().filter { f -> f.isFile && modelSuffixes.any { f.name.endsWith(it) } }
                .map { it.relativeTo(dir).invariantSeparatorsPath }
                .filterNot { dir.canonicalFile == File(appDir, "src/main/assets").canonicalFile && (it.startsWith("models/") || it.startsWith("subtitle-ocr/")) }
                .map { "${dir.path}/$it" }
        }
        assertEquals("model files outside src/main/assets/models", emptyList<String>(), stray)
        assertTrue(File(appDir, "src/main/assets/models/student-05/model-bundle.json").isFile)
        assertTrue(gradle.contains("noCompress += listOf(\"onnx\", \"onnx.data\")"))
        // The open-source licenses page (Settings › About) names the ONNX Runtime actually shipped (1.31.1, not the
        // retired 1.30.0), its ThirdPartyNotices, the libraries and the models, with the MIT and Apache-2.0 texts.
        assertFalse(File(appDir, "src/main/res/raw/subtitle_licenses.txt").exists())
        val notices = File(appDir, "src/main/res/raw/open_source_licenses.txt").readText()
        assertTrue(notices.contains("ONNX Runtime ${Regex("onnxruntime = \"([0-9.]+)\"").find(File(appDir, "../gradle/libs.versions.toml").readText())!!.groupValues[1]}"))
        assertFalse(notices.contains("1.30.0"))
        for (name in listOf("ThirdPartyNotices", "PaddleOCR", "AndroidX", "androidx.browser 1.10.0", "Jetpack Compose", "Kotlin standard library",
            "kotlinx.coroutines", "kotlinx.serialization", "Okio", "mmBERT", "BidirLM-0.6B-Base", "Qwen3Guard-Gen-0.6B", "Qwen3-0.6B-Base",
            "Unbubble models", "MIT License", "Apache License", "END OF TERMS AND CONDITIONS")) assertTrue("licenses page lacks $name", notices.contains(name))
        // The zh-CN page (each UI names only its own product name) carries the same components and the same license texts.
        val zh = File(appDir, "src/main/res/raw-zh-rCN/open_source_licenses.txt").readText()
        assertFalse(notices.contains("戳泡泡") || zh.contains("Unbubble") || zh.contains("1.30.0"))
        assertTrue(zh.contains("戳泡泡的模型") && zh.contains("ONNX Runtime 1.31.1") && zh.contains("ThirdPartyNotices") && zh.contains("待补"))
        assertEquals(notices.substringAfter("TERMS AND CONDITIONS FOR USE"), zh.substringAfter("TERMS AND CONDITIONS FOR USE"))
        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\"ai.onnxruntime.TelemetryInitializer\" tools:node=\"remove\""))
        for (variant in listOf("debug", "release")) {
            val merged = File(appDir, "build/intermediates/merged_manifest/$variant/process${variant.replaceFirstChar { it.uppercase() }}MainManifest/AndroidManifest.xml")
            if (merged.isFile) assertFalse(merged.readText().contains("ai.onnxruntime.TelemetryInitializer"))
        }
    }
}
