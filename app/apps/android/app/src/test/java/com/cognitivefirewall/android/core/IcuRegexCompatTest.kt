package com.cognitivefirewall.android.core

import com.cognitivefirewall.android.core.gating.sanitizeAppLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * On Android, java.util.regex is backed by ICU, which rejects some JDK-only syntax that the JVM unit tests accept.
 * Found on an emulator: `Regex("(?U)\\s+")` in gating/Prompts.kt compiled on the JVM but threw
 * PatternSyntaxException on API 37 in the file's static initializer, so the first unselected ordinary app in front
 * (Selective Apps prompt path) crashed the app and Android unbound the accessibility service as "crashed".
 * A JVM test cannot run ICU, so this audits the main sources for the JDK-only constructs instead.
 */
class IcuRegexCompatTest {
    private val mainRoot: File = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
        .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")

    @Test
    fun noJdkOnlyRegexConstructsInMainSources() {
        // Inline flag groups with U (UNICODE_CHARACTER_CLASS), u (UNICODE_CASE) or d (UNIX_LINES); the equivalent
        // Pattern flags; CANON_EQ; JDK-specific \p{java…} classes. ICU supports i, m, s, x, w only.
        val forbidden = listOf(
            Regex("""\(\?[a-zA-Z]*[Uud][a-zA-Z]*[):]"""),
            Regex("""UNICODE_CHARACTER_CLASS|UNICODE_CASE|UNIX_LINES|CANON_EQ"""),
            Regex("""\\\\p\{java"""),
        )
        val hits = mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.trimStart()
                val comment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
                if (!comment && forbidden.any { it.containsMatchIn(line) }) "${f.relativeTo(mainRoot).invariantSeparatorsPath}:${i + 1}: ${line.trim()}" else null
            }
        }.toList()
        if (hits.isNotEmpty()) fail("JDK-only regex syntax (Android/ICU rejects or differs):\n" + hits.joinToString("\n"))
    }

    @Test
    fun appLabelWhitespaceStillCollapsesLikeJsSlashSPlusU() {
        // Every ECMAScript WhiteSpace/LineTerminator code point collapses to one space; NEL and BOM are handled
        // earlier (control → space, format → removed), exactly as before the fix.
        val ws = "\t\n\u000B\u000C\r          　"
        assertEquals("News Today", sanitizeAppLabel("News${ws}Today", "pkg"))
        assertEquals("A B", sanitizeAppLabel("A\u0085B", "pkg"))
        assertEquals("AB", sanitizeAppLabel("A﻿B", "pkg"))
        assertEquals("pkg", sanitizeAppLabel(ws, "pkg"))
    }
}
