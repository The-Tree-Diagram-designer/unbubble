package com.cognitivefirewall.android.core.pipeline

/** One active segment, two pending; same-segment revisions coalesce, never supersede another segment. */
class VideoSubtitleQueue(private val start: (VideoSubtitleInput) -> Unit) {
    private var active: VideoSubtitleInput? = null
    private val pending = ArrayDeque<VideoSubtitleInput>()
    private val completed = LinkedHashSet<String>()

    @Synchronized fun offer(input: VideoSubtitleInput): Boolean {
        if (input.key in completed) return true
        if (active?.key == input.key) { active = input; start(input); return true }
        val queued = pending.indexOfFirst { it.key == input.key }
        if (queued >= 0) { pending[queued] = input; return true }
        if (active == null) { active = input; start(input); return true }
        if (pending.size >= 2) return false // caller retains this segment and stops capture until accepted
        pending.addLast(input)
        return true
    }
    @Synchronized fun finish(key: String) {
        if (active?.key != key) return
        completed += key
        while (completed.size > 256) completed.remove(completed.first())
        active = pending.removeFirstOrNull()
        active?.let(start)
    }
    @Synchronized fun clear() { active = null; pending.clear(); completed.clear() }
}
