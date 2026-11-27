package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.gating.FictionBlocklist
import com.cognitivefirewall.android.core.text.literatureLikeness

/*
 * The reading flow end to end, model-independent: reads of a permitted app -> "is the user reading?" ([DwellGate])
 * -> session / stitching ([ReadingSessionTracker]) -> seen-before memory ([SeenTextMemory]) -> the analyzer ([UnitAnalyzer]:
 * on the phone the multi-claim student + law v3.33) -> which verdicts may be shown now ([ReadingReminder] to a [ReminderSink]).
 * Pure Kotlin; the host (accessibility layer) calls it on ONE reading thread (not the main thread: the analyzer runs inline).
 *
 * PRIVACY. Every read first asks [ReadingPorts.authorized] (a live authorized session and the app's grant, read fresh): when it
 * says no, everything is forgotten and nothing is analysed (zero passive analysis without an authorized session). It is asked
 * again right before anything is delivered. Text stays in memory only (the session buffer, dropped on leave); the seen memory
 * and reminder de-duplication keep salted digests; counters are counts. Nothing leaves the phone.
 *
 * LITERATURE (novels, poetry, prose) is never analysed: a read whose address-bar host is a fiction or
 * literature site is dropped with everything (FictionBlocklist.siteMatch), a unit that scores as literature (core/text
 * literatureLikeness, with the venue name when known) is skipped and its session stays skipped. Reading / literature apps never
 * get here: the foreground gate blocks them before any read (FictionBlocklist.applyTo, listedByLabel).
 *
 * WHEN A VERDICT IS SHOWN (the whole post is judged, but only sentences that were on screen while the user dwelled are reminded):
 *  - POST-level verdicts (scam warning / verification prompt) at once (scam never waits);
 *  - a verdict on a body sentence once that sentence has been on a settled screen of this session (a single-screen unit: at
 *    once); until then it is HELD and released by the read that shows it; when the session ends, held verdicts are dropped
 *    (never shown);
 *  - a verdict on the headline: at once (the title is what the session opened on);
 *  - a verdict whose sentence is unknown (incidental level-5 sentence, pointer none / out of range): once every sentence of the
 *    judged unit has been on screen (for a single screen: at once);
 *  - each (kind, sentence) at most once across posts and apps (de-duplication, salted sentence key; memory only for now);
 *  - never a sentence the user marked "not right" ([suppressedSentence] answers for its salted sentence key, any kind);
 *  - results of a FAKE model are delivered with [ReadingReminder.fake] = true: the UI must label them, never present them as
 *    an analysis.
 *
 * POWER: while [ReadingPorts.power] reports Battery Saver, the user's own "省电" switch, a battery under
 * [ReadingPipelineConfig.batteryFloorPct] or a hot phone (charging lifts the Battery Saver and low-battery pauses, not the user's
 * switch or heat), due judgments are PAUSED (the reads
 * are still stitched; nothing of the session cap is used). The per-phone speed test and the light profile for slow phones are
 * later work (they need the measurement).
 */

/** Power state read when a judgment is due; null fields = unknown. [userSaver]: a user "省电" (power saving) switch; not
 *  implemented, stays false. */
data class PowerHint(val batterySaver: Boolean = false, val levelPct: Int = -1, val charging: Boolean = false, val hot: Boolean = false, val userSaver: Boolean = false)

interface ReadingPorts {
    /** A live authorized session AND the app's current grant, read fresh. False -> zero passive analysis. */
    fun authorized(appId: String): Boolean
    /** Read when a judgment is due; null = unknown (no throttling). */
    fun power(): PowerHint? = null
}

/** One verdict that may be shown now. [fake]: from a stand-in model (label it). Memory only; [toString] has no text. */
class ReadingReminder(val verdict: ClaimVerdict, val appId: String, val sessionId: Long?, val fake: Boolean, val at: Long) {
    override fun toString(): String = "ReadingReminder($verdict, session=$sessionId, fake=$fake, at=$at)"
}

fun interface ReminderSink {
    fun deliver(reminder: ReadingReminder)
}

data class ReadingPipelineConfig(
    val dwell: DwellConfig = DwellConfig(),
    val stitch: StitchConfig = StitchConfig(),
    val pauseOnBatterySaver: Boolean = true,
    val batteryFloorPct: Int = 15,
    val pauseWhenHot: Boolean = true,
    val runWhileCharging: Boolean = true,
    /** De-duplication memory (keys only). */
    val deliveredMemory: Int = 4_096,
)

class ReadingPipeline(
    val config: ReadingPipelineConfig = ReadingPipelineConfig(),
    private val ports: ReadingPorts,
    private val analyzer: UnitAnalyzer,
    private val sink: ReminderSink,
    private val salt: String,
    wallClock: () -> Long = System::currentTimeMillis,
    splitter: (String) -> List<String> = ReadingSessionTracker::defaultSplit,
    val counters: ReadingCounters = ReadingCounters(),
    /** Whether the user marked this sentence key ([ReadingFingerprint.sentenceKey]) "not right" on this phone. */
    private val suppressedSentence: (String) -> Boolean = { false },
) {
    val dwell = DwellGate(config.dwell)
    val sessions = ReadingSessionTracker(config.stitch, salt, splitter)
    /** Seen-before memory of judged units: identical units reuse the earlier judgment. */
    val seen = SeenTextMemory<UnitJudgment>(salt, wallClock)

    private class Held(val reminder: ReadingReminder, val dedupe: String, val need: Set<String>)
    /** The session whose text scored as fiction (never analysed again). */
    private var fictionSession: Long? = null
    private val held = ArrayList<Held>()
    private var onScreenSeen = HashSet<String>()
    private var heldSession: Long? = null
    private val delivered = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > config.deliveredMemory
    }

    /** What one read did (for tests and the debug trace; no text). */
    class ReadOutcome(val dwell: DwellStatus?, val step: StitchStep?, val judgment: UnitJudgment?, val reused: Boolean, val delivered: List<ReadingReminder>)

    /** A scroll event of the read app. */
    fun onScroll(at: Long) { dwell.onScroll(at); counters.count("dwell_reset_scroll") }

    /** A window-state event (new activity / window) before its next read. */
    fun onWindowChange(at: Long) { dwell.onWindowChange(at); counters.count("dwell_reset_window") }

    /** Screen off, locked, another app in front, Pause / Stop: forget the dwell and the session (held verdicts are dropped). */
    fun leave() {
        dwell.leave()
        sessions.leave()?.let { counters.count("sessions_ended_left") }
        dropHeld()
    }

    /** Consent withdrawn or local data deleted: [leave] plus the seen memory and the de-duplication keys. */
    fun clear() {
        leave()
        seen.clear()
        delivered.clear()
    }

    /**
     * The de-duplication keys (salted digests, no text), oldest first, for the on-device store (AppGraph keeps
     * them in cf_reading_state, deleted with local data and on consent withdrawal; never backed up). Keys of a verdict without a
     * known sentence are scoped to a session number, which restarts in every process: they are left out (a new process could
     * reuse the number and wrongly suppress a reminder).
     */
    fun deliveredKeys(): List<String> = delivered.keys.filter { !it.contains(":session") }

    /** Restores keys saved by [deliveredKeys] (only well-formed digests; the newest are kept when over the bound). */
    fun restoreDelivered(keys: List<String>) {
        for (k in keys) if (k.length in 8..200 && k.none { it.isWhitespace() }) delivered[k] = true
    }

    fun onRead(read: ScreenRead): ReadOutcome {
        counters.count("observations")
        if (!ports.authorized(read.appId)) {
            counters.count("skipped_not_authorized")
            leave()
            return ReadOutcome(null, null, null, false, emptyList())
        }
        // Novels are never analysed. URL layer: a fiction site's page is left at once, nothing of it is kept.
        if (read.host != null && fictionSite(read.host)) {
            counters.count("skipped_literature_site")
            leave()
            return ReadOutcome(null, null, null, false, emptyList())
        }
        dwell.onWindow(read.appId + "\u001f" + (read.container ?: ""), read.at)
        val st = dwell.onObservation(ReadingFingerprint.stabilityKey(read.visibleText), read.at)
        if (st.startAt == read.at && st.lastReset == DwellResetCause.TEXT_CHANGED) counters.count("dwell_reset_text")
        if (st.startAt == read.at && st.lastReset == DwellResetCause.GAP) counters.count("dwell_reset_gap")
        if (st.qualifiedNow) counters.count("dwell_qualified")

        val power = try { ports.power() } catch (e: RuntimeException) { null }
        val step = sessions.onRead(read, st.qualifiedNow, st.settled, canJudge = !paused(power))
        when (step.ended) {
            SessionEndReason.APP_CHANGED -> counters.count("sessions_ended_app")
            SessionEndReason.TITLE_CHANGED -> counters.count("sessions_ended_title")
            SessionEndReason.TIMEOUT -> counters.count("sessions_ended_timeout")
            SessionEndReason.LEFT -> counters.count("sessions_ended_left")
            null -> Unit
        }
        if (step.ended != null || step.sessionId != heldSession) dropHeld()
        heldSession = step.sessionId
        if (step.opened) counters.count("sessions_opened")
        if (step.appended > 0 && !step.opened) { counters.count("stitch_appends"); counters.count("stitch_sentences", step.appended.toLong()) }
        step.skip?.let { counters.count("skipped_" + it.name.lowercase().let { n -> if (n == "paused") "power" else n }) }
        if (step.sessionId != null) onScreenSeen.addAll(step.onScreenKeys)

        // Text layer: a session once scored as fiction stays fiction (its later screens may carry no cue at all).
        if (step.sessionId != null && step.sessionId == fictionSession) {
            if (step.unit != null) counters.count("skipped_literature_text")
            return ReadOutcome(st, step, null, false, emptyList())
        }
        val out = ArrayList<ReadingReminder>()
        if (step.sessionId != null) release(read.appId, out)
        val unit = step.unit ?: return ReadOutcome(st, step, null, false, out)
        if (literatureLikeness(unit.text, unit.title, read.venue).literature) {
            counters.count("skipped_literature_text")
            if (step.sessionId != null) { fictionSession = step.sessionId; dropHeld() }
            return ReadOutcome(st, step, null, false, out)
        }

        if (unit.truncated) counters.count("stitch_truncated")
        if (unit.single) counters.count("units_single")
        val seenText = (unit.title ?: "") + "\n" + unit.text
        val hit = seen.lookup(seenText)
        val reused = hit?.exact == true && hit.result != null
        val judgment = if (reused) { counters.count("skipped_seen"); hit.result } else {
            counters.count("analyses")
            val j = try { analyzer.analyze(unit) } catch (e: RuntimeException) { UnitJudgment.failed() }
            counters.model(j.modelCalls, j.modelNanos)
            for ((f, n) in j.flags) counters.decodeFlag(f, n)
            if (j.fake) counters.count("analysis_fake")
            if (j.failed) counters.count("analysis_failed") else seen.remember(seenText, j)
            j
        }
        if (!judgment.failed) present(read, unit, judgment, out)
        return ReadOutcome(st, step, judgment, reused, out)
    }

    private fun fictionSite(host: String): Boolean = try { FictionBlocklist.bundled.siteMatch(host) != null } catch (_: RuntimeException) { true }

    private fun paused(p: PowerHint?): Boolean {
        p ?: return false
        if (p.userSaver) return true
        if (config.pauseWhenHot && p.hot) return true // heat pauses even while charging
        if (p.charging && config.runWhileCharging) return false
        if (config.pauseOnBatterySaver && p.batterySaver) return true
        return p.levelPct in 0 until config.batteryFloorPct
    }

    private fun present(read: ScreenRead, unit: ReadingUnit, j: UnitJudgment, out: MutableList<ReadingReminder>) {
        val allKeys = unit.sentences.mapTo(LinkedHashSet()) { it.key }
        for (v in j.verdicts) {
            val r = ReadingReminder(v, read.appId, unit.sessionId, j.fake, read.at)
            val s = v.sentence
            val text = v.sentenceText
            if (markedWrong(text)) { counters.count("reminders_suppressed_wrong"); continue }
            // De-duplication: one sentence once across posts and apps; a verdict without a known sentence once per session (or unit)
            val dedupe = v.kind.name + ":" + when {
                text != null -> ReadingFingerprint.sentenceKey(text, salt)
                unit.sessionId != null -> "session" + unit.sessionId + ":" + v.scope + ":" + v.claimIndex
                else -> ReadingFingerprint.seenKey((unit.title ?: "") + "\n" + unit.text, salt) + ":" + v.scope + ":" + v.claimIndex
            }
            if (delivered.containsKey(dedupe) || held.any { it.dedupe == dedupe }) { counters.count("reminders_deduped"); continue }
            val need: Set<String> = when {
                v.postLevel || unit.single -> emptySet()
                s != null && s.inHeadline -> emptySet()
                s != null && s.located -> unit.sentenceAt(s.start)?.let { setOf(it.key) } ?: allKeys
                else -> allKeys
            }
            if (need.all { it in onScreenSeen } || need.isEmpty()) deliver(r, dedupe, out)
            else { held.add(Held(r, dedupe, need)); counters.count("reminders_held") }
        }
    }

    private fun release(appId: String, out: MutableList<ReadingReminder>) {
        if (held.isEmpty()) return
        val ready = held.filter { h -> h.need.all { it in onScreenSeen } }
        if (ready.isEmpty()) return
        held.removeAll(ready.toSet())
        for (h in ready) { counters.count("reminders_released"); deliver(h.reminder, h.dedupe, out) }
    }

    /** The sentence was marked "not right" (a failing check counts as not marked: the mark only ever silences). */
    private fun markedWrong(text: String?): Boolean {
        text ?: return false
        return try { suppressedSentence(ReadingFingerprint.sentenceKey(text, salt)) } catch (_: RuntimeException) { false }
    }

    private fun deliver(r: ReadingReminder, dedupe: String, out: MutableList<ReadingReminder>) {
        if (!ports.authorized(r.appId)) return // fresh check right before presenting
        // A held verdict whose sentence was marked "not right" while it waited.
        if (markedWrong(r.verdict.sentenceText)) { counters.count("reminders_suppressed_wrong"); return }
        delivered[dedupe] = true
        counters.count("reminders_delivered")
        if (r.fake) counters.count("reminders_fake")
        out.add(r)
        try { sink.deliver(r) } catch (_: RuntimeException) { /* the sink's failure is its own; the flow goes on */ }
    }

    private fun dropHeld() {
        if (held.isNotEmpty()) counters.count("reminders_dropped_unseen", held.size.toLong())
        held.clear()
        onScreenSeen = HashSet()
    }
}
