package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import kotlinx.serialization.Serializable

/** Salted fingerprint plus result metadata only. Never subtitle text, title, background or an excerpt. */
@Serializable
data class VideoResultEntry(val key: String, val at: Long, val risk: PreliminaryRisk,
    val position: ReadingPosition = ReadingPosition.ASSERTION)

interface VideoResultMemory {
    /** Already restored at app startup; no disk I/O on the pipeline dispatcher. */
    fun snapshot(): List<VideoResultEntry>
    fun save(entries: List<VideoResultEntry>)
}
