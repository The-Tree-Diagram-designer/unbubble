package com.cognitivefirewall.android.freetier

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The free-tier pipeline is pure Kotlin/JVM: nothing under freetier/ may import (or name) android.* or androidx.*. */
class FreeTierPurityTest {
    private val root: File = sequenceOf("", "app/", "apps/android/app/").map { File(it + "src/main/java/com/cognitivefirewall/android/freetier") }
        .firstOrNull { it.isDirectory } ?: error("freetier sources not found from ${File(".").absolutePath}")

    @Test
    fun noAndroidImports() {
        val forbidden = Regex("""^\s*import\s+(android|androidx)\.|(?<![\w.])(android|androidx)\.[a-z]+\.[A-Za-z]""")
        val files = root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        assertTrue("no sources under $root", files.isNotEmpty())
        val hits = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.trimStart()
                val comment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
                if (!comment && forbidden.containsMatchIn(line)) "${f.relativeTo(root).invariantSeparatorsPath}:${i + 1}: ${line.trim()}" else null
            }
        }
        if (hits.isNotEmpty()) fail("android/androidx under freetier/:\n" + hits.joinToString("\n"))
    }
}
