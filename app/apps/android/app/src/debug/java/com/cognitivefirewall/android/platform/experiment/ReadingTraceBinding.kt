package com.cognitivefirewall.android.platform.experiment

/**
 * Closed numeric trace only; never content, title or identifiers from the source app.
 * e=0 opened, 1 body end, 2 left, 3/4/5 position/scam/score request, 6 notify succeeded, 7 sink accepted,
 * 8 cleared, 9 cancelled/failed. e=6 d=pipeline-end-to-post ms (-1 if not ended); external truth is separate.
 * e=7 d=0 nudge / 1 scam; e=10 d=ReadingPosition ordinal (5 unknown); e=11 d=0 benign / 1 scam / 2 abstained.
 * t is elapsedRealtime in ms; d is event-specific numeric metadata (not a latency for these events).
 */
object ReadingTraceBinding {
    @Volatile private var diagnosticRun = 0L

    fun beginDiagnostics(run: Long) {
        require(run > 0)
        diagnosticRun = run
        diagnostic(0, 1)
    }

    /** Explicit shell fixture only. Closed numeric metadata; release has a no-op implementation. */
    fun diagnostic(event: Int, value: Long) {
        val run = diagnosticRun
        if (run > 0 && event in 0..20 && value >= -1) {
            android.util.Log.i("CfReadingDiag", "s=$run e=$event t=${android.os.SystemClock.elapsedRealtime()} d=$value")
        }
    }

    fun record(session: Long, event: Int, atMs: Long, durationMs: Long) {
        android.util.Log.i("CfArticle", "s=$session e=$event t=$atMs d=$durationMs")
    }
}
