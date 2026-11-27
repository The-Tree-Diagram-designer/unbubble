package com.cognitivefirewall.android.platform.capture

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import androidx.core.content.ContextCompat
import com.cognitivefirewall.android.app.CapabilityProbe
import com.cognitivefirewall.android.app.CapturePort
import com.cognitivefirewall.android.app.ProjectionGrant
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability

/** The consent dialog result. Handed to the capture service once; never cached or persisted. */
class IntentProjectionGrant(val resultCode: Int, val data: Intent) : ProjectionGrant {
    override fun toString(): String = "IntentProjectionGrant(<opaque>)"
}

/**
 * Global A capability. MediaProjection exists on every supported API level (minSdk 29), but nothing has
 * been validated on a real device, so this is EXPERIMENTAL at best — never SUPPORTED.
 */
class AndroidCapabilityProbe(private val context: Context) : CapabilityProbe {
    override fun detect(): GlobalCaptureCapability =
        if (context.getSystemService(MediaProjectionManager::class.java) != null) {
            GlobalCaptureCapability.EXPERIMENTAL
        } else {
            GlobalCaptureCapability.UNSUPPORTED
        }
}

/** [CapturePort] backed by [ProtectionCaptureService]. */
class AndroidCapturePort(private val context: Context) : CapturePort {
    @Volatile
    internal var running: ProtectionCaptureService? = null

    override fun startProjection(sessionId: String, grant: ProjectionGrant) {
        val g = grant as? IntentProjectionGrant ?: throw IllegalArgumentException("unexpected grant type")
        val intent = Intent(context, ProtectionCaptureService::class.java)
            .putExtra(ProtectionCaptureService.EXTRA_SESSION_ID, sessionId)
            .putExtra(ProtectionCaptureService.EXTRA_RESULT_CODE, g.resultCode)
            .putExtra(ProtectionCaptureService.EXTRA_RESULT_DATA, g.data)
        // Called from the visible Activity's consent callback: a foreground start is permitted.
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Stops a running session. A service that is still starting finds out on its own: before calling
     * getMediaProjection it asks the controller whether the setup is still wanted (it no longer is).
     */
    override fun stopAll() {
        running?.stopCapture()
    }

    override fun clearFrameBuffers() {
        running?.drainFrames()
    }
}
