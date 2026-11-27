package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.LayerPolicy
import com.cognitivefirewall.android.freetier.runtime.LayerReason
import com.cognitivefirewall.android.freetier.runtime.Mem
import com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime
import com.cognitivefirewall.android.ui.settings.editionLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The full / lite edition switch: -Papp.edition -> BuildConfig.EDITION -> [AppEdition.current] ->
 * the layer policy and Settings › About. These tests run in whichever edition the Gradle run builds (check.sh runs both).
 */
class AppEditionTest {
    private val app: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")

    @Test fun theBuildSaysWhichEditionItIsAndTheVersionKeepsMajorMinorPatch() {
        val edition = AppEdition.of(BuildConfig.EDITION)
        assertTrue("BuildConfig.EDITION = ${BuildConfig.EDITION}", edition != null)
        assertEquals(edition, AppEdition.current)
        // No "-lite" marker in the version name in either edition (the About page shows it).
        val m = Regex("""^(\d+)\.(\d+)\.(\d+)$""").matchEntire(BuildConfig.VERSION_NAME)
        assertTrue("versionName ${BuildConfig.VERSION_NAME}", m != null)
        // MAJOR.MINOR.PATCH still parses from the front and matches the version code
        val (major, minor, patch) = m!!.groupValues.subList(1, 4).map { it.toInt() }
        assertEquals(major * 1_000_000 + minor * 10_000 + patch * 100, BuildConfig.VERSION_CODE / 100 * 100)
    }

    @Test fun editionKeys() {
        assertEquals(AppEdition.FULL, AppEdition.of("full"))
        assertEquals(AppEdition.LITE, AppEdition.of("lite"))
        assertNull(AppEdition.of("Lite"))
        assertNull(AppEdition.of(""))
        assertTrue(AppEdition.LITE.layer1Only)
        assertFalse(AppEdition.FULL.layer1Only)
    }

    @Test fun theLitePolicyIsLayerOneOnlyOnEveryPhoneForTheEditionsOwnReason() {
        val p = BundledStudentRuntime.editionPolicy(AppEdition.LITE)
        for (mem in listOf(Mem.phone(7.6, 3.0), Mem.phone(5.6, 2.5), Mem.phone(3.8, 2.0), Mem.phone(8.0, 4.0, lowRam = true), null)) {
            for (installed in listOf(true, false)) {
                val s = p.deviceStatus(mem, installed)
                assertEquals(LayerMode.LAYER1_ONLY, s.mode)
                assertEquals("$mem installed=$installed", LayerReason.LITE_EDITION, s.reason)
            }
        }
    }

    @Test fun theFullPolicyIsTheMemoryRuleAsBefore() {
        val p = BundledStudentRuntime.editionPolicy(AppEdition.FULL)
        val old = LayerPolicy()
        for (mem in listOf(Mem.phone(7.6, 3.0), Mem.phone(5.6, 2.5), Mem.phone(3.8, 2.0), Mem.phone(8.0, 4.0, lowRam = true), null)) {
            for (installed in listOf(true, false)) assertEquals(old.deviceStatus(mem, installed), p.deviceStatus(mem, installed))
        }
        assertEquals(LayerMode.TWO_LAYERS, p.deviceStatus(Mem.phone(7.6, 3.0), true).mode)
        assertEquals(LayerReason.NO_LAYER2, p.deviceStatus(Mem.phone(7.6, 3.0), false).reason)
    }

    @Test fun settingsAndTheAboutPageNameTheEdition() {
        assertEquals(R.string.about_edition_full, editionLabel(AppEdition.FULL))
        assertEquals(R.string.about_edition_lite, editionLabel(AppEdition.LITE))
        val settings = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/SettingsScreen.kt").readText()
        assertTrue(settings.substringAfter("Section(stringResource(R.string.settings_about_title))").substringBefore("\n        }").contains("editionLabel(com.cognitivefirewall.android.app.AppEdition.current)"))
        val about = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/AboutScreens.kt").readText()
        assertTrue(about.contains("editionLabel(com.cognitivefirewall.android.app.AppEdition.current)"))
        // the lite line is not a warning: no warning card around it, and no memory wording in either language
        for (dir in listOf("values", "values-zh-rCN")) {
            val xml = File(app, "src/main/res/$dir/strings_about.xml").readText()
            val lite = Regex("""<string name="about_edition_lite">([^<]*)</string>""").find(xml)!!.groupValues[1]
            for (w in listOf("memory", "RAM", "内存", "failed", "失败", "missing", "缺", "?", "？")) assertFalse("$dir: '$w' in $lite", lite.contains(w, ignoreCase = true))
        }
    }

    @Test fun theBuildScriptWiresTheEdition() {
        val gradle = File(app, "build.gradle.kts").readText()
        assertTrue(gradle.contains("providers.gradleProperty(\"app.edition\")"))
        assertTrue(gradle.contains("buildConfigField(\"String\", \"EDITION\""))
        assertTrue("same app id for both editions", Regex("""applicationId = "app\.unbubble"""").findAll(gradle).count() == 1 && !gradle.contains("applicationIdSuffix"))
        assertFalse("no -lite version marker", gradle.contains("versionNameSuffix"))
        assertTrue("lite: layer 2 leaves the APK", gradle.contains("toTransform(com.android.build.api.artifact.SingleArtifact.ASSETS)") && gradle.contains("parts[2] == \"l2\""))
        assertTrue("full + requireReal: both layers", gradle.contains("check(liteEdition || \"l2\" in index.layers)"))
        assertTrue("lite: never layer 2 in the APK", gradle.contains("the lite edition carries layer 2"))
    }
}
