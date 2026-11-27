package com.cognitivefirewall.android

import com.cognitivefirewall.android.core.pipeline.RedactedRead
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.text.TextLanguage
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Privacy rule "no raw / unredacted text in logs": the shipped source sets (main, release) never
 * write a log line, a console line or a stack trace (none of which may ever carry what was read), and the reading path's
 * debug-build files (the fake-model switch, the sample receiver) do not either. Every object that carries read text prints
 * only counts in toString. Debug-only experiments that write numeric traces (ReadingTraceBinding, the subtitle arm, the bench
 * and OCR probe receivers) are outside this rule and never in a release APK.
 */
class NoLoggingTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")

    private val logging = Regex(
        """(^\s*import\s+android\.util\.Log\b)|(\bLog\.(v|d|i|w|e|wtf|println)\s*\()|(\bprintln\s*\()|(\bprint\s*\()|""" +
            """(\.printStackTrace\s*\()|(\bSystem\.(out|err)\b)|(\bTimber\b)|(^\s*import\s+java\.util\.logging\b)""",
        RegexOption.MULTILINE,
    )

    @Test
    fun theShippedSourceSetsNeverLog() {
        val sources = listOf("main", "release").flatMap { set ->
            File(appDir, "src/$set").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        }
        assertTrue("no sources found", sources.size > 100)
        for (f in sources) {
            val hit = logging.find(f.readText())
            assertTrue("${f.invariantSeparatorsPath} logs (${hit?.value?.trim()}): the product writes no log lines", hit == null)
        }
    }

    @Test
    fun theReadingPathsDebugFilesNeverLog() {
        val files = listOf(
            "src/debug/java/com/cognitivefirewall/android/platform/ondevice/FreeTierBinding.kt",
            "src/debug/java/com/cognitivefirewall/android/debug/reminder/ReminderSampleReceiver.kt",
            "src/debug/java/com/cognitivefirewall/android/debug/reminder/FakeReading.kt",
        ).map { File(appDir, it) }
        for (f in files) {
            assertTrue("${f.path} missing", f.isFile)
            assertTrue("${f.path} logs", logging.find(f.readText()) == null)
        }
    }

    @Test
    fun objectsCarryingReadTextPrintOnlyCounts() {
        val canary = "CANARYQUOKKA 虚构的青石镇水车"
        val read = ScreenRead("org.example.app", canary, canary, canary, "w1:list", host = "canary.example", venue = canary, at = 1)
        val redacted = RedactedRead.redact("org.example.app", canary, canary, 1, host = "canary.example")!!
        val unit = ReadingUnit(1, "org.example.app", canary, canary, TextLanguage.ZH, emptyList(), false, false, true)
        for (s in listOf(read.toString(), redacted.toString(), unit.toString())) {
            assertFalse("toString leaks text: $s", s.contains("CANARY") || s.contains("水车") || s.contains("canary.example"))
        }
    }
}
