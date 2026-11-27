package com.cognitivefirewall.android.data

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The reminder record (marked sentences) and the reminder settings stay in app-private storage and never leave the
 * phone through Android backup or device-to-device transfer: both are DataStore files under the app's files dir (domain
 * "file"), android:allowBackup / fullBackupContent are false and the data extraction rules exclude that domain (and every
 * other) for both cloud backup and device transfer, with no include. The stores never log.
 */
class ReminderRecordPrivacyTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")

    @Test
    fun theRecordIsAppPrivateAndExcludedFromBackupAndTransfer() {
        val record = File(appDir, "src/main/java/com/cognitivefirewall/android/data/ReminderRecordStore.kt").readText()
        val settings = File(appDir, "src/main/java/com/cognitivefirewall/android/data/ReminderSettingsStore.kt").readText()
        assertTrue(record.contains("preferencesDataStore(name = \"cf_reminder_records\")"))
        assertTrue(settings.contains("preferencesDataStore(name = \"cf_reminder_settings\")"))
        for (src in listOf(record, settings)) {
            assertFalse("never logs", src.contains("import android.util.Log") || src.contains("println("))
            assertFalse("no external storage", src.contains("getExternalFilesDir") || src.contains("Environment."))
        }
        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\"") && manifest.contains("android:fullBackupContent=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(appDir, "src/main/res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val el = rules.getElementsByTagName(section).item(0) as Element
            assertEquals("$section: no include", 0, el.getElementsByTagName("include").length)
            val excluded = (0 until el.getElementsByTagName("exclude").length).map { el.getElementsByTagName("exclude").item(it) as Element }
                .filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
            assertTrue("$section excludes the files dir (DataStore)", "file" in excluded)
            assertTrue("$section excludes everything", excluded.containsAll(setOf("root", "file", "database", "sharedpref", "external")))
        }
    }
}
