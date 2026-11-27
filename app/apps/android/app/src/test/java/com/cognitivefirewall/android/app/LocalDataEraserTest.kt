package com.cognitivefirewall.android.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Delete all local data" runs every step once, in order (held notifications first), even when one fails. */
class LocalDataEraserTest {
    @Test
    fun everyStepRunsInOrderAndAFailureDoesNotStopTheRest() {
        val ran = ArrayList<LocalDataEraser.Step>()
        val eraser = LocalDataEraser(
            LocalDataEraser.Step.entries.map { step ->
                step to {
                    ran += step
                    if (step == LocalDataEraser.Step.READING_MEMORY) throw IllegalStateException("store busy")
                }
            },
        )
        val failed = eraser.eraseAll()
        assertEquals(LocalDataEraser.Step.entries, ran)
        assertEquals(LocalDataEraser.Step.HELD_REMINDERS, ran.first())
        assertEquals(listOf(LocalDataEraser.Step.READING_MEMORY), failed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aMissingStepIsRejected() {
        LocalDataEraser(LocalDataEraser.Step.entries.drop(1).map { it to {} })
    }

    /** The graph wires every step to a real store (source check: AppGraph has no JVM test of its own). */
    @Test
    fun appGraphWiresEveryStepAndSettingsUsesTheOneEntry() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val graph = File(root, "src/main/java/com/cognitivefirewall/android/app/AppGraph.kt").readText()
        for (step in LocalDataEraser.Step.entries) assertTrue("AppGraph wires $step", graph.contains("LocalDataEraser.Step.${step.name} to"))
        val factories = File(root, "src/main/java/com/cognitivefirewall/android/ui/ViewModelFactories.kt").readText()
        assertTrue(factories.contains("deleteAllLocalData = { graph.deleteAllLocalData() }"))
    }
}
