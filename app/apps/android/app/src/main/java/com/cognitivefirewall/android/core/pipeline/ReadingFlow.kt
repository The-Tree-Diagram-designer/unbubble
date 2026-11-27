package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_DWELL_MS
import com.cognitivefirewall.android.core.reading.PowerHint
import com.cognitivefirewall.android.core.reading.ReadingPipeline
import com.cognitivefirewall.android.core.reading.ReadingPorts
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.SeenTextMemory
import com.cognitivefirewall.android.core.text.redactSensitive

/*
 * The reading flow (core/reading ReadingPipeline: 1.5 s dwell, long-post sessions, seen memory, multi-claim
 * student -> law v3.33 -> ClaimVerdict) on the REAL read path. It replaces the older server-based article flow (three requests:
 * position, scam, score) for every automatic text read:
 *
 *   CfAccessibilityService -> ReadingCompanion (salted item key, lazy guarded text supplier) -> ScanCoordinator.observe:
 *   (1) mode / session / source gates, (2) verified app identity and its grant, then
 *     - accessibility text: the guarded text read and REDACTION ([RedactedRead.redact]) on EVERY read (the flow's own dwell
 *       needs every read: the coordinator's old 1.5 s eligibility is skipped, else two dwells would stack), -> [ReadingFlow.onRead];
 *     - window-screenshot / recording-mode OCR: the coordinator's eligibility (one dwell, no OCR before it), one OCR run,
 *       redaction -> [ReadingFlow.onDwelledRead] (a single-screen unit: OCR has no reliable title or container).
 *   Captions (experiment, off by default) and the video-subtitle experiment keep the old engine (TierSwitchTransport).
 *
 * PRIVACY. A [ScreenRead] reaches the flow only inside a [RedactedRead], and the only way to make one is [RedactedRead.redact]
 * (private constructor), which runs core/text redactSensitive on the title and the text and refuses a likely bank / OTP /
 * password screen. Every read and every delivery asks the coordinator's authorizer (a live session of the read's epoch, the
 * app's current grant and a fresh `scan` decision for it); no answer = nothing analysed or shown. Text stays in memory (the
 * flow's session buffer, dropped on leave); the persisted memory ([ReadingMemory]) is text-free (salted digests and times).
 *
 * THREADING. Everything runs on the coordinator's single thread (the model runs inline in onRead, 0.1–2 s), except
 * [ReadingFlow.noteEvent] (any thread: it only records the time of the latest scroll for the notification hold decision).
 */

/** A reading-flow event from the accessibility layer (metadata only). */
enum class ReadingEvent {
    /** TYPE_VIEW_SCROLLED of the permitted app: the 1.5 s restart. */
    SCROLL,

    /** TYPE_WINDOW_STATE_CHANGED of the permitted app (new activity / window) before its next read. */
    WINDOW,

    /** Screen off / locked, another app in front, Pause / Stop, the service gone: forget the dwell and the session. */
    LEAVE,
}

/**
 * One read of a permitted app that went through the redaction step. Only [redact] makes one (type-level guarantee that the
 * flow never sees unredacted text). Memory only; [toString] has no text.
 */
class RedactedRead private constructor(val read: ScreenRead, val redactions: Int) {
    override fun toString(): String = "RedactedRead($read, redactions=$redactions)"

    companion object {
        /**
         * Redacts [title] and [text] (best effort, core/text redactSensitive: contacts, ids, cards, OTPs, secrets, URLs); null
         * when either looks like a bank / wallet / credential screen, or nothing is left: nothing of that screen may be analysed.
         */
        fun redact(
            appId: String,
            title: String?,
            text: String,
            at: Long,
            container: String? = null,
            chat: Boolean = false,
            host: String? = null,
            venue: String? = null,
        ): RedactedRead? {
            val body = redactSensitive(text)
            if (body.sensitiveScreenLikely) return null
            val head = title?.takeIf { it.isNotBlank() }?.let { redactSensitive(it) }
            if (head?.sensitiveScreenLikely == true) return null
            if (body.text.isBlank()) return null
            val read = ScreenRead(
                appId = appId,
                title = head?.text?.trim()?.takeIf { it.isNotEmpty() },
                visibleText = body.text,
                container = container,
                chat = chat,
                host = host,
                venue = venue?.let { redactSensitive(it).text },
                at = at,
            )
            return RedactedRead(read, body.count + (head?.count ?: 0))
        }
    }
}

/** The coordinator's view of the reading flow (implemented by [ReadingFlowHost]). */
interface ReadingFlow {
    /** A model is ready (cheap; no load). False: nothing is read automatically for the flow. */
    val available: Boolean

    /** One redacted read; [authorized] answers for an app id whether the read's session and the app's grant still hold. */
    fun onRead(read: RedactedRead, authorized: (String) -> Boolean)

    /** One redacted read whose 1.5 s dwell the coordinator's eligibility already established (window-screenshot OCR). */
    fun onDwelledRead(read: RedactedRead, authorized: (String) -> Boolean)

    /** A scroll / window / leave event (coordinator thread). */
    fun onEvent(event: ReadingEvent, at: Long)

    /** Any thread: notes the event's time before it is queued (the "is the user scrolling now?" check). */
    fun noteEvent(event: ReadingEvent, at: Long) = Unit

    /** Consent withdrawn or local data deleted: the session, the seen memory, the sentence keys and the stored copy of both. */
    fun clear()
}

/** Text-free persisted memory of the flow: seen-before digests and sentence de-duplication keys. */
class ReadingMemorySnapshot(val seen: List<SeenTextMemory.Entry<*>>, val delivered: List<String>) {
    override fun toString(): String = "ReadingMemorySnapshot(seen=${seen.size}, delivered=${delivered.size})"
}

/** The flow's store (production: data/ReadingStateStore through AppGraph). Calls come from the coordinator thread. */
interface ReadingMemory {
    fun save(snapshot: ReadingMemorySnapshot)

    fun clear()
}

/** Where the flow's reminders go after a read (production: AppGraph -> reminder record, notifications, scam alert). */
interface ReadingDelivery {
    /** The pipeline delivered reminders into its sink during this read; [holdMs] > 0 while the user is still scrolling. */
    fun afterRead(holdMs: Long)

    /** The user stopped scrolling or left the app: send the held notifications now. */
    fun releaseHeld()

    /** Consent withdrawn / data deleted: drop what is held without a notification. */
    fun dropHeld()
}

/**
 * The production [ReadingFlow]: builds the [ReadingPipeline] lazily once a model is ready ([open], with this host as its
 * [ReadingPorts]), restores the text-free memory, runs the reads, decides the notification hold and saves the memory.
 *
 * Notification hold: reminders that come out of a read are notified at once,
 * unless a scroll event came within [scrollSettleMs] before delivery (the user is scrolling again while the model ran): then
 * they are held for at most [maxHoldMs] and released by the next settled read or by leaving the app.
 */
class ReadingFlowHost(
    private val modelReady: () -> Boolean,
    private val open: (ReadingPorts) -> ReadingPipeline?,
    private val delivery: ReadingDelivery,
    private val mono: () -> Long,
    private val power: () -> PowerHint? = { null },
    private val memory: ReadingMemory? = null,
    restore: ReadingMemorySnapshot? = null,
    private val dwellMs: Long = DEFAULT_MIN_DWELL_MS,
    private val scrollSettleMs: Long = 600,
    private val maxHoldMs: Long = MAX_HOLD_MS,
) : ReadingFlow, ReadingPorts {
    @Volatile private var restore: ReadingMemorySnapshot? = restore
    @Volatile private var lastScrollAt: Long? = null
    @Volatile private var reopen = false
    private var pipeline: ReadingPipeline? = null
    private var authorizer: ((String) -> Boolean)? = null

    /** The pipeline when built (tests, debug counters); null before the first read with a ready model. */
    val current: ReadingPipeline? get() = pipeline

    override val available: Boolean get() = try { modelReady() } catch (_: RuntimeException) { false }

    /** Any thread: the next read rebuilds the pipeline (debug model switch); the memory carries over. */
    fun invalidate() { reopen = true }

    /** Seeds the memory to restore when the pipeline is built (startup; ignored once built). */
    fun restoreFrom(snapshot: ReadingMemorySnapshot?) { if (pipeline == null) restore = snapshot }

    override fun authorized(appId: String): Boolean = try { authorizer?.invoke(appId) == true } catch (_: RuntimeException) { false }

    override fun power(): PowerHint? = try { power.invoke() } catch (_: RuntimeException) { null }

    private fun pipelineOrNull(): ReadingPipeline? {
        if (reopen) {
            reopen = false
            pipeline?.let { p -> restore = snapshotOf(p); p.clear() }
            pipeline = null
        }
        pipeline?.let { return it }
        if (!available) return null
        val p = try { open(this) } catch (_: RuntimeException) { null } ?: return null
        restore?.let { s -> try { p.seen.restore(s.seen); p.restoreDelivered(s.delivered) } catch (_: RuntimeException) { } }
        restore = null
        pipeline = p
        return p
    }

    override fun onRead(read: RedactedRead, authorized: (String) -> Boolean) {
        val p = pipelineOrNull() ?: return
        authorizer = authorized
        try {
            after(p, read.read, p.onRead(read.read))
        } finally {
            authorizer = null
        }
    }

    override fun onDwelledRead(read: RedactedRead, authorized: (String) -> Boolean) {
        val p = pipelineOrNull() ?: return
        val r = read.read
        authorizer = authorized
        try {
            // The coordinator's eligibility watched this region (same structural key, no scroll) for ≥ 1.5 s before its ONE OCR
            // run: the read is fed as seen at the start of that dwell and now, so the flow's own dwell gate qualifies it once.
            p.onRead(ScreenRead(r.appId, r.title, r.visibleText, r.fullText, r.container, r.chat, r.incognito, r.host, r.venue, r.at - dwellMs))
            after(p, r, p.onRead(r))
        } finally {
            authorizer = null
        }
    }

    private fun after(p: ReadingPipeline, read: ScreenRead, out: ReadingPipeline.ReadOutcome) {
        val scroll = lastScrollAt
        if (scroll == null || read.at - scroll >= scrollSettleMs) safely { delivery.releaseHeld() }
        if (out.delivered.isNotEmpty()) {
            val now = mono()
            val scrolling = lastScrollAt?.let { now - it < scrollSettleMs } == true
            safely { delivery.afterRead(if (scrolling) maxHoldMs else 0L) }
        }
        if ((out.judgment != null && !out.reused) || out.delivered.isNotEmpty()) save(p)
    }

    override fun onEvent(event: ReadingEvent, at: Long) {
        noteEvent(event, at)
        val p = pipeline
        when (event) {
            ReadingEvent.SCROLL -> p?.onScroll(at)
            ReadingEvent.WINDOW -> p?.onWindowChange(at)
            ReadingEvent.LEAVE -> {
                p?.leave()
                safely { delivery.releaseHeld() }
            }
        }
    }

    override fun noteEvent(event: ReadingEvent, at: Long) {
        if (event == ReadingEvent.SCROLL) lastScrollAt = at
    }

    override fun clear() {
        pipeline?.clear()
        restore = null
        lastScrollAt = null
        safely { delivery.dropHeld() }
        try { memory?.clear() } catch (_: RuntimeException) { }
    }

    private fun save(p: ReadingPipeline) {
        val m = memory ?: return
        try { m.save(snapshotOf(p)) } catch (_: RuntimeException) { }
    }

    private fun snapshotOf(p: ReadingPipeline) = ReadingMemorySnapshot(p.seen.entries(), p.deliveredKeys())

    private inline fun safely(block: () -> Unit) {
        try { block() } catch (_: RuntimeException) { }
    }

    companion object {
        /** The longest a notification is held while the user scrolls (ReminderDeliveryPolicy.MAX_HOLD_MS). */
        const val MAX_HOLD_MS: Long = 30_000L
    }
}
