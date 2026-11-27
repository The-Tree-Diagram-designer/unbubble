package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.*
import org.junit.Test

class OcrEngineTest {
    @Test fun engineContractKeepsCoordinatesAndTracksLinesOnce() {
        val line = OcrLine(IntRect(20, 70, 180, 90), "今天镇上挂起了灯笼", 0.98f)
        val engine = object : SubtitleOcrEngine<String> {
            override fun recognize(input: String, done: (Result<List<OcrLine>>) -> Unit) {
                assertEquals("synthetic", input)
                done(Result.success(listOf(line)))
            }
            override fun close() = Unit
        }
        val tracker = TextLineTracker()
        var count = 0
        for (time in listOf(0L, 1000L, 2000L)) engine.recognize("synthetic") {
            val lines = it.getOrThrow()
            assertEquals(line.box, lines.single().box)
            count += tracker.onFrame(time, IntRect(0, 0, 200, 100), lines).reported.size
        }
        assertEquals(1, count)
        engine.close()
    }

    @Test fun timingUsesPerCallCpuDeltasAndPreservesFailure() {
        var completion: ((Result<List<OcrLine>>) -> Unit)? = null
        val engine = object : SubtitleOcrEngine<Unit> {
            override fun recognize(input: Unit, done: (Result<List<OcrLine>>) -> Unit) { completion = done }
            override fun close() = Unit
        }
        var wall = 1_000_000L; var cpu = 100L; var thread = 9_000_000L
        var calls = 0
        val failure = IllegalStateException("test failure")
        measureOcr(engine, Unit, { wall }, { cpu }, { thread }) { result, timing ->
            calls++
            assertSame(failure, result.exceptionOrNull())
            assertEquals(15.0, timing.ms, 0.001)
            assertEquals(6L, timing.procCpuMs)
            assertEquals(2L, timing.callbackThreadCpuMs)
        }
        wall += 15_000_000L; cpu += 6; thread += 2_000_000L
        completion!!(Result.failure(failure))
        assertEquals(1, calls)
    }

    @Test fun allEngineConfigurationsRoundTripAndUnknownBenchFailsClosed() {
        for (engine in Engine.entries) {
            val command = ArmCommand.parse(mapOf("cmd" to "start", "arm" to "N", "run" to "one", "engine" to engine.wire), setOf("testbed")) as ArmCommand.Start
            assertEquals(engine, command.config.engine)
            assertEquals(ArmCommand.Bench(engine, 2), ArmCommand.parse(mapOf("cmd" to "bench", "engine" to engine.wire, "repeats" to 2), setOf("testbed")))
        }
        assertEquals(6, Engine.entries.size) // Only PP-OCR configurations (ML Kit zh / dual removed)
        assertEquals(3, Engine.entries.count { !it.recognitionOnly })
        assertEquals(3, Engine.entries.count { it.recognitionOnly })
        assertEquals(ArmCommand.Invalid("engine"), ArmCommand.parse(mapOf("cmd" to "bench", "engine" to "zh"), setOf("testbed")))
        assertEquals(ArmCommand.Invalid("engine"), ArmCommand.parse(mapOf("cmd" to "bench", "engine" to "typo"), setOf("testbed")))
        assertEquals(ArmCommand.Invalid("engine"), ArmCommand.parse(mapOf("cmd" to "start", "arm" to "N", "run" to "two", "engine" to "../model"), setOf("testbed")))
    }
}
