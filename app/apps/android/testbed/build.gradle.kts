import groovy.json.JsonOutput
import groovy.json.JsonSlurper

/*
 * DEBUG-ONLY emulator testbed (never shipped, never a dependency of :app).
 *
 * A scrolling feed of SYNTHETIC posts taken verbatim from tests/fixtures/{en,zh}/claims.jsonl (all rows there are
 * synthetic; fake names, fake ids) rendered as plain TextViews, plus one image card whose text is drawn into a
 * bitmap (no accessible text) to exercise the reading companion's window-screenshot OCR path. The `bank` flavor is a
 * second package (`…testbed.bankdemo`, matches the blocked-tier token "bank") with a fake bank screen, used to check
 * that the app picker refuses it and that it is never read. Release variants are disabled.
 * Feed flavor only (src/feed, A21 phase 1 / E7): a WebView screen with a long SYNTHETIC article (ArticleActivity) and an
 * accessibility-service structure probe (E7ProbeService, counts only) that runs the app's own on-screen rule: the
 * pure file app/.../platform/accessibility/ScreenTextWalk.kt is copied into this module's generated sources.
 * Feed flavor only (src/feed, A23 C8 / D12): native end-of-article screens (a recycled list with and without paging, a
 * Compose LazyColumn, one long TextView, non-recycled rows in a ScrollView, a feed of short posts) and an accessibility
 * structure probe (C8ProbeService, counts and booleans only) of the end-of-article signals.
 */
plugins {
    alias(libs.plugins.android.application)
    // C8: the Compose LazyColumn article (feed flavor only).
    alias(libs.plugins.kotlin.compose)
}

/** Fixture ids shown in the feed, in order. Text is copied from the fixture files at build time. */
val feedPostIds = listOf(
    "en-059", // everyday chat (no claim)
    "en-165", // unsourced claim + numbers without context
    "zh-065", // everyday chat
    "en-089", // opinion
    "zh-130", // unsourced claim
    "en-001", // investment scam (expect scam alert)
    "zh-088", // opinion
    "en-180", // one-sided framing
    "zh-179", // one-sided framing
    "en-174", // causal leap
    "zh-001", // investment / romance scam
    // Nudge threshold 75 on factual_claim AND mixed: with the MOCK relay these two reach the default threshold from
    // TEXT (the posts above stay below 75 under the mock heuristics). Mock answers after the device claim selection:
    "zh-199", // mock: mixed, evidence gap 75 (exactly at the default threshold)
    "en-029", // mock: factual_claim, evidence gap 75, politics_government
)

/** Fixture id whose text is drawn into the bitmap of the image card (inserted after the 3rd post). */
val imageCardId = "en-166"

abstract class GenerateTestbedFeed : DefaultTask() {
    @get:InputFiles
    abstract val fixtures: ConfigurableFileCollection

    @get:Input
    abstract val postIds: ListProperty<String>

    @get:Input
    abstract val imageId: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val byId = mutableMapOf<String, Map<*, *>>()
        fixtures.files.forEach { file ->
            file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
                val row = JsonSlurper().parseText(line) as Map<*, *>
                byId[row["id"] as String] = row
            }
        }
        fun entry(id: String, kind: String): Map<String, Any?> {
            val row = byId[id] ?: throw GradleException("testbed: fixture $id not found")
            return mapOf("id" to id, "kind" to kind, "lang" to row["lang"], "surface" to row["surface"], "text" to row["text"])
        }
        val posts = postIds.get().map { entry(it, "text") }.toMutableList()
        posts.add(minOf(3, posts.size), entry(imageId.get(), "image"))
        val dir = outputDir.get().asFile
        dir.mkdirs()
        File(dir, "feed.json").writeText(JsonOutput.toJson(posts), Charsets.UTF_8)
    }
}

/**
 * Copies the app's pure on-screen rule (no Android or app imports) so the E7 probe runs exactly the app's code. Only
 * the package line changes (to `com.cognitivefirewall.testbed.screenwalk`): the testbed never names the app's id or
 * namespace (ManifestPolicyTest).
 */
abstract class CopyScreenTextWalk : DefaultTask() {
    @get:InputFile
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val text = source.get().asFile.readText(Charsets.UTF_8)
        val from = "package com.cognitivefirewall.android.platform.accessibility\n"
        if (!text.startsWith(from) || text.contains("\nimport ")) throw GradleException("ScreenTextWalk.kt: unexpected package line or imports")
        val root = outputDir.get().asFile
        root.deleteRecursively()
        val dir = root.resolve("com/cognitivefirewall/testbed/screenwalk")
        dir.mkdirs()
        dir.resolve("ScreenTextWalk.kt").writeText("package com.cognitivefirewall.testbed.screenwalk\n" + text.removePrefix(from), Charsets.UTF_8)
    }
}

val copyScreenTextWalk = tasks.register<CopyScreenTextWalk>("copyScreenTextWalk") {
    source.set(rootProject.file("app/src/main/java/com/cognitivefirewall/android/platform/accessibility/ScreenTextWalk.kt"))
    outputDir.set(layout.buildDirectory.dir("generated/screenTextWalk"))
}

val generateFeed = tasks.register<GenerateTestbedFeed>("generateTestbedFeed") {
    fixtures.from(
        rootProject.file("../../tests/fixtures/en/claims.jsonl"),
        rootProject.file("../../tests/fixtures/zh/claims.jsonl"),
    )
    postIds.set(feedPostIds)
    imageId.set(imageCardId)
    outputDir.set(layout.buildDirectory.dir("generated/testbedFeed"))
}

android {
    namespace = "com.cognitivefirewall.testbed"
    compileSdk = 37
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.cognitivefirewall.testbed"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-testbed"
    }

    flavorDimensions += "surface"
    productFlavors {
        create("feed") {
            dimension = "surface"
            resValue("string", "testbed_label", "CF Testbed")
        }
        create("bank") {
            dimension = "surface"
            applicationId = "com.cognitivefirewall.testbed.bankdemo"
            resValue("string", "testbed_label", "CF Testbed Bank")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    // Never shipped: only debug variants exist.
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(generateFeed, GenerateTestbedFeed::outputDir)
        if (variant.flavorName == "feed") {
            variant.sources.kotlin?.addGeneratedSourceDirectory(copyScreenTextWalk, CopyScreenTextWalk::outputDir)
        }
    }
}

dependencies {
    // C8 Compose screen (src/feed only; the bank flavor has the same libraries on its classpath because the Compose
    // compiler plugin needs the runtime in every variant). The app's own versions (libs.versions.toml), so that everything
    // resolves from the build's offline dependency cache. Debug-only testbed: never shipped.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation("androidx.compose.foundation:foundation")
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    // The versions the app's own graph resolves to (navigation / serialization raise them there): in the offline cache.
    constraints {
        implementation("androidx.startup:startup-runtime:1.2.0")
        implementation("androidx.savedstate:savedstate:1.5.0")
        implementation("androidx.savedstate:savedstate-ktx:1.5.0")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.11.0")
    }
}

dependencies {
    testImplementation(libs.junit)
}
