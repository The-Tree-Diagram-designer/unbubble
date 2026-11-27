package com.cognitivefirewall.android

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FAKE student model and the debug SAMPLE reminders must never be in a release APK. Release variants
 * compile src/main + src/release only, and the release build does not shrink, so the guard is where the code lives: none of
 * it (nor its sample texts) may be declared or used in src/main or src/release, and it must exist in src/debug.
 */
class ReleaseFakeDataAuditTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/java").isDirectory } ?: error("app module not found from ${File(".").absolutePath}")

    /** Code lines only (KDoc and comments may name the debug classes). */
    private fun codeOf(root: String): Map<String, String> = File(appDir, root).let { dir ->
        if (!dir.isDirectory) emptyMap() else dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { f ->
            f.relativeTo(appDir).invariantSeparatorsPath to f.readLines().filterNot {
                val t = it.trimStart()
                t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")
            }.joinToString("\n")
        }
    }

    private val forbidden = listOf("FakeStudentModel", "SAMPLES_JSON", "FAKE-student", "SampleReminders", "FakeReading", "DemoInstalledApps")

    @Test fun releaseSourcesNeverDeclareOrUseTheFakeModelOrSampleData() {
        for (root in listOf("src/main/java", "src/release/java")) {
            for ((path, code) in codeOf(root)) {
                for (word in forbidden) assertTrue("$path must not contain $word (debug only)", !code.contains(word))
            }
        }
    }

    @Test fun theFakeModelAndTheSamplesLiveInTheDebugSourceSet() {
        for (f in listOf(
            "src/debug/java/com/cognitivefirewall/android/freetier/model/FakeStudentModel.kt",
            "src/debug/java/com/cognitivefirewall/android/debug/reminder/SampleReminders.kt",
            "src/debug/java/com/cognitivefirewall/android/debug/reminder/FakeReading.kt",
        )) assertTrue("$f must exist (debug only)", File(appDir, f).isFile)
        assertTrue(!File(appDir, "src/main/java/com/cognitivefirewall/android/freetier/model/FakeStudentModel.kt").exists())
    }
}
