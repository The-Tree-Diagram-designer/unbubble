package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ContentSource

class VideoSubtitleInput(
    val key: String, val appId: String, val windowId: Int, val epoch: Long,
    val source: ContentSource, val text: String, val background: String,
    val quality: Double, val complete: Boolean, val endedAt: Long,
    /** Fresh consent, source-app grant and sensitive-screen check, including after leaving. */
    val permitted: () -> Boolean,
    /** Close exactly this prefix when position opens; later lines form a new segment. */
    val consumed: () -> Unit = {},
) {
    override fun toString() = "VideoSubtitleInput(complete=$complete)"
}
