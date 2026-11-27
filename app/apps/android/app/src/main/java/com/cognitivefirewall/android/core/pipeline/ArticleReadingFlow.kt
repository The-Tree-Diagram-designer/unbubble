package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.contracts.ReasonCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@kotlinx.serialization.Serializable
enum class ReadingPosition { SHOWN, ASSERTION, NO_POSITION, NOT_YET, UNCLEAR }

/** The article context layer supplies selected, redacted context; no raw article buffer is owned here. */
class ReadingContext(val text: String, val dangling: Boolean, val hasMore: Boolean) {
    override fun toString(): String = "ReadingContext(chars=${text.length}, dangling=$dangling, hasMore=$hasMore)"
}

fun readingPositionOpens(position: ReadingPosition?, ended: Boolean, dangling: Boolean, hasMore: Boolean): Boolean =
    !dangling && (position == ReadingPosition.SHOWN || (position == ReadingPosition.ASSERTION && ended && !hasMore))

/** All callbacks run on the host's single pipeline dispatcher. Presentation uses the existing device policies. */
interface ArticleReadingPorts {
    fun authorized(): Boolean
    suspend fun position(context: ReadingContext): ReadingPosition?
    suspend fun scam(context: ReadingContext): PreliminaryRisk
    suspend fun score(context: ReadingContext): PreliminaryRisk
    fun presentScam(risk: PreliminaryRisk): Boolean
    /** The host must use the quiet notification channel for this callback. */
    fun presentNudge(risk: PreliminaryRisk, silent: Boolean): Boolean
    fun now(): Long
    fun reminderLatency(ms: Long) {}
}

/**
 * Kotlin port of pipeline/reading.ts. One instance per article; start dwell, identity, incognito,
 * context selection and fresh privacy gates belong to its host. clear() cancels work on loss of consent.
 * leave() ends reading; it does not cancel an already authorized judgment.
 */
class ArticleReadingFlow(
    private val scope: CoroutineScope, private val ports: ArticleReadingPorts,
    private val onPendingChanged: () -> Unit = {},
    private val onJudgmentStarted: () -> Unit = {},
) {
    private var context: ReadingContext? = null
    private var position: ReadingPosition? = null
    private var revision = 0L
    private var generation = 0L
    private var endedAt: Long? = null
    private var left = false
    private var judging = false
    private var scamShown = false
    private var positionCall: Job? = null
    private val calls = mutableSetOf<Job>()

    val hasContext: Boolean get() = context != null
    val hasPending: Boolean get() = calls.any { it.isActive }

    fun update(next: ReadingContext) {
        if (!ports.authorized()) { clear(); return }
        if (left || next.text.isEmpty()) return
        val old = context
        if (old != null && old.text == next.text && old.dangling == next.dangling && old.hasMore == next.hasMore) return
        context = next
        position = null
        endedAt = null
        val currentRevision = ++revision
        positionCall?.cancel()
        // Every context, independent of the position answer or a position failure.
        start {
            val risk = ports.scam(next)
            currentCoroutineContext().ensureActive()
            deliverScam(risk)
        }
        positionCall = start {
            val answer = ports.position(next)
            currentCoroutineContext().ensureActive()
            if (currentRevision == revision) {
                position = answer
                judgeIfReady(context ?: next) // leave releases the buffer; its authorized short request still owns next
            }
        }
    }

    fun confirmSegmentEnd() {
        context = context?.let { ReadingContext(it.text, it.dangling, hasMore = false) }
        end()
    }

    fun end() {
        if (!ports.authorized()) { clear(); return }
        if (context == null) return
        if (endedAt == null) endedAt = ports.now()
        judgeIfReady(context)
    }

    fun leave() {
        end()
        left = true
        context = null
    }

    fun clear() {
        generation++
        calls.toList().forEach { it.cancel() }
        calls.clear()
        positionCall = null
        context = null
        position = null
        endedAt = null
        left = false
        judging = false
        scamShown = false
    }

    private fun judgeIfReady(selected: ReadingContext?) {
        if (selected == null || judging || !ports.authorized() ||
            !readingPositionOpens(position, endedAt != null, selected.dangling, selected.hasMore)) return
        judging = true
        onJudgmentStarted()
        start {
            val risk = ports.score(selected)
            currentCoroutineContext().ensureActive()
            if (!ports.authorized() || deliverScam(risk) || scamShown || risk.abstained) return@start
            if (risk.nudgeTier == NudgeTier.EPISTEMIC_NUDGE && ports.presentNudge(risk, silent = true)) measured()
        }
    }

    private fun deliverScam(risk: PreliminaryRisk): Boolean {
        if (!ports.authorized() || scamShown || risk.abstained || risk.alertKind != AlertKind.POSSIBLE_SCAM) return false
        if (!ports.presentScam(scamOnlyRisk(risk))) return false
        scamShown = true
        measured()
        return true
    }

    private fun measured() {
        endedAt?.let { ports.reminderLatency((ports.now() - it).coerceAtLeast(0)) }
    }

    private fun start(run: suspend () -> Unit): Job {
        val currentGeneration = generation
        val job = scope.launch {
            if (generation != currentGeneration || !ports.authorized()) return@launch
            try { run() } catch (e: CancellationException) { throw e } catch (_: Exception) { /* quiet failure */ }
        }
        calls += job
        onPendingChanged()
        job.invokeOnCompletion { calls -= job; onPendingChanged() }
        return job
    }
}

/** Only scam fields may reach a blocked article's notification/history/digest sink. */
fun scamOnlyRisk(risk: PreliminaryRisk): PreliminaryRisk {
    val allowed = setOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST, RiskCategory.CREDENTIAL_OR_OTP_REQUEST,
        RiskCategory.IMPERSONATION, RiskCategory.URGENCY_OR_SECRECY_PRESSURE)
    val categoryCodes = mapOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST to ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER,
        RiskCategory.CREDENTIAL_OR_OTP_REQUEST to ReasonCode.ASKS_FOR_PASSWORD_OR_CODE,
        RiskCategory.IMPERSONATION to ReasonCode.CLAIMS_OFFICIAL_AUTHORITY,
        RiskCategory.URGENCY_OR_SECRECY_PRESSURE to ReasonCode.CREATES_URGENCY_OR_SECRECY)
    val categories = risk.categories.filter { it in allowed }
    val codes = categories.mapNotNull { categoryCodes[it] }.toSet()
    val reasons = risk.reasonCodes.mapIndexedNotNull { i, code ->
        risk.reasons.getOrNull(i)?.takeIf { code in codes }?.let { code to it }
    }
    return risk.copy(possibleHarmScore = null, categories = categories,
        reasonCodes = reasons.map { it.first }, reasons = reasons.map { it.second }, contentKind = null, evidenceGapScore = null,
        signals = emptyList(), selfQuestions = emptyList(), topic = null,
        nudgeTier = if (!risk.abstained && risk.alertKind == AlertKind.POSSIBLE_SCAM) NudgeTier.SCAM_ALERT else NudgeTier.NONE)
}
