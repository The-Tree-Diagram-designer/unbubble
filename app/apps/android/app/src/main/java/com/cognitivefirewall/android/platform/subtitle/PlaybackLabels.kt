package com.cognitivefirewall.android.platform.subtitle

enum class PlaybackState { PLAYING, PAUSED, UNKNOWN }

/** A control labelled Pause is an action available during playback. Never infer playback from text churn. */
object PlaybackLabels {
    fun state(label: String): PlaybackState = when (label.trim().lowercase(java.util.Locale.ROOT)) {
        "pause", "pause video", "pause playback", "playing", "video playing", "暂停", "暂停播放", "正在播放" -> PlaybackState.PLAYING
        "play", "play video", "resume", "paused", "video paused", "播放", "继续播放", "已暂停", "视频已暂停" -> PlaybackState.PAUSED
        else -> PlaybackState.UNKNOWN
    }

    private val POSITION = Regex("""^\s*\d+\s*(分钟|分|minutes?|:)\s*\d+.*(/|of|，|,).*\d""", RegexOption.IGNORE_CASE)

    /** A player position label ("0 分钟 49 秒/0 分钟 52 秒", "0:49 / 0:52", "0 minutes 49 seconds of 1 minute 2 seconds"). */
    fun isPosition(label: String): Boolean = label.length <= 80 && POSITION.containsMatchIn(label)
}
