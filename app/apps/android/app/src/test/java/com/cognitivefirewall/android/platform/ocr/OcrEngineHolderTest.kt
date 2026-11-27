package com.cognitivefirewall.android.platform.ocr

import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.subtitle.OcrLine
import com.cognitivefirewall.android.platform.subtitle.SubtitleOcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one shared OCR engine loads lazily, unloads when idle / on demand, fails closed and never throws. JVM, fakes. */
class OcrEngineHolderTest {
    private val line = OcrLine(IntRect(0, 0, 10, 10), "text", 0.9f)

    private class FakeEngine(val sync: Boolean = true) : SubtitleOcrEngine<String> {
        var closed = false
        val calls = mutableListOf<String>()
        val pending = mutableListOf<(Result<List<OcrLine>>) -> Unit>()
        override fun recognize(input: String, done: (Result<List<OcrLine>>) -> Unit) = run("strict:$input", done)
        override fun recognizeAll(input: String, done: (Result<List<OcrLine>>) -> Unit) = run("all:$input", done)
        private fun run(call: String, done: (Result<List<OcrLine>>) -> Unit) {
            check(!closed)
            calls += call
            if (sync) done(Result.success(listOf(OcrLine(IntRect(0, 0, 10, 10), call, 0.9f)))) else pending += done
        }
        override fun close() { closed = true }
    }

    private class FakeTimer : IdleTimer {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var cancelled = 0
        override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
            val entry = delayMs to action
            scheduled += entry
            return { if (scheduled.remove(entry)) cancelled++ }
        }
        fun fire() { val due = scheduled.toList(); scheduled.clear(); due.forEach { it.second() } }
    }

    @Test
    fun loadsLazilyOnceAndKeepsTheStrictAndWholeImageContracts() {
        val engines = mutableListOf<FakeEngine>()
        val h = OcrEngineHolder({ true }, { FakeEngine().also { engines += it } }, 60_000, FakeTimer())
        assertTrue(h.available)
        assertFalse("nothing loads before the first request", h.loaded)
        val out = mutableListOf<String>()
        h.recognize("a", wholeImage = false) { out += it.getOrThrow().single().text }
        h.recognize("b", wholeImage = true) { out += it.getOrThrow().single().text }
        assertEquals(listOf("strict:a", "all:b"), out)
        assertEquals(1, engines.size)
        assertTrue(h.loaded)
    }

    @Test
    fun idleUnloadFreesTheModelsAndTheNextRequestReloads() {
        val engines = mutableListOf<FakeEngine>()
        val timer = FakeTimer()
        val h = OcrEngineHolder({ true }, { FakeEngine().also { engines += it } }, 60_000, timer)
        h.recognize("a", false) {}
        assertEquals(60_000L, timer.scheduled.single().first)
        h.recognize("b", false) {} // new work cancels the pending unload and re-arms it
        assertEquals(1, timer.scheduled.size)
        assertEquals(1, timer.cancelled)
        timer.fire()
        assertFalse(h.loaded)
        assertTrue(engines.single().closed)
        var ok = false
        h.recognize("c", false) { ok = it.isSuccess }
        assertTrue(ok)
        assertEquals(2, engines.size)
    }

    @Test
    fun noIdleUnloadWhileInferenceIsInFlight() {
        val engine = FakeEngine(sync = false)
        val timer = FakeTimer()
        val h = OcrEngineHolder({ true }, { engine }, 60_000, timer)
        var results = 0
        h.recognize("a", false) { results++ }
        assertTrue("nothing scheduled while busy", timer.scheduled.isEmpty())
        engine.pending.removeAt(0)(Result.success(listOf(line)))
        assertEquals(1, results)
        assertEquals(1, timer.scheduled.size)
    }

    @Test
    fun unloadAndCloseAreSafeWithWorkInFlightAndEveryRequestCompletesOnce() {
        val engines = mutableListOf<FakeEngine>()
        val timer = FakeTimer()
        val h = OcrEngineHolder({ true }, { FakeEngine(sync = false).also { engines += it } }, 60_000, timer)
        val results = mutableListOf<Boolean>()
        h.recognize("a", false) { results += it.isSuccess }
        h.unload()
        assertTrue(engines.single().closed) // the real engine queues its close behind inference already running
        engines.single().pending.single()(Result.success(listOf(line)))
        assertEquals(listOf(true), results)
        assertTrue("no idle unload is armed for an unloaded engine", timer.scheduled.isEmpty())
        h.close()
        assertFalse(h.available)
        h.recognize("b", false) { results += it.isSuccess }
        assertEquals(listOf(true, false), results)
        assertEquals("closed: never loads again", 1, engines.size)
    }

    @Test
    fun aLoadFailureOrMissingRuntimeFailsClosedForTheProcessWithoutThrowing() {
        var loads = 0
        val broken = OcrEngineHolder<String>({ true }, { loads++; throw UnsatisfiedLinkError("no native library") }, 60_000, FakeTimer())
        val results = mutableListOf<Throwable?>()
        repeat(3) { broken.recognize("a", true) { results += it.exceptionOrNull() } }
        assertEquals("a failing load is not retried every second", 1, loads)
        assertTrue(results.all { it is OcrUnavailableException })
        assertFalse(broken.available)

        var factoryCalls = 0
        val noRuntime = OcrEngineHolder<String>({ false }, { factoryCalls++; FakeEngine() }, 60_000, FakeTimer())
        assertFalse(noRuntime.available)
        var failure: Throwable? = null
        noRuntime.recognize("a", false) { failure = it.exceptionOrNull() }
        assertTrue(failure is OcrUnavailableException)
        assertEquals(0, factoryCalls)
    }

    @Test
    fun anEngineThatThrowsOrFailsBecomesAFailedResultNotACrash() {
        val throwing = object : SubtitleOcrEngine<String> {
            override fun recognize(input: String, done: (Result<List<OcrLine>>) -> Unit) = throw IllegalStateException("closed")
            override fun close() = Unit
        }
        val timer = FakeTimer()
        val h = OcrEngineHolder({ true }, { throwing }, 60_000, timer)
        var result: Result<List<OcrLine>>? = null
        h.recognize("a", true) { result = it }
        assertTrue(result!!.isFailure)
        assertTrue("the holder stays usable", h.available)
        assertEquals("the in-flight count was released", 1, timer.scheduled.size)
    }
}
