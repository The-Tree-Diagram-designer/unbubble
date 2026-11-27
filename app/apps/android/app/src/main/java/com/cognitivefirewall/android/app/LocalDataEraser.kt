package com.cognitivefirewall.android.app

/**
 * Settings' "Delete all local data" in ONE place (a dedicated entry instead of the Settings screen calling several
 * stores). What it deletes, in this order:
 *  1. held reminder notifications, so none can pop up after the delete with a deleted sentence in it;
 *  2. the reminder record (the flagged sentences, app, time, reason) and its posted notifications;
 *  3. the reading flow's memory (session buffer, seen-before digests, sentence keys, the "Not right" keys and so the
 *     Settings counter; in memory and in cf_reading_state);
 *  4. the video-subtitle results;
 *  5. the old history rows and their encrypted 24-hour excerpts;
 *  6. every posted nudge / scam alert (their text must not stay in the shade or on the lock screen);
 *  7. the digest counts;
 *  8. the last manual-analysis judgment kept in memory for the result card.
 * Settings, consent, app grants, topic choices and the install salt stay (the dialog says so). The bundled model copies in
 * app-private storage are NOT deleted: they hold no user data, come from the APK and would only be copied again.
 *
 * Every step runs even when an earlier one throws (each is isolated); [eraseAll] returns the failed steps (names only, no
 * text) so a caller can count them. Pure: the steps are injected (JVM-tested, LocalDataEraserTest).
 */
class LocalDataEraser(private val steps: List<Pair<Step, () -> Unit>>) {
    enum class Step { HELD_REMINDERS, REMINDER_RECORD, READING_MEMORY, VIDEO_RESULTS, HISTORY, POSTED_ALERTS, DIGEST, MANUAL_JUDGMENT }

    init {
        require(steps.map { it.first } == Step.entries) { "every step once, in order" }
    }

    fun eraseAll(): List<Step> {
        val failed = ArrayList<Step>()
        for ((step, run) in steps) {
            try {
                run()
            } catch (_: RuntimeException) {
                failed += step
            }
        }
        return failed
    }
}
