package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.SessionAuthorization

/*
 * User choices for HOW Global A captures on Android. Stored locally (DataStore), never
 * uploaded. None of them can start anything: the session is still started only by the user's tap.
 */

/** Which OS authorization a user Start requests. Neither is ever used without the pre-session disclosure. */
enum class CaptureMethod(val authorization: SessionAuthorization, val wire: String) {
    /** AccessibilityService "Reading companion" (default, primary channel). */
    READING_COMPANION(SessionAuthorization.ANDROID_ACCESSIBILITY, "reading_companion"),

    /** MediaProjection "screen recording mode" (fallback: API < 30 or no accessibility). Never with Selective Apps. */
    SCREEN_RECORDING(SessionAuthorization.ANDROID_MEDIA_PROJECTION, "screen_recording"),
    ;

    companion object {
        fun fromWire(value: String?): CaptureMethod = entries.firstOrNull { it.wire == value } ?: READING_COMPANION
    }
}

data class CaptureFeatures(
    val method: CaptureMethod = CaptureMethod.READING_COMPANION,
    /** Accessibility window screenshots for OCR of image/video regions (default on; covered by the Global A disclosure). */
    val windowScreenshots: Boolean = true,
    /** EXPERIMENT: read system live-caption windows. Off by default; enabled only after its own disclosure. */
    val liveCaptions: Boolean = false,
    val videoSubtitles: Boolean = false,
    val videoConsentVersion: Int = 0,
)

const val VIDEO_SUBTITLE_CONSENT_VERSION = 1

val CaptureFeatures.videoSubtitlesConsented: Boolean
    get() = videoSubtitles && videoConsentVersion == VIDEO_SUBTITLE_CONSENT_VERSION

/** UI seam (ProtectionSettingsStore in production). */
interface CaptureFeaturesPort {
    val features: kotlinx.coroutines.flow.StateFlow<CaptureFeatures>

    suspend fun set(features: CaptureFeatures)
}
