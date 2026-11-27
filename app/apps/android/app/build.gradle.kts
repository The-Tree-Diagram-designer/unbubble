import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.io.InputStream
import java.nio.ByteOrder
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * App version. versionName = MAJOR.MINOR.PATCH. The first release is 0.1.0, a preview; 1.0.0 is kept for a release that meets
 * the v1 goals.
 * versionCode = MAJOR * 1_000_000 + MINOR * 10_000 + PATCH * 100 + BUILD, where BUILD (0..99) counts rebuilds of the same
 * version (a re-signed or fixed 1.0.0 is 1000001, 1000002, ...). Android installs an update only over a lower code, so every APK
 * handed out must get a higher code than the last one: bump PATCH / MINOR / MAJOR for a new version, BUILD for a rebuild.
 * The About page shows both (Settings › About).
 */
val appVersionMajor = 0
val appVersionMinor = 1
val appVersionPatch = 0
val appVersionBuild = 0
check(appVersionMajor in 0..2099 && appVersionMinor in 0..99 && appVersionPatch in 0..99 && appVersionBuild in 0..99) { "version part out of range" }

/*
 * Edition: one code base, two APKs, chosen per Gradle run with -Papp.edition=:
 *  - lite (default; the published build): layer 1 only, on every phone. Layer 2 is not in the APK: the lite
 *    variants' merged assets go through LiteModelAssetsTask (drops assets/models/<bundle>/l2/ and rewrites
 *    model-bundle.json without it, "edition": "lite"), so the same staged bundle (drop-in-model.sh) builds both APKs. BuildConfig.EDITION tells the runtime (AppEdition.kt: layer mode
 *    LAYER1_ONLY, reason LITE_EDITION, never a warning) and Settings › About (which edition this is);
 *  - full: layer 1 + layer 2 (the two-layer runtime and its low-memory rule); needs a bundle with both layers.
 * Same applicationId and versionCode (one app; installing one edition over the other keeps the user's data, and the app deletes
 * the unused layer-2 copy). versionName is MAJOR.MINOR.PATCH in both editions (no "-lite" marker), the lite APK files are named
 * app-lite-<buildType>*.apk, so a file's name says its edition (AGP empties the output folder on every build: drop-in-model.sh
 * copies each edition's APKs out right after that edition's build).
 */
val appEdition: String = providers.gradleProperty("app.edition").orNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "lite"
check(appEdition == "full" || appEdition == "lite") { "-Papp.edition must be full or lite, not '$appEdition'" }
val liteEdition: Boolean = appEdition == "lite"
/** File-name stem of this edition's APKs (base.archivesName): app-<buildType>.apk / app-lite-<buildType>.apk. */
val apkStem: String = if (liteEdition) "app-lite" else "app"
base { archivesName.set(apkStem) }

/*
 * Release signing (docs/dev/SIGNING_GUIDE_zh.md). Whoever builds a release generates and keeps their own signing key; neither
 * the key nor its passwords ever enter the repository. Gradle reads a properties file OUTSIDE the repository:
 *   $UNBUBBLE_SIGNING_PROPERTIES if set, else ~/.android-signing/keystore.properties
 * with the keys storeFile (absolute, or relative to the properties file), storePassword, keyAlias, keyPassword.
 * No such file: the release APK is built UNSIGNED (app-release-unsigned.apk) and the build says so at the end. A file that is
 * present but incomplete, names a missing keystore, or lies inside the repository fails the build; the messages name the file
 * and the missing keys, never a value.
 */
class ReleaseSigning(val storeFile: File, val storePassword: String, val keyAlias: String, val keyPassword: String)

val releaseSigningProperties: File = providers.environmentVariable("UNBUBBLE_SIGNING_PROPERTIES").orNull?.takeIf { it.isNotBlank() }
    ?.let { File(it) } ?: File(System.getProperty("user.home"), ".android-signing/keystore.properties")

val releaseSigning: ReleaseSigning? = if (!releaseSigningProperties.isFile) null else {
    // The repository root: the nearest folder above the Gradle root that holds .git (else two levels up).
    val repoRoot = generateSequence(rootDir.canonicalFile) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
        ?: rootDir.resolve("../..").canonicalFile
    fun File.insideRepo() = canonicalFile.toPath().startsWith(repoRoot.toPath())
    check(!releaseSigningProperties.insideRepo()) { "Signing properties must live outside the repository: $releaseSigningProperties" }
    val p = Properties().apply { releaseSigningProperties.inputStream().use { load(it) } }
    val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { p.getProperty(it).isNullOrBlank() }
    check(missing.isEmpty()) { "Signing properties $releaseSigningProperties lack: ${missing.joinToString()}" }
    val store = File(p.getProperty("storeFile").trim()).let { if (it.isAbsolute) it else File(releaseSigningProperties.parentFile, it.path) }
    check(store.isFile) { "The keystore named by storeFile in $releaseSigningProperties does not exist" }
    check(!store.insideRepo()) { "The keystore must live outside the repository (storeFile in $releaseSigningProperties)" }
    ReleaseSigning(store, p.getProperty("storePassword"), p.getProperty("keyAlias").trim(), p.getProperty("keyPassword"))
}

android {
    namespace = "com.cognitivefirewall.android"
    compileSdk = 37
    buildToolsVersion = "36.1.0"

    defaultConfig {
        // The installed app id is the reverse of the project's domain unbubble.app. It can never change after a store release. The Kotlin namespace above (R, BuildConfig, component class names) stays
        // com.cognitivefirewall.android on purpose. No id suffix: debug and release share this id.
        applicationId = "app.unbubble"
        minSdk = 29
        // 64-bit ARM only. The second model layer (~0.6 GB) needs a 64-bit process, 32-bit ARM cannot be
        // tested (current emulators and test phones are 64-bit only), and the 32-bit ONNX Runtime library was 24 MB
        // of every APK. Phones with a 32-bit-only Android cannot install the app ("requires a 64-bit Android phone").
        ndk { abiFilters += setOf("arm64-v8a") }
        // Video-text reading ships in the preview (build switch on by default); the user switch
        // stays default off behind its own consent, offered once in onboarding. -Psubtitle.ocr.enabled=false still builds without it.
        buildConfigField("boolean", "SUBTITLE_OCR_ENABLED", providers.gradleProperty("subtitle.ocr.enabled").orNull?.toBooleanStrictOrNull()?.toString() ?: "true")
        targetSdk = 36
        versionCode = appVersionMajor * 1_000_000 + appVersionMinor * 10_000 + appVersionPatch * 100 + appVersionBuild
        versionName = "$appVersionMajor.$appVersionMinor.$appVersionPatch"
        // The shipped build is not called a lite edition, so the version name carries no "-lite" marker
        // (the About page shows it); BuildConfig.EDITION and the APK file names still tell the editions apart.
        buildConfigField("String", "EDITION", "\"$appEdition\"")
        // The app runs purely on the phone. No relay URL, no HTTP client, no INTERNET
        // permission in any build type (src/main/AndroidManifest.xml strips the copies libraries merge in).
    }

    signingConfigs {
        // Only when the signing properties file exists (releaseSigning above). Debug builds keep the debug key.
        releaseSigning?.let { s ->
            create("release") {
                storeFile = s.storeFile
                storePassword = s.storePassword
                keyAlias = s.keyAlias
                keyPassword = s.keyPassword
                // v2 + v3 (v3 carries the proof-of-rotation needed if the key is ever replaced; minSdk 29 needs no v1).
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // R8: shrink, optimize and obfuscate code, then drop unused resources. Keep rules: proguard-rules.pro (ONNX Runtime
            // is reached from JNI and by reflection) plus every library's own consumer rules.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // null = an unsigned APK (no signing key on this machine). The debug key never signs a release build.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // No Google-encrypted dependency report in the APK signing block (it is read only by Google Play; a sideloaded,
    // offline app has no use for it, and F-Droid-style reproducible checks reject it).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Per-app language (Android 13+): AGP writes the app's languages (the default resources = en-US, from
    // src/main/res/resources.properties, and values-zh-rCN) into a generated locale config and the manifest's
    // android:localeConfig, so Android's Settings › App languages lists the app and the user can pick 中文（中国）there.
    // The texts shown outside an Activity follow that choice (platform/locale/AppLanguage.kt). Without it the
    // choice was reachable only with `adb shell cmd locale set-app-locales`.
    androidResources {
        generateLocaleConfig = true
    }
    // The bundled models (assets/models, and the OCR models) are stored uncompressed: int8 weights barely compress, the
    // first-run copy then needs no inflating, and the entries stay mappable (AssetManager.openFd) should we ever map them.
    androidResources {
        noCompress += listOf("onnx", "onnx.data")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// R8 + Compose: the Compose compiler plugin adds a Compose group-key mapping to R8's mapping file, so minified Compose stack
// traces can be read back (Android Studio / retrace). The tool org.jetbrains.kotlin:compose-group-mapping:2.4.21 (Maven Central,
// Apache-2.0) is used. Its POM also asks for kotlin-stdlib 2.2.21 and
// asm-tree 9.9.1; its classpath uses versions already in this build (kotlin-stdlib = the
// Kotlin version, ASM 9.9) instead of downloading more. It runs at build time only; nothing of it ships in the APK.
composeCompiler {
    includeComposeMappingFile.set(true)
}
configurations.matching { it.name == "composeMappingProducerClasspath" }.configureEach {
    resolutionStrategy.eachDependency {
        when {
            requested.group == "org.ow2.asm" -> useVersion("9.9")
            requested.group == "org.jetbrains.kotlin" && requested.name.startsWith("kotlin-stdlib") -> useVersion(libs.versions.kotlin.get())
        }
    }
}

// Shared cross-platform conformance vectors (the TypeScript core is the reference implementation).
android.sourceSets.getByName("test").resources.srcDir("../../../packages/contracts/vectors")

// ONNX Runtime: exactly ONE version for the whole app, com.microsoft.onnxruntime:onnxruntime-android:1.31.1 from
// Maven Central (libs.onnxruntime.android; resolved with the normal Maven coordinate, no mavenLocal()).
// It ships in EVERY build type: PP-OCR v6-tiny (platform/ocr/SharedOcr) is the only OCR engine (window screenshots, recording
// frames, manual images, video subtitles) and it runs the bundled layer-1 model. ML Kit and with it every
// Google Play services / Firebase / datatransport artifact are gone (nothing may report to Google).
/** The only ABI the app ships: 64-bit ARM. Kept in step with defaultConfig.ndk.abiFilters; the APK check enforces it. */
val shippedAbis = listOf("arm64-v8a")

val onnxRuntimeAarSha256 = "d4d50660300ed2c4f38ffdfd5ab5bfa3a22f995f282dda24f42ea3ea55467b49" // the pinned onnxruntime-android 1.31.1 AAR

/** Groups that must never be on a runtime classpath: ML Kit, Google Play services, Firebase, datatransport, ODML. */
val forbiddenGroups = listOf("com.google.mlkit", "com.google.android.gms", "com.google.firebase", "com.google.android.datatransport", "com.google.android.odml")

/** The same libraries' class packages, in case another artifact repackages them. */
val forbiddenClassPrefixes = forbiddenGroups.map { it.replace('.', '/') + "/" }

/** Entry names of a jar, or of an aar and of the jars inside it (classes.jar and the jars under libs/). */
fun archiveEntryNames(file: File): List<String> = ZipFile(file).use { zip ->
    zip.entries().asSequence().flatMap { entry ->
        if (file.extension == "aar" && entry.name.endsWith(".jar")) {
            ZipInputStream(zip.getInputStream(entry)).use { nested ->
                generateSequence { nested.nextEntry }.map { "${entry.name}!/${it.name}" }.toList()
            }.asSequence() + entry.name
        } else sequenceOf(entry.name)
    }.toList()
}

/**
 * Runtime guard for one variant (runs before its build): (1) no forbidden module anywhere in the resolved dependency graph,
 * (2) no forbidden class inside any resolved artifact, (3) exactly one ONNX Runtime, onnxruntime-android 1.31.1, pinned by
 * SHA-256, the shipped ABI (arm64-v8a) present and its JNI libraries' PT_LOAD segments 16 KB aligned (Android's 16 KB
 * page-size requirement).
 */
fun verifyRuntimeClasspath(configurationName: String) {
    val configuration = configurations.getByName(configurationName)
    val modules = configuration.incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
    val forbidden = modules.filter { m -> forbiddenGroups.any { g -> m.group == g || m.group.startsWith("$g.") } }
    check(forbidden.isEmpty()) {
        "No ML Kit / Google Play services / Firebase / datatransport / ODML artifact may be on $configurationName: " +
            forbidden.joinToString { "${it.group}:${it.name}:${it.version}" }
    }
    val artifacts = configuration.incoming.artifacts.artifacts
    for (artifact in artifacts.filter { it.file.extension in setOf("jar", "aar") }) {
        val hit = archiveEntryNames(artifact.file).firstOrNull { name -> forbiddenClassPrefixes.any { name.substringAfter("!/").startsWith(it) } }
        check(hit == null) { "Forbidden Google class $hit inside ${artifact.file.name} on $configurationName" }
    }
    val ort = artifacts.filter { a ->
        val id = a.id.componentIdentifier
        a.file.name.contains("onnxruntime", ignoreCase = true) ||
            (id is org.gradle.api.artifacts.component.ModuleComponentIdentifier && id.group == "com.microsoft.onnxruntime")
    }
    val ortIds = ort.map { it.id.componentIdentifier.displayName }
    check(ortIds == listOf("com.microsoft.onnxruntime:onnxruntime-android:${libs.versions.onnxruntime.get()}") &&
        ort.single().file.name == "onnxruntime-android-${libs.versions.onnxruntime.get()}.aar") {
        "Exactly one ONNX Runtime (onnxruntime-android ${libs.versions.onnxruntime.get()}) expected on $configurationName: $ortIds"
    }
    val aar = ort.single().file
    val sha256 = MessageDigest.getInstance("SHA-256").digest(aar.readBytes()).joinToString("") { "%02x".format(it) }
    check(sha256 == onnxRuntimeAarSha256) { "ONNX Runtime requires the verified onnxruntime-android 1.31.1 AAR (sha256 $sha256)" }
    ZipFile(aar).use { zip ->
        for (abi in shippedAbis) {
            val jni = zip.entries().asSequence().filter { it.name.startsWith("jni/$abi/") && it.name.endsWith(".so") }.toList()
            check(jni.isNotEmpty()) { "Missing runtime ABI: $abi" }
            for (entry in jni) {
                val data = zip.getInputStream(entry).readBytes()
                val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                check(data[0] == 0x7f.toByte() && data[1] == 'E'.code.toByte()) { "Invalid ELF" }
                val elf64 = data[4] == 2.toByte()
                val off = if (elf64) buf.getLong(32).toInt() else buf.getInt(28)
                val size = buf.getShort(if (elf64) 54 else 42).toInt() and 0xffff
                val count = buf.getShort(if (elf64) 56 else 44).toInt() and 0xffff
                for (i in 0 until count) {
                    val header = off + i * size
                    if (buf.getInt(header) == 1) {
                        val alignment = if (elf64) buf.getLong(header + 48) else buf.getInt(header + 28).toLong()
                        check(alignment >= 16384) { "Runtime PT_LOAD is not 16 KB aligned: ${entry.name}" }
                    }
                }
            }
        }
    }
    println("$configurationName: no Google Play services / ML Kit / Firebase; ONNX Runtime ${libs.versions.onnxruntime.get()} pinned (${modules.size} modules)")
}

// The guard runs before every debug and release build (preDebugBuild / preReleaseBuild), so no APK can be assembled with a
// forbidden artifact or another ONNX Runtime.
val verifyReleaseRuntime = tasks.register("verifyReleaseRuntime") {
    group = "verification"
    description = "Fails if ML Kit / Play services / Firebase is on releaseRuntimeClasspath; pins ONNX Runtime 1.31.1."
    doLast { verifyRuntimeClasspath("releaseRuntimeClasspath") }
}
val verifyDebugRuntime = tasks.register("verifyDebugRuntime") {
    group = "verification"
    description = "Fails if ML Kit / Play services / Firebase is on debugRuntimeClasspath; pins ONNX Runtime 1.31.1."
    doLast { verifyRuntimeClasspath("debugRuntimeClasspath") }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyReleaseRuntime) }
tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(verifyDebugRuntime) }

/*
 * Bundled models (both model layers ship inside the APK; the product never downloads). They live
 * under src/main/assets/models/<bundle>/ and model-bundle.json (schema model-bundle-1, platform/models/ModelBundle.kt) lists
 * every file with its exact size and sha256. Only listed, matching files may be bundled:
 *  - verifyModelBundle (before every build, incl. unit tests): exactly one bundle directory, every file in it listed and every
 *    listed file present with the listed size and sha256;
 *  - verify<Variant>ApkModels (after packaging, part of assemble<Variant>): the APK carries exactly the files its own index
 *    lists, byte-identical (sha256) and model files stored uncompressed, and no model file anywhere else in the APK (only the
 *    pinned PP-OCR models under assets/subtitle-ocr). -Pmodels.requireReal=true also fails a placeholder bundle (use it for the
 *    APK that is handed out).
 */
data class BundleIndexEntry(val path: String, val bytes: Long, val sha256: String)
data class BundleIndex(val bundle: String, val placeholder: Boolean, val files: List<BundleIndexEntry>, val layers: Set<String>, val edition: String?)

val modelAssetsDir: File = file("src/main/assets/models")
val modelSuffixes = listOf(".onnx", ".onnx.data", ".ort", ".tflite", ".safetensors", ".gguf", ".pt", ".pth", ".ckpt")
val requireRealModels: Boolean = providers.gradleProperty("models.requireReal").orNull?.toBooleanStrictOrNull() ?: false

fun parseBundleIndex(text: String, where: String): BundleIndex {
    val idx = groovy.json.JsonSlurper().parseText(text) as? Map<*, *> ?: error("$where: not a JSON object")
    check(idx["schema"] == "model-bundle-1") { "$where: schema must be model-bundle-1" }
    val layers = idx["layers"] as? Map<*, *> ?: error("$where: no layers")
    val files = layers.values.flatMap { layer ->
        ((layer as Map<*, *>)["files"] as List<*>).map { f ->
            f as Map<*, *>
            BundleIndexEntry(f["path"] as String, (f["bytes"] as Number).toLong(), f["sha256"] as String)
        }
    }
    check(files.map { it.path }.toSet().size == files.size) { "$where: a path is listed twice" }
    return BundleIndex(idx["bundle"] as String, idx["placeholder"] == true, files, layers.keys.map { it as String }.toSet(), idx["edition"] as? String)
}

fun sizeAndSha256(input: InputStream): Pair<Long, String> {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(1 shl 20)
    var n = 0L
    while (true) {
        val r = input.read(buf)
        if (r < 0) break
        digest.update(buf, 0, r)
        n += r
    }
    return n to digest.digest().joinToString("") { "%02x".format(it) }
}

val verifyModelBundle = tasks.register("verifyModelBundle") {
    group = "verification"
    description = "Fails unless every file under src/main/assets/models is listed in its model-bundle.json with the same size and sha256."
    inputs.files(fileTree(modelAssetsDir))
    doLast {
        val top = modelAssetsDir.listFiles().orEmpty()
        check(top.all { it.isDirectory } && top.size <= 1) { "assets/models must hold exactly one bundle directory and nothing else: ${top.map { it.name }}" }
        for (dir in top) {
            val indexFile = File(dir, "model-bundle.json")
            check(indexFile.isFile) { "assets/models/${dir.name} has no model-bundle.json" }
            val index = parseBundleIndex(indexFile.readText(), indexFile.path)
            check(index.bundle == dir.name) { "${indexFile.path}: bundle ${index.bundle} != directory ${dir.name}" }
            val present = dir.walkTopDown().filter { it.isFile && it != indexFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
            val listed = index.files.map { it.path }.toSet()
            check(present == listed) { "assets/models/${dir.name}: not listed ${present - listed}; listed but missing ${listed - present}" }
            for (e in index.files) {
                val (n, sha) = File(dir, e.path).inputStream().use { sizeAndSha256(it) }
                check(n == e.bytes && sha == e.sha256) { "assets/models/${dir.name}/${e.path}: index says ${e.bytes} B sha256 ${e.sha256}, file is $n B $sha" }
            }
            if (index.placeholder) logger.warn("assets/models/${dir.name}: PLACEHOLDER bundle (no model yet; packaging test only)")
            // Fail early (the APK check below says it again): a real full-edition APK needs both layers.
            if (requireRealModels && !index.placeholder) check(liteEdition || "l2" in index.layers) {
                "assets/models/${dir.name} has no layer 2: the full edition needs both layers (-Pmodels.requireReal=true); " +
                    "a layer-1-only bundle builds the lite edition (-Papp.edition=lite)"
            }
        }
    }
}
tasks.matching { it.name == "preDebugBuild" || it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyModelBundle) }

fun verifyApkModels(apk: File) = ZipFile(apk).use { zip ->
    val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
    val indexes = entries.filter { Regex("""assets/models/[^/]+/model-bundle\.json""").matches(it.name) }
    val bundled = entries.filter { it.name.startsWith("assets/models/") }
    check(indexes.size <= 1) { "${apk.name}: more than one model bundle" }
    if (indexes.isEmpty()) check(bundled.isEmpty()) { "${apk.name}: model files without a bundle index: ${bundled.map { it.name }}" }
    indexes.singleOrNull()?.let { indexEntry ->
        val prefix = indexEntry.name.substringBeforeLast('/') + "/"
        val index = zip.getInputStream(indexEntry).use { parseBundleIndex(it.readBytes().toString(Charsets.UTF_8), "${apk.name}!/${indexEntry.name}") }
        val expected = index.files.associateBy { prefix + it.path }
        val actual = bundled.filter { it != indexEntry }.associateBy { it.name }
        check(actual.keys == expected.keys) { "${apk.name}: not listed ${actual.keys - expected.keys}; listed but missing ${expected.keys - actual.keys}" }
        for ((name, e) in expected) {
            val z = actual.getValue(name)
            check(z.method == ZipEntry.STORED || modelSuffixes.none { name.endsWith(it) }) { "${apk.name}: $name is compressed (noCompress)" }
            val (n, sha) = zip.getInputStream(z).use { sizeAndSha256(it) }
            check(n == e.bytes && sha == e.sha256) { "${apk.name}: $name differs from the index ($n B, $sha)" }
        }
        if (index.placeholder) {
            check(!requireRealModels) { "${apk.name} carries the PLACEHOLDER model bundle (-Pmodels.requireReal=true)" }
            logger.warn("${apk.name}: PLACEHOLDER model bundle (no model yet): not an APK to hand out")
        }
        // Edition. Lite: never layer 2 (LiteModelAssetsTask removed it), the index says so. Full with
        // -Pmodels.requireReal=true: both layers (a layer-1-only bundle is the lite edition's, not a degraded full APK).
        if (liteEdition) {
            check("l2" !in index.layers && expected.keys.none { it.startsWith(prefix + "l2/") }) { "${apk.name}: the lite edition carries layer 2" }
            check(index.edition == "lite") { "${apk.name}: the lite edition's bundle index lacks \"edition\": \"lite\"" }
        } else check(index.edition == null) { "${apk.name}: the full edition carries an edition-rewritten bundle index (${index.edition})" }
        if (requireRealModels) {
            check("l1" in index.layers) { "${apk.name}: no layer 1 in the bundle (-Pmodels.requireReal=true)" }
            check(liteEdition || "l2" in index.layers) {
                "${apk.name}: the full edition needs both layers (-Pmodels.requireReal=true); a layer-1-only bundle builds the lite edition (-Papp.edition=lite)"
            }
        }
    }
    val stray = entries.filter { e -> !e.name.startsWith("assets/models/") && !e.name.startsWith("assets/subtitle-ocr/") && modelSuffixes.any { e.name.endsWith(it) } }
    check(stray.isEmpty()) { "${apk.name}: model files outside assets/models: ${stray.map { it.name }}" }
    // Native code for 64-bit ARM only.
    val abis = entries.filter { it.name.startsWith("lib/") }.map { it.name.split('/')[1] }.toSet()
    check(abis == shippedAbis.toSet()) { "${apk.name}: native ABIs $abis, expected $shippedAbis only" }
    println("${apk.name}: bundled models match their index (${bundled.size} files under assets/models; edition $appEdition)")
}

/**
 * Lite edition only: the variant's merged assets minus layer 2. Copies everything except assets/models/<bundle>/l2/ and writes
 * that bundle's model-bundle.json without the l2 layer and with "edition": "lite" (every other field, file entry and sha256
 * unchanged, so the layer-1 copy on the phone and its check are the same as in the full edition). A bundle that has no layer 2
 * (drop-in-model.sh --l1-only) passes through with the same rewrite.
 */
abstract class LiteModelAssetsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val input: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        val src = input.get().asFile
        val out = output.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val bundles = File(src, "models").listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.toSet()
        var dropped = 0
        src.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(src).invariantSeparatorsPath
            val parts = rel.split('/')
            val inBundle = parts.size >= 3 && parts[0] == "models" && parts[1] in bundles
            when {
                inBundle && parts.size >= 4 && parts[2] == "l2" -> dropped++
                inBundle && parts.size == 3 && parts[2] == "model-bundle.json" -> {
                    @Suppress("UNCHECKED_CAST")
                    val idx = groovy.json.JsonSlurper().parseText(f.readText()) as MutableMap<String, Any?>
                    (idx["layers"] as MutableMap<*, *>).remove("l2")
                    idx["edition"] = "lite"
                    File(out, rel).apply { parentFile.mkdirs() }.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(idx)) + "\n")
                }
                else -> f.copyTo(File(out, rel), overwrite = true)
            }
        }
        logger.lifecycle("lite edition: layer 2 left out of the APK ($dropped files), bundle index rewritten (edition lite)")
    }
}

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val apkDir = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK)
        val loader = variant.artifacts.getBuiltArtifactsLoader()
        val verify = tasks.register("verify${cap}ApkModels") {
            group = "verification"
            description = "Fails unless the ${variant.name} APK carries exactly the model files its bundle index lists (sha256, uncompressed) and arm64-v8a native code only."
            inputs.files(apkDir)
            doLast {
                // Only the APKs this run built (output-metadata.json): the other edition's APK may sit in the same folder.
                val built = loader.load(apkDir.get())?.elements?.map { File(it.outputFile) }
                    ?: apkDir.get().asFile.listFiles().orEmpty().filter { it.isFile && it.extension == "apk" && it.name.startsWith("$apkStem-${variant.name}") }
                check(built.isNotEmpty()) { "no ${variant.name} APK in ${apkDir.get().asFile}" }
                built.forEach { verifyApkModels(it) }
            }
        }
        tasks.matching { it.name == "assemble$cap" }.configureEach { dependsOn(verify) }
        if (liteEdition) {
            val strip = tasks.register<LiteModelAssetsTask>("strip${cap}Layer2Assets")
            variant.artifacts.use(strip).wiredWithDirectories(LiteModelAssetsTask::input, LiteModelAssetsTask::output)
                .toTransform(com.android.build.api.artifact.SingleArtifact.ASSETS)
        }
    }
}

// Say at the end of every release assemble whether the APK is signed (an unsigned APK cannot be installed).
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doLast {
        if (releaseSigning == null) logger.warn(
            "\n*** Release APK is UNSIGNED (build/outputs/apk/release/$apkStem-release-unsigned.apk) and cannot be installed: no signing " +
                "properties at $releaseSigningProperties (or \$UNBUBBLE_SIGNING_PROPERTIES). To sign: docs/dev/SIGNING_GUIDE_zh.md\n",
        ) else logger.lifecycle("Release APK signed with the key named in $releaseSigningProperties (build/outputs/apk/release/$apkStem-release.apk)")
    }
}

dependencies {
    // ONNX Runtime 1.31.1 (see above), every build type: the PP-OCR engine's reflection bridge (platform/subtitle/OrtBridge.kt)
    // and the bundled layer-1 model.
    implementation(libs.onnxruntime.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // "Look it up": opens the search in a Custom Tab drawn by the user's own browser (the browser makes the request;
    // the app keeps no network permission). androidx.browser 1.10.0, Google Maven, Apache-2.0.
    implementation(libs.androidx.browser)
    // No compose ui-tooling: it merges an EXPORTED androidx.compose.ui.tooling.PreviewActivity into debug
    // builds (any app could launch it) and this project has no @Preview functions.

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
