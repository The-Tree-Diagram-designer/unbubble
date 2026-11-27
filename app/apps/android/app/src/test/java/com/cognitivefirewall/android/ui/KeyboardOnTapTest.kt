package com.cognitivefirewall.android.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reminder page's search box and the manual paste box open the keyboard only on a tap, never
 * because they got focus by themselves (source check: Compose has no JVM-side way to see the IME).
 */
class KeyboardOnTapTest {
    @Test
    fun theTextFieldsOpenTheKeyboardOnlyOnATap() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        for (path in listOf("ui/reminder/ReminderDetailScreen.kt", "ui/manual/ManualAnalysisScreen.kt")) {
            val src = File(root, "src/main/java/com/cognitivefirewall/android/$path").readText()
            val fields = Regex("OutlinedTextField\\(").findAll(src).count()
            val onTap = Regex("showKeyboardOnFocus = false").findAll(src).count()
            assertTrue("$path: every text field ($fields) opens the keyboard only on a tap ($onTap)", fields > 0 && onTap == fields)
        }
    }
}
