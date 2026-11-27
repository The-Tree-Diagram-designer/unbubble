package com.cognitivefirewall.android

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Privacy / Google Play policy checks on the manifests, XML configs and build script (static, JVM):
 * - permissions: never QUERY_ALL_PACKAGES, SYSTEM_ALERT_WINDOW, PACKAGE_USAGE_STATS, boot, audio, storage;
 * - NO NETWORK: no INTERNET / network-state permission in the source or any merged manifest (the
 *   copies libraries merge in are stripped with tools:node="remove"), no network client in any source set, no relay URL
 *   in the build script;
 * - NO GOOGLE PLAY SERVICES: no ML Kit / Play services / Firebase / datatransport / ODML dependency in the catalog
 *   or build script, no such component or meta-data in any merged manifest, and the build script keeps its runtime guard;
 * - exported components: only the launcher and the share target (plus androidx's DUMP-protected
 *   profile installer in the merged manifest and the debug-only DUMP fixture receivers, incl. the reminder sample receiver);
 * - the capture service declares foregroundServiceType=mediaProjection;
 * - ONNX Runtime's telemetry initializer is removed, no exported PreviewActivity;
 * - one strict network security config (no cleartext) for every build type, kept as defence in depth;
 * - isAccessibilityTool is false; the accessibility service needs BIND_ACCESSIBILITY_SERVICE.
 * The MERGED manifest is checked too when the build produced it (it does before unit tests run).
 */
class ManifestPolicyTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found from ${File(".").absolutePath}")

    private fun parse(f: File): Document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f)

    private fun Element.android(name: String): String? = getAttributeNS(ANDROID_NS, name).takeIf { hasAttributeNS(ANDROID_NS, name) }

    private fun elements(doc: Document, tag: String): List<Element> =
        (0 until doc.getElementsByTagName(tag).length).map { doc.getElementsByTagName(tag).item(it) as Element }

    private fun permissions(doc: Document): Set<String> = elements(doc, "uses-permission").mapNotNull { it.android("name") }.toSet()

    /** Permissions the manifest requests (a `tools:node="remove"` entry strips a library's copy instead). */
    private fun requested(doc: Document): Set<String> =
        elements(doc, "uses-permission").filter { it.getAttributeNS(TOOLS_NS, "node") != "remove" }.mapNotNull { it.android("name") }.toSet()

    /** The app must not be able to open a network socket, nor look at the network. */
    private val networkPermissions = setOf(
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_NETWORK_STATE",
        "android.permission.CHANGE_WIFI_STATE",
        "android.permission.NEARBY_WIFI_DEVICES",
    )

    private val forbiddenPermissions = setOf(
        "android.permission.QUERY_ALL_PACKAGES",
        "android.permission.SYSTEM_ALERT_WINDOW",
        "android.permission.PACKAGE_USAGE_STATS",
        "android.permission.RECEIVE_BOOT_COMPLETED",
        "android.permission.RECORD_AUDIO",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.READ_CONTACTS",
        "android.permission.READ_SMS",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        "com.google.android.gms.permission.AD_ID",
    )

    private val ourPrefix = "com.cognitivefirewall.android"

    private fun fqcn(name: String?): String = when {
        name == null -> ""
        name.startsWith(".") -> ourPrefix + name
        else -> name
    }

    private fun exportedComponents(doc: Document): List<Pair<String, Element>> =
        listOf("activity", "activity-alias", "service", "receiver", "provider").flatMap { tag ->
            elements(doc, tag).filter { it.android("exported") == "true" }.map { fqcn(it.android("name")) to it }
        }

    /** Components, meta-data and libraries named after Google Play services / ML Kit / Firebase / datatransport / ODML. */
    private fun googleComponents(doc: Document): List<String> =
        listOf("activity", "activity-alias", "service", "receiver", "provider", "meta-data", "uses-library").flatMap { tag ->
            elements(doc, tag).mapNotNull { it.android("name") }.filter { name -> GOOGLE_PREFIXES.any { name.startsWith(it) } }.map { "$tag $it" }
        }

    @Test
    fun sourceManifestPermissionsAndComponents() {
        val doc = parse(File(appDir, "src/main/AndroidManifest.xml"))
        assertEquals(
            setOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
                "android.permission.POST_NOTIFICATIONS",
            ),
            requested(doc),
        )
        // The network permissions that libraries (ONNX Runtime's AAR manifest) merge in are stripped.
        val stripped = elements(doc, "uses-permission").filter { it.getAttributeNS(TOOLS_NS, "node") == "remove" }.mapNotNull { it.android("name") }.toSet()
        assertEquals(setOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"), stripped)
        assertEquals(
            setOf("$ourPrefix.MainActivity", "$ourPrefix.ShareAnalyzeActivity", TILE),
            exportedComponents(doc).map { it.first }.toSet(),
        )
        for (tag in listOf("service", "receiver", "provider")) {
            for (e in elements(doc, tag).filter { fqcn(it.android("name")).startsWith(ourPrefix) && fqcn(it.android("name")) != TILE }) {
                assertEquals("${e.android("name")} must declare exported=false", "false", e.android("exported"))
            }
        }
        // The Quick Settings tile is exported ONLY to the system (signature|privileged permission).
        val tile = elements(doc, "service").single { fqcn(it.android("name")) == TILE }
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.android("permission"))
        val capture = elements(doc, "service").single { it.android("name") == ".platform.capture.ProtectionCaptureService" }
        assertEquals("mediaProjection", capture.android("foregroundServiceType"))
        val a11y = elements(doc, "service").single { it.android("name") == ".platform.accessibility.CfAccessibilityService" }
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", a11y.android("permission"))
        val app = elements(doc, "application").single()
        assertEquals("false", app.android("allowBackup"))
        assertEquals("@xml/network_security_config", app.android("networkSecurityConfig"))
        assertTrue("an app icon is declared", app.android("icon") != null)
        // Nothing from Google Play services / ML Kit / Firebase is named (or needs removing) any more.
        assertTrue("no Google Play services component named in the source manifest", googleComponents(doc).isEmpty())
    }

    /**
     * Package visibility only through the HOME and MAIN/LAUNCHER intents (never QUERY_ALL_PACKAGES), plus the Custom
     * Tabs service that finds the browser drawing "Look it up".
     */
    @Test
    fun packageVisibilityIsOnlyTheHomeAndLauncherIntents() {
        val doc = parse(File(appDir, "src/main/AndroidManifest.xml"))
        val queries = elements(doc, "queries")
        assertEquals(1, queries.size)
        val q = queries.single()
        val children = (0 until q.childNodes.length).map { q.childNodes.item(it) }.filterIsInstance<Element>()
        assertTrue("only <intent> entries (no <package> or <provider>)", children.all { it.tagName == "intent" })
        val intents = children.map { intent ->
            val actions = (0 until intent.getElementsByTagName("action").length).map { (intent.getElementsByTagName("action").item(it) as Element).android("name") }
            val categories = (0 until intent.getElementsByTagName("category").length).map { (intent.getElementsByTagName("category").item(it) as Element).android("name") }
            assertTrue("no data filters", intent.getElementsByTagName("data").length == 0)
            actions to categories
        }.toSet()
        assertEquals(
            setOf(
                listOf("android.intent.action.MAIN") to listOf("android.intent.category.HOME"),
                listOf("android.intent.action.MAIN") to listOf("android.intent.category.LAUNCHER"),
                listOf("android.support.customtabs.action.CustomTabsService") to emptyList(),
            ),
            intents,
        )
        assertFalse(permissions(doc).contains("android.permission.QUERY_ALL_PACKAGES"))
    }

    /**
     * The merged RELEASE manifest (what a release APK installs) has no network permission. Never skipped: a missing
     * merged manifest fails (tools/dev/android/check.sh builds both before the unit tests; by hand: run
     * :app:processReleaseMainManifest :app:processDebugMainManifest first).
     */
    @Test
    fun mergedReleaseManifestHasNoInternetPermission() {
        val f = mergedManifest("release")
        assertTrue("no merged release manifest at ${f.path}: run :app:processReleaseMainManifest (check.sh does) before the tests", f.isFile)
        val perms = permissions(parse(f))
        assertFalse("INTERNET in the merged release manifest", "android.permission.INTERNET" in perms)
        assertTrue("network permissions in the merged release manifest: ${perms intersect networkPermissions}", (perms intersect networkPermissions).isEmpty())
    }

    private fun mergedManifest(variant: String): File =
        File(appDir, "build/intermediates/merged_manifest/$variant/process${variant.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml")

    @Test
    fun mergedManifestsKeepThePolicy() {
        val all = listOf("debug", "release").map(::mergedManifest)
        // Never a silent skip. Both merged manifests must exist (check.sh builds them before the unit tests).
        val missing = all.filterNot { it.isFile }
        assertTrue("merged manifests missing: ${missing.map { it.path }}; run :app:processDebugMainManifest :app:processReleaseMainManifest first", missing.isEmpty())
        val merged = all
        for (f in merged) {
            val doc = parse(f)
            val bad = permissions(doc) intersect forbiddenPermissions
            assertTrue("forbidden permissions in ${f.path}: $bad", bad.isEmpty())
            // No network permission survives the merge, in debug and in release.
            val net = permissions(doc) intersect networkPermissions
            assertTrue("network permissions in ${f.path}: $net", net.isEmpty())
            // No Google Play services / ML Kit / Firebase / datatransport / ODML service, receiver, provider,
            // activity, meta-data or library survives the merge.
            val google = googleComponents(doc)
            assertTrue("Google Play services / ML Kit / Firebase components in ${f.path}: $google", google.isEmpty())
            val exported = exportedComponents(doc)
            for ((name, e) in exported) {
                val allowed = name == "$ourPrefix.MainActivity" || name == "$ourPrefix.ShareAnalyzeActivity" ||
                    (name == TILE && e.android("permission") == "android.permission.BIND_QUICK_SETTINGS_TILE") ||
                    (f.invariantSeparatorsPath.contains("/merged_manifest/debug/") &&
                        (name == "$ourPrefix.debug.setup.SubtitleTestSetupReceiver" || name == "$ourPrefix.debug.setup.ReadingTestSetupReceiver" ||
                            name == "$ourPrefix.debug.freetier.FreeTierBenchReceiver" || name == "$ourPrefix.debug.ocr.OcrProbeReceiver" ||
                            name == "$ourPrefix.debug.reminder.ReminderSampleReceiver") &&
                        e.android("permission") == "android.permission.DUMP") ||
                    // androidx profile installer: only callable by holders of the signature|privileged DUMP permission.
                    (name == "androidx.profileinstaller.ProfileInstallReceiver" && e.android("permission") == "android.permission.DUMP")
                if (!allowed) fail("unexpected exported component $name in ${f.path}")
            }
            assertFalse("compose ui-tooling PreviewActivity must not be merged", exported.any { it.first.endsWith("PreviewActivity") })
            // free tier: ONNX Runtime's telemetry initializer (a Microsoft 1DS HTTP client) must never be merged
            assertTrue("ORT telemetry initializer must be removed", elements(doc, "provider").none { it.android("name") == "ai.onnxruntime.TelemetryInitializer" })
            println("ManifestPolicyTest: merged manifest checked: ${f.parentFile.parentFile.name}")
        }
    }

    /**
     * The 24-hour history excerpts (and everything else in app storage) never leave the device through Auto
     * Backup or device-to-device transfer: allowBackup and fullBackupContent are false (Android 11 and lower), and the
     * Android 12+ data extraction rules exclude every domain for both cloud backup and device transfer, with no include.
     * No other source set may override this (debug builds included); the merged manifests keep it.
     */
    @Test
    fun noBackupAndNoDeviceTransferForAnyAppData() {
        val app = elements(parse(File(appDir, "src/main/AndroidManifest.xml")), "application").single()
        assertEquals("false", app.android("allowBackup"))
        assertEquals("false", app.android("fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.android("dataExtractionRules"))
        val rules = parse(File(appDir, "src/main/res/xml/data_extraction_rules.xml"))
        assertEquals("data-extraction-rules", rules.documentElement.tagName)
        assertTrue("no include anywhere", elements(rules, "include").isEmpty())
        val domains = setOf("root", "file", "database", "sharedpref", "external")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val s = elements(rules, section).single()
            val excluded = (0 until s.getElementsByTagName("exclude").length).map { s.getElementsByTagName("exclude").item(it) as Element }
            assertEquals("$section excludes every domain", domains, excluded.filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet())
        }
        // Debug may add its DUMP fixture component, but no source set may override application backup policy.
        val others = File(appDir, "src").listFiles().orEmpty().filter { it.isDirectory && it.name != "main" && it.name != "test" }
        for (set in others) {
            val overlay = File(set, "AndroidManifest.xml")
            if (overlay.isFile) {
                assertEquals("only the debug fixture may add a manifest", "debug", set.name)
                assertEquals("debug must not override application attributes", 0,
                    elements(parse(overlay), "application").single().attributes.length)
            }
            assertFalse("${set.name} must not override the rules", File(set, "res/xml/data_extraction_rules.xml").isFile)
        }
        // The excerpts live in an app-private DataStore file, i.e. the excluded "file" domain (files/datastore/…).
        val stores = File(appDir, "src/main/java/com/cognitivefirewall/android/data/DataStores.kt").readText()
        assertTrue(stores.contains("preferencesDataStore(name = \"cf_history_excerpts\")"))
        for (f in listOf("debug", "release").map { File(appDir, "build/intermediates/merged_manifest/$it/process${it.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml") }.filter { it.isFile }) {
            val merged = elements(parse(f), "application").single()
            assertEquals("${f.path}: allowBackup", "false", merged.android("allowBackup"))
            assertEquals("${f.path}: fullBackupContent", "false", merged.android("fullBackupContent"))
            assertEquals("${f.path}: dataExtractionRules", "@xml/data_extraction_rules", merged.android("dataExtractionRules"))
        }
    }

    /**
     * The 24-hour excerpts are deleted without app activity through ONE inexact alarm to our own
     * receiver. It is not exported, has no intent filter, needs no new permission (no exact-alarm or boot permission) and
     * is reached only by an explicit, immutable PendingIntent.
     */
    @Test
    fun excerptExpiryReceiverIsPrivateAndNeedsNoPermission() {
        val doc = parse(File(appDir, "src/main/AndroidManifest.xml"))
        val r = elements(doc, "receiver").single { it.android("name") == ".platform.history.ExcerptExpiryReceiver" }
        assertEquals("false", r.android("exported"))
        assertEquals(0, r.getElementsByTagName("intent-filter").length)
        for (p in listOf("android.permission.SCHEDULE_EXACT_ALARM", "android.permission.USE_EXACT_ALARM", "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.WAKE_LOCK")) {
            assertFalse(p, permissions(doc).contains(p))
        }
        val src = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/history/ExcerptExpiry.kt").readText()
        assertTrue(src.contains("Intent(app, ExcerptExpiryReceiver::class.java)") && src.contains("PendingIntent.FLAG_IMMUTABLE"))
        assertTrue(src.contains("setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP"))
        assertFalse("no exact alarm", src.contains("setExact"))
    }

    /**
     * The installed application id is `app.unbubble` in
     * every build type, with no suffix; the Kotlin namespace (R, BuildConfig, component class names, internal action
     * strings) stays `com.cognitivefirewall.android`. Every authority and permission derived from the id in the merged
     * manifests follows the new id. The testbed apps keep their own ids and never name the main app's id.
     */
    @Test
    fun applicationIdIsAppUnbubbleAndTheNamespaceIsUnchanged() {
        val script = File(appDir, "build.gradle.kts").readText()
        assertEquals(listOf("app.unbubble"), Regex("""applicationId\s*=\s*"([^"]+)"""").findAll(script).map { it.groupValues[1] }.toList())
        assertTrue(script.contains("namespace = \"$ourPrefix\""))
        assertFalse("no applicationIdSuffix (one id for debug and release)", script.contains("applicationIdSuffix"))
        val merged = listOf("debug", "release")
            .map { File(appDir, "build/intermediates/merged_manifest/$it/process${it.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml") }
            .filter { it.isFile }
        // Review fix: never pass with nothing checked. :app:testDebugUnitTest builds the debug merged manifest (R needs it);
        // the release one is checked when :app:processReleaseMainManifest ran first (check.sh does that).
        assertTrue(
            "no merged debug manifest; run :app:processDebugMainManifest first",
            merged.any { it.invariantSeparatorsPath.contains("/merged_manifest/debug/") },
        )
        for (f in merged) {
            val doc = parse(f)
            assertEquals("${f.path}: package", "app.unbubble", doc.documentElement.getAttribute("package"))
            val authorities = elements(doc, "provider").flatMap { (it.android("authorities") ?: "").split(';') }.filter { it.isNotBlank() }
            for (a in authorities) assertTrue("${f.path}: authority $a", a.startsWith("app.unbubble."))
            val ownPermissions = (elements(doc, "permission") + elements(doc, "uses-permission")).mapNotNull { it.android("name") }
                .filter { !it.startsWith("android.") && !it.startsWith("com.google.") }
            for (perm in ownPermissions) assertTrue("${f.path}: permission $perm", perm.startsWith("app.unbubble."))
            // Component class names stay in the unchanged namespace.
            assertTrue(exportedComponents(doc).any { it.first == "$ourPrefix.MainActivity" })
        }
        val testbedDir = File(appDir, "../testbed")
        if (testbedDir.isDirectory) {
            val testbed = File(testbedDir, "build.gradle.kts").readText()
            assertEquals(
                listOf("com.cognitivefirewall.testbed", "com.cognitivefirewall.testbed.bankdemo"),
                Regex("""applicationId\s*=\s*"([^"]+)"""").findAll(testbed).map { it.groupValues[1] }.toList(),
            )
            val sources = testbedDir.resolve("src").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.toList()
            assertTrue(sources.isNotEmpty())
            for (src in sources) assertFalse("${src.path} names the main app id", src.readText().contains("com.cognitivefirewall.android") || src.readText().contains("app.unbubble"))
        }
    }

    /**
     * Per-app language: the app declares its languages (AGP generateLocaleConfig:
     * the default resources are en-US, plus values-zh-rCN), so Android 13+ lists it under Settings › App languages and the
     * user can choose 中文（中国）without adb. Exactly the languages the app has resources for, nothing from libraries.
     *
     * A compatibility contract, not only a list (review): at every package update Android drops a per-app language the
     * user chose in Settings that the updated app's locale config no longer matches (AOSP LocaleManagerBackupHelper →
     * LocaleManagerService.removeUnsupportedAppLocales; with no android:localeConfig everything is dropped). So removing localeConfig, or dropping zh-CN (values-zh-rCN), resets a 中文 user to "System default" at the
     * next update, and so does a rollback to a build without a locale config. The pin below fails on any change; the
     * generated file must exist (so the list check never passes with nothing to check).
     */
    @Test
    fun theAppDeclaresItsLanguagesForAndroidsAppLanguagesScreen() {
        val script = File(appDir, "build.gradle.kts").readText()
        assertTrue(Regex("""androidResources\s*\{\s*generateLocaleConfig\s*=\s*true\s*}""").containsMatchIn(script))
        assertEquals("unqualifiedResLocale=en-US", File(appDir, "src/main/res/resources.properties").readText().trim())
        // No hand-written locale config next to the generated one.
        assertFalse(File(appDir, "src/main/res/xml/locales_config.xml").exists())
        val languages = File(appDir, "src/main/res").listFiles().orEmpty().filter { it.isDirectory && Regex("""values-[a-z]{2,3}(-r[A-Z]{2})?""").matches(it.name) }
        assertEquals(listOf("values-zh-rCN"), languages.map { it.name })
        val merged = listOf("debug", "release")
            .map { File(appDir, "build/intermediates/merged_manifest/$it/process${it.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml") }
            .filter { it.isFile }
        assertTrue("no merged debug manifest", merged.any { it.invariantSeparatorsPath.contains("/merged_manifest/debug/") })
        for (f in merged) assertEquals(f.path, "@xml/_generated_res_locale_config", elements(parse(f), "application").single().android("localeConfig"))
        val generated = File(appDir, "build/generated/res/localeConfig").walkTopDown().filter { it.isFile && it.name == "_generated_res_locale_config.xml" }.toList()
        // Only the debug variant's is generated by the gate's tasks (processReleaseMainManifest produces none).
        assertTrue("no generated debug locale config", generated.any { it.invariantSeparatorsPath.contains("/localeConfig/debug/") })
        for (f in generated) {
            val doc = parse(f)
            assertEquals(f.path, listOf("en-US", "zh-CN"), elements(doc, "locale").map { it.android("name") })
            assertTrue(f.path, doc.documentElement.android("defaultLocale") in setOf(null, "en-US"))
        }
    }

    /**
     * Logo 9A: the launcher icon and the status-bar / notification small icon are the hand-drawn bubble, with no shield. The
     * manifest's icon (and round icon, if one is ever added) is the one adaptive icon, whose foreground and monochrome layers
     * are the 9A mark in ink on the cream background; every notification and the Quick Settings tile use the 9A small icon.
     * The shapes are checked against the adaptive-icon safe zone and the status-bar size (Bezier control points included, so
     * the check is conservative).
     */
    @Test
    fun launcherAndNotificationIconsAreTheBubble() {
        val res = File(appDir, "src/main/res")
        val app = elements(parse(File(appDir, "src/main/AndroidManifest.xml")), "application").single()
        assertEquals("@mipmap/ic_launcher", app.android("icon"))
        assertTrue("a round icon, if declared, is the same adaptive icon", app.android("roundIcon") in setOf(null, "@mipmap/ic_launcher"))
        // minSdk 29: the adaptive icon is the only launcher icon (no raster mipmaps that could still show the old shield).
        assertEquals(listOf("mipmap-anydpi"), res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("mipmap") }.map { it.name })
        assertEquals(listOf("ic_launcher.xml"), File(res, "mipmap-anydpi").list().orEmpty().sorted())
        val adaptive = parse(File(res, "mipmap-anydpi/ic_launcher.xml"))
        assertEquals("adaptive-icon", adaptive.documentElement.tagName)
        val layers = listOf("background", "foreground", "monochrome").associateWith { elements(adaptive, it).single().android("drawable") }
        assertEquals(
            mapOf("background" to "@color/ic_launcher_background", "foreground" to "@drawable/ic_launcher_foreground", "monochrome" to "@drawable/ic_launcher_foreground"),
            layers,
        )
        // Cream background, ink mark.
        val colors = parse(File(res, "values/colors.xml"))
        assertEquals("#FFF7F4EE", elements(colors, "color").single { it.getAttribute("name") == "ic_launcher_background" }.textContent.trim())
        for (f in listOf("debug", "release").map { File(appDir, "build/intermediates/merged_manifest/$it/process${it.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml") }.filter { it.isFile }) {
            assertEquals(f.path, "@mipmap/ic_launcher", elements(parse(f), "application").single().android("icon"))
        }

        // Launcher foreground (= monochrome): one opaque ink fill (the monochrome layer uses its alpha), every point of
        // the mark inside the 66 dp safe zone (radius 33 around 54,54), and at least 40 dp across (the 9A mark is not a full
        // circle: its dots trail off to the upper right, so it is kept inside radius 28 to leave the masks some air).
        val launcher = parse(File(res, "drawable/ic_launcher_foreground.xml"))
        assertEquals("108" to "108", launcher.documentElement.android("viewportWidth") to launcher.documentElement.android("viewportHeight"))
        val launcherPath = elements(launcher, "path").single()
        assertEquals("#FF111111", launcherPath.android("fillColor"))
        assertTrue(elements(launcher, "group").isEmpty())
        val launcherPoints = outline(launcherPath.android("pathData")!!).flatten()
        val maxRadius = launcherPoints.maxOf { (x, y) -> Math.hypot(x - 54, y - 54) }
        assertTrue("launcher mark radius $maxRadius", maxRadius in 24.0..33.0)
        val width = launcherPoints.maxOf { it.first } - launcherPoints.minOf { it.first }
        val height = launcherPoints.maxOf { it.second } - launcherPoints.minOf { it.second }
        assertTrue("launcher mark size $width x $height", width >= 40.0 && height >= 40.0)

        // Status icon: alpha only (one white fill) in the 24 dp viewport, at least 18 dp across and inside 0.5..23.5 so
        // it fills the live area without touching the edge; many subpaths (bubble, highlight, dots).
        val status = parse(File(res, "drawable/ic_stat_protection.xml"))
        assertEquals("24" to "24", status.documentElement.android("viewportWidth") to status.documentElement.android("viewportHeight"))
        val statusPath = elements(status, "path").single()
        assertEquals("#FFFFFFFF", statusPath.android("fillColor"))
        val statusParts = outline(statusPath.android("pathData")!!)
        assertTrue("status icon parts ${statusParts.size}", statusParts.size in 6..40)
        val sp = statusParts.flatten()
        assertTrue("status icon inside the viewport", sp.all { (x, y) -> x in 0.5..23.5 && y in 0.5..23.5 })
        assertTrue("status icon size", maxOf(sp.maxOf { it.first } - sp.minOf { it.first }, sp.maxOf { it.second } - sp.minOf { it.second }) >= 18.0)

        // The old shield is gone from every resource of every source set (main, debug and any later one); no source set
        // other than main overrides the launcher or the small icon (not only src/main/res).
        val shield = listOf("M12,2L4,5v6", "M24,4L8,10v12")
        val sourceSets = File(appDir, "src").listFiles().orEmpty().filter { it.isDirectory }
        assertTrue(sourceSets.map { it.name }.containsAll(listOf("main", "debug")))
        sourceSets.map { File(it, "res") }.filter { it.isDirectory }.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension == "xml" }.toList() }.forEach { f ->
            for (s in shield) assertFalse("${f.path} still has the shield", f.readText().contains(s))
        }
        val iconFiles = setOf("ic_launcher_foreground.xml", "ic_stat_protection.xml", "ic_launcher.xml", "ic_launcher_background.xml")
        for (set in sourceSets.filter { it.name != "main" }) {
            val overrides = File(set, "res").walkTopDown().filter { it.isFile && (it.name in iconFiles || it.parentFile.name.startsWith("mipmap")) }.toList()
            assertTrue("${set.name} overrides an icon: $overrides", overrides.isEmpty())
        }
        // Every small icon in the app's code (all of src/main/java, not only ProtectionNotifications) is the bubble.
        val smallIcons = File(appDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> Regex("""setSmallIcon\(([^)]*)\)""").findAll(f.readText()).map { it.groupValues[1] } }.toList()
        // 8: both scam alert forms share one builder (alertBuilder) and the public-version helper is gone; an
        // adopted alert keeps the small icon it was posted with.
        assertTrue(smallIcons.size >= 8)
        assertEquals(setOf("R.drawable.ic_stat_protection"), smallIcons.toSet())
        // No other notification-icon route (an Icon object built from a resource).
        val iconObjects = File(appDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().let { it.contains("Icon.createWithResource(") || it.contains("IconCompat.createWithResource(") } }.toList()
        assertTrue("Icon objects: $iconObjects", iconObjects.isEmpty())
        val tile = elements(parse(File(appDir, "src/main/AndroidManifest.xml")), "service").single { fqcn(it.android("name")) == TILE }
        assertEquals("@drawable/ic_stat_protection", tile.android("icon"))
    }

    /**
     * The subpaths of [pathData] (M / m, L / l, C / c, A / a, Z / z) as points: circular arcs sampled, cubic Beziers as
     * their control and end points (a superset of the curve's hull, so bounds checks are conservative).
     */
    private fun outline(pathData: String): List<List<Pair<Double, Double>>> {
        val tokens = Regex("""[MmLlCcAaZz]|-?\d*\.?\d+""").findAll(pathData).map { it.value }.toList()
        val out = ArrayList<List<Pair<Double, Double>>>()
        var current = ArrayList<Pair<Double, Double>>()
        var i = 0
        var cmd = ""
        var x = 0.0
        var y = 0.0
        var startX = 0.0
        var startY = 0.0
        fun num() = tokens[i++].toDouble()
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) cmd = tokens[i++]
            when (cmd) {
                "M", "m" -> {
                    if (current.isNotEmpty()) out += current
                    val nx = num()
                    val ny = num()
                    if (cmd == "m") { x += nx; y += ny } else { x = nx; y = ny }
                    startX = x; startY = y
                    current = arrayListOf(x to y)
                    // Later pairs after a moveto are implicit linetos.
                    cmd = if (cmd == "m") "l" else "L"
                }
                "L", "l" -> {
                    val nx = num()
                    val ny = num()
                    if (cmd == "l") { x += nx; y += ny } else { x = nx; y = ny }
                    current += x to y
                }
                "C", "c" -> {
                    val p = List(6) { num() }
                    val ox = if (cmd == "c") x else 0.0
                    val oy = if (cmd == "c") y else 0.0
                    current += (ox + p[0]) to (oy + p[1])
                    current += (ox + p[2]) to (oy + p[3])
                    x = ox + p[4]; y = oy + p[5]
                    current += x to y
                }
                "A", "a" -> {
                    val r = num(); num(); num()
                    val large = num() != 0.0
                    val sweep = num() != 0.0
                    var nx = num()
                    var ny = num()
                    if (cmd == "a") { nx += x; ny += y }
                    // Circle centre of the SVG endpoint arc (rx == ry), then 32 samples along it.
                    val mx = (x + nx) / 2
                    val my = (y + ny) / 2
                    val half = Math.hypot(nx - x, ny - y) / 2
                    val h = Math.sqrt(Math.max(0.0, r * r - half * half))
                    val sign = if (large == sweep) -1.0 else 1.0
                    val cx = mx + sign * h * (-(ny - y)) / (2 * half)
                    val cy = my + sign * h * (nx - x) / (2 * half)
                    val rr = Math.max(r, half)
                    val a0 = Math.atan2(y - cy, x - cx)
                    var da = Math.atan2(ny - cy, nx - cx) - a0
                    if (sweep && da < 0) da += 2 * Math.PI
                    if (!sweep && da > 0) da -= 2 * Math.PI
                    for (k in 1..32) current += (cx + rr * Math.cos(a0 + da * k / 32)) to (cy + rr * Math.sin(a0 + da * k / 32))
                    x = nx; y = ny
                }
                "z", "Z" -> {
                    out += current
                    current = ArrayList()
                    x = startX; y = startY
                }
                else -> error("unexpected path command $cmd")
            }
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** One strict config for every build type (defence in depth; no debug cleartext override). */
    @Test
    fun oneStrictNetworkConfigWithoutCleartext() {
        val main = parse(File(appDir, "src/main/res/xml/network_security_config.xml"))
        assertTrue("no per-domain exception", elements(main, "domain-config").isEmpty())
        assertTrue(elements(main, "base-config").single().getAttribute("cleartextTrafficPermitted") == "false")
        assertTrue("user CAs are not trusted", elements(main, "certificates").all { it.getAttribute("src") == "system" })
        val overrides = File(appDir, "src").listFiles().orEmpty()
            .filter { it.isDirectory && it.name != "main" && File(it, "res/xml/network_security_config.xml").isFile }
        assertTrue("no source set overrides the network config: $overrides", overrides.isEmpty())
    }

    /**
     * No code in any source set (main, debug, release, tests excluded) can reach the network: no HTTP client
     * library, no java.net sockets or URL connections, no WebView, no DownloadManager.
     */
    @Test
    fun noNetworkClientInAnyShippedSourceSet() {
        val banned = Regex(
            """^\s*import\s+(okhttp3\.|retrofit2\.|io\.ktor\.|org\.chromium\.net\.|com\.android\.volley\.|java\.net\.|javax\.net\.|""" +
                """android\.net\.http\.|android\.webkit\.|android\.app\.DownloadManager|android\.net\.ConnectivityManager)""",
            RegexOption.MULTILINE,
        )
        val sources = listOf("main", "debug", "release").flatMap { set ->
            File(appDir, "src/$set").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        }
        assertTrue("no sources found", sources.isNotEmpty())
        for (f in sources) {
            val hit = banned.find(f.readText())
            assertNull("${f.path} imports a network API: ${hit?.value?.trim()}", hit)
        }
        assertFalse("the relay client package is gone", File(appDir, "src/main/java/com/cognitivefirewall/android/platform/net").exists())
    }

    @Test
    fun accessibilityServiceIsNotDeclaredAsAnAccessibilityTool() {
        val cfg = parse(File(appDir, "src/main/res/xml/accessibility_service_config.xml")).documentElement
        assertEquals("false", cfg.android("isAccessibilityTool"))
        // Window screenshots of the permitted app only (planned by WindowShotPlanner).
        assertEquals("true", cfg.android("canTakeScreenshot"))
        assertEquals("true", cfg.android("canRetrieveWindowContent"))
        assertFalse("no key filtering", (cfg.android("accessibilityFlags") ?: "").contains("flagRequestFilterKeyEvents"))
        assertEquals("typeWindowStateChanged|typeWindowsChanged", cfg.android("accessibilityEventTypes"))
    }

    @Test
    fun buildScriptShipsNoNetworkLibraryNoRelayUrlAndNoUiTooling() {
        val script = File(appDir, "build.gradle.kts").readText()
        // No relay base URL and no HTTP client library.
        assertFalse("no relay URL in any build type", script.contains("CF_API_BASE_URL"))
        assertFalse("no HTTP client", Regex("(?i)okhttp|retrofit|ktor|cronet|volley").containsMatchIn(script))
        val catalog = File(appDir, "../gradle/libs.versions.toml").readText()
        assertFalse("no HTTP client in the version catalog", Regex("(?i)okhttp|retrofit|ktor|cronet|volley").containsMatchIn(catalog))
        // OCR is PP-OCR on ONNX Runtime; no ML Kit / Google Play services / Firebase / datatransport / ODML
        // library is declared anywhere (the catalog, or a dependency line of the script) ...
        val google = Regex("""(?i)mlkit|play-services|com\.google\.android\.gms|firebase|datatransport|com\.google\.android\.odml""")
        val catalogEntries = catalog.lines().filterNot { it.trimStart().startsWith("#") }
        assertTrue("no Google Play services library in the version catalog", catalogEntries.none { google.containsMatchIn(it) })
        val dependencyLines = script.lines().filter { Regex("""^\s*\w*([iI]mplementation|[aA]pi|[rR]untimeOnly|[cC]ompileOnly)\(""").containsMatchIn(it) }
        assertTrue("dependency lines found", dependencyLines.isNotEmpty())
        assertTrue("no Google Play services dependency: $dependencyLines", dependencyLines.none { google.containsMatchIn(it) })
        assertFalse("no ML Kit model-download hook", script.contains("com.google.mlkit.vision.DEPENDENCIES"))
        // ... and the build guard that fails any variant's build if one appears on its runtime classpath stays wired.
        assertTrue(script.contains("""listOf("com.google.mlkit", "com.google.android.gms", "com.google.firebase", "com.google.android.datatransport", "com.google.android.odml")"""))
        assertTrue(script.contains("""tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyReleaseRuntime) }"""))
        assertTrue(script.contains("""tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(verifyDebugRuntime) }"""))
        assertTrue(script.contains("""doLast { verifyRuntimeClasspath("releaseRuntimeClasspath") }"""))
        assertFalse("ui-tooling merges an exported PreviewActivity", Regex("""^\s*debugImplementation\(libs\.compose\.ui\.tooling\)""", RegexOption.MULTILINE).containsMatchIn(script))
        assertFalse("no analytics/crash SDKs", Regex("(?i)firebase-analytics|crashlytics|sentry|appcenter|amplitude|mixpanel").containsMatchIn(script))
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val TOOLS_NS = "http://schemas.android.com/tools"
        /** Package prefixes of ML Kit, Google Play services, Firebase, datatransport and ODML (none may be merged). */
        val GOOGLE_PREFIXES = listOf("com.google.mlkit.", "com.google.android.gms.", "com.google.firebase.", "com.google.android.datatransport.", "com.google.android.odml.")
        const val TILE = "com.cognitivefirewall.android.platform.tile.RecordingTileService"
    }
}
