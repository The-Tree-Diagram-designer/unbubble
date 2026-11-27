package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArticleReadingFlowTest {
    private val selected = ReadingContext("Selected, redacted context.", dangling = false, hasMore = false)

    private class Ports : ArticleReadingPorts {
        var allowed = true
        var time = 0L
        var answer: ReadingPosition? = ReadingPosition.SHOWN
        var positionResult: CompletableDeferred<ReadingPosition?>? = null
        var scoreResult: CompletableDeferred<PreliminaryRisk>? = null
        var scamRisk = lowRisk()
        var positionFailure = false
        var ignoreScoreCancellation = false
        var positions = 0
        var scams = 0
        var scores = 0
        val alerts = mutableListOf<PreliminaryRisk>()
        val nudges = mutableListOf<Pair<PreliminaryRisk, Boolean>>()
        val latency = mutableListOf<Long>()
        override fun authorized() = allowed
        override suspend fun position(context: ReadingContext): ReadingPosition? {
            positions++
            if (positionFailure) error("mock failure")
            return positionResult?.await() ?: answer
        }
        override suspend fun scam(context: ReadingContext): PreliminaryRisk { scams++; return scamRisk }
        override suspend fun score(context: ReadingContext): PreliminaryRisk {
            scores++
            return if (ignoreScoreCancellation) withContext(NonCancellable) { scoreResult!!.await() }
                else scoreResult?.await() ?: nudgeV2Risk(90)
        }
        override fun presentScam(risk: PreliminaryRisk): Boolean { alerts += risk; return true }
        override fun presentNudge(risk: PreliminaryRisk, silent: Boolean): Boolean { nudges += risk to silent; return true }
        override fun now() = time
        override fun reminderLatency(ms: Long) { latency += ms }
    }

    @Test fun shownScoresAndPresentsQuietlyBeforeEnd() = runTest {
        val p = Ports(); val flow = ArticleReadingFlow(this, p)
        flow.update(selected); advanceUntilIdle()
        assertEquals(1, p.scores); assertEquals(true, p.nudges.single().second)
        assertTrue(p.latency.isEmpty())
        flow.end(); flow.leave(); advanceUntilIdle()
        assertEquals(1, p.scores)
    }

    @Test fun assertionReusesAnswerAtEndAndMeasuresActualPresentation() = runTest {
        val p = Ports().apply { answer = ReadingPosition.ASSERTION; scoreResult = CompletableDeferred() }
        val flow = ArticleReadingFlow(this, p)
        flow.update(selected); runCurrent(); assertEquals(0, p.scores)
        flow.end(); runCurrent(); assertEquals(1, p.scores)
        p.time = 4800; p.scoreResult!!.complete(nudgeV2Risk(90)); advanceUntilIdle()
        assertEquals(1, p.positions); assertEquals(listOf(4800L), p.latency)
    }

    @Test fun leaveWhileShortRequestIsPendingStillJudgesCurrentContext() = runTest {
        val p = Ports().apply { positionResult = CompletableDeferred() }
        val flow = ArticleReadingFlow(this, p)
        flow.update(selected); runCurrent(); flow.leave()
        p.positionResult!!.complete(ReadingPosition.ASSERTION); advanceUntilIdle()
        assertEquals(1, p.scores); assertEquals(1, p.nudges.size)
    }

    @Test fun blockedAnswersNeverScoreOrLeakCredibilityButStillCheckScams() = runTest {
        for (answer in listOf(ReadingPosition.NO_POSITION, ReadingPosition.NOT_YET, ReadingPosition.UNCLEAR, null)) {
            val p = Ports().apply { this.answer = answer; scamRisk = scamV2Risk() }
            val flow = ArticleReadingFlow(this, p)
            flow.update(selected); flow.end(); flow.leave(); advanceUntilIdle()
            assertEquals(1, p.scams); assertEquals(0, p.scores); assertTrue(p.nudges.isEmpty())
            val only = p.alerts.single()
            assertNull(only.evidenceGapScore); assertNull(only.contentKind); assertNull(only.topic)
            assertTrue(only.signals.isEmpty()); assertTrue(only.selfQuestions.isEmpty())
            assertEquals(NudgeTier.SCAM_ALERT, only.nudgeTier); assertTrue(only.validate().isEmpty())
        }
    }

    @Test fun fraudDoesNotWaitForAHungPositionAndNonScamCannotPresent() = runTest {
        val p = Ports().apply { positionResult = CompletableDeferred(); scamRisk = nudgeV2Risk(95) }
        val flow = ArticleReadingFlow(this, p)
        flow.update(selected); runCurrent()
        assertTrue(p.alerts.isEmpty()); assertTrue(p.nudges.isEmpty()); assertEquals(0, p.scores)
        p.scamRisk = scamV2Risk()
        flow.update(ReadingContext("Later selected scam.", false, false)); runCurrent()
        assertEquals(2, p.scams); assertEquals(1, p.alerts.size)
        p.positionResult!!.complete(ReadingPosition.NO_POSITION); advanceUntilIdle()
    }

    @Test fun failingPositionDoesNotCancelFraud() = runTest {
        val p = Ports().apply { positionFailure = true; scamRisk = scamV2Risk() }
        ArticleReadingFlow(this, p).update(selected); advanceUntilIdle()
        assertEquals(1, p.alerts.size); assertEquals(0, p.scores)
    }

    @Test fun danglingBlocksBothAnswersAndAFoldBlocksOnlyAssertion() = runTest {
        for (answer in listOf(ReadingPosition.SHOWN, ReadingPosition.ASSERTION)) {
            val p = Ports().apply { this.answer = answer }
            val flow = ArticleReadingFlow(this, p)
            flow.update(ReadingContext("Dangling context", true, false)); flow.leave(); advanceUntilIdle()
            assertEquals(0, p.scores); assertEquals(1, p.scams)
        }
        assertFalse(readingPositionOpens(ReadingPosition.ASSERTION, true, false, true))
        assertTrue(readingPositionOpens(ReadingPosition.SHOWN, false, false, true))
    }

    @Test fun duplicateSamplesDoNotRepeatAndNewContentInvalidatesEnd() = runTest {
        val p = Ports().apply { answer = ReadingPosition.ASSERTION }
        val flow = ArticleReadingFlow(this, p)
        val dangling = ReadingContext("Dangling", true, false)
        flow.update(dangling); flow.end(); advanceUntilIdle()
        flow.update(selected); flow.update(selected); advanceUntilIdle()
        assertEquals(2, p.positions); assertEquals(2, p.scams); assertEquals(0, p.scores)
        flow.end(); advanceUntilIdle(); assertEquals(1, p.scores)
    }

    @Test fun clearRejectsLateResultsEvenWhenProviderIgnoresCancellation() = runTest {
        val p = Ports().apply { scoreResult = CompletableDeferred(); ignoreScoreCancellation = true }
        val flow = ArticleReadingFlow(this, p)
        flow.update(selected); runCurrent(); assertEquals(1, p.scores)
        flow.clear(); p.scoreResult!!.complete(nudgeV2Risk(90)); advanceUntilIdle()
        assertTrue(p.nudges.isEmpty())
    }

    @Test fun revocationBeforePresentationAndUnauthorizedInputAreQuiet() = runTest {
        val p = Ports().apply { scoreResult = CompletableDeferred() }
        val flow = ArticleReadingFlow(this, p)
        flow.update(selected); runCurrent(); p.allowed = false
        p.scoreResult!!.complete(nudgeV2Risk(90)); advanceUntilIdle()
        assertTrue(p.nudges.isEmpty())
        flow.update(selected); flow.leave(); advanceUntilIdle()
        assertEquals(1, p.positions); assertEquals(1, p.scams)
    }
}
