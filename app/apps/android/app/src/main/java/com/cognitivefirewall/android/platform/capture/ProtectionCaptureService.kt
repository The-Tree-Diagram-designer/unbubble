package com.cognitivefirewall.android.platform.capture

import android.app.KeyguardManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.app.AppGraph
import com.cognitivefirewall.android.app.StatusModel
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.pipeline.AutomaticObservation
import com.cognitivefirewall.android.core.pipeline.ObservationKind
import com.cognitivefirewall.android.core.pipeline.ScreenFlags
import com.cognitivefirewall.android.data.SecureIds
import com.cognitivefirewall.android.platform.notifications.KeepAlive
import com.cognitivefirewall.android.platform.notifications.NotificationIds

/**
 * Foreground service of type `mediaProjection` that owns ONE capture session. Started only by the controller from the
 * consent result of a user-started session.
 *
 * Order (Android 14+ rules, applied on every API level):
 *   startForeground(mediaProjection) → ask the controller the setup is still wanted →
 *   getMediaProjection(resultCode, data) (the Intent is used once and dropped) → registerCallback →
 *   createVirtualDisplay ONCE with a reduced-resolution ImageReader → controller.onProjectionStarted
 *   (only then OS_CONSENT_GRANTED).
 * Resize uses VirtualDisplay.resize/setSurface, never a second createVirtualDisplay.
 *
 * This is the FALLBACK ("screen recording mode"), started only by an explicit tap
 * (Home or the Quick Settings tile → in-app disclosure → system dialog).
 * Frames: ≤ 1 fps; every image is acquired and closed; pixels are copied (in memory only, never to
 * disk, never retained) ONLY if the gates allow analysis at that instant, the pipeline wants frames —
 * which the fail-closed placeholder never does — and, while the accessibility service is connected, its
 * fresh foreground decision allows the current app ([FrameForeground]). START_NOT_STICKY: never restarted with a stale token.
 * Nothing here is device-tested.
 */
class ProtectionCaptureService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val frameLock = Any()
    private val sampler = FrameSampler()

    private var graph: AppGraph? = null
    private var sessionId: String? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var frameThread: HandlerThread? = null
    private var frameHandler: Handler? = null
    private var densityDpi: Int = DisplayMetrics.DENSITY_DEFAULT
    private var torn = false

    /** Per-service-instance salt for recording-frame identities (memory only, never stored or uploaded). */
    private val frameSalt: String = SecureIds.base64Url(24)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        graph = (application as? CfApplication)?.graph
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val g = graph ?: run {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(EXTRA_SESSION_ID)
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java) }

        // 1. Foreground first: required before getMediaProjection() (targetSdk 34+ SecurityException otherwise).
        try {
            val model = g.controller.statusModel()
                ?: StatusModel(CaptureSessionState.AWAITING_OS_CONSENT, SessionAuthorization.ANDROID_MEDIA_PROJECTION, false, false, false, null)
            ServiceCompat.startForeground(this, NotificationIds.STATUS, g.notifications.buildStatus(model), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: RuntimeException) {
            if (id != null) g.controller.onProjectionSetupFailed(id)
            if (sessionId == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        // A foreground service keeps the process active; scam alerts held minimal may come back in full.
        g.notifications.onKeepAliveGained(KeepAlive.CAPTURE)

        // A second start while a session runs is never adopted (one consent → one projection).
        if (sessionId != null) {
            if (id != null && id != sessionId) g.controller.onProjectionSetupFailed(id)
            return START_NOT_STICKY
        }
        if (id == null || data == null || !g.controller.isProjectionSetupWanted(id)) {
            // Stopped/abandoned while the service was starting: never call getMediaProjection.
            if (id != null) g.controller.onProjectionSetupFailed(id)
            finish()
            return START_NOT_STICKY
        }
        setup(g, id, resultCode, data)
        return START_NOT_STICKY
    }

    private fun setup(g: AppGraph, id: String, resultCode: Int, data: Intent) {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java) ?: error("MediaProjectionManager unavailable")
            val mp = mpm.getMediaProjection(resultCode, data) ?: error("projection unavailable")
            // A fresh session in this instance (never a second display on an old projection: the old
            // one was released by teardown, and `sessionId != null` refuses a second setup).
            synchronized(frameLock) { torn = false }
            projection = mp
            sessionId = id
            g.capturePort.running = this
            mp.registerCallback(callback, main)
            val metrics = realMetrics()
            densityDpi = metrics.densityDpi
            val size = CaptureGeometry.reduced(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            val thread = HandlerThread("cf-frames").apply { start() }
            frameThread = thread
            frameHandler = Handler(thread.looper)
            val r = newReader(size)
            reader = r
            display = mp.createVirtualDisplay(
                "cf-protection",
                size.width,
                size.height,
                size.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface,
                null,
                null,
            ) ?: error("virtual display unavailable")
        } catch (e: RuntimeException) {
            teardown()
            g.controller.onProjectionSetupFailed(id)
            return
        }
        // Only now does the state machine see OS_CONSENT_GRANTED. If it no longer wants us: release.
        if (!g.controller.onProjectionStarted(id)) teardown()
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            val id = sessionId ?: return
            val cause = ProjectionStopCause.of(keyguardLocked(), interactive())
            teardown()
            // No-op in the controller if it already ended this session (e.g. our own STOP_OS_CAPTURE).
            graph?.controller?.onProjectionStopped(id, cause)
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            resize(width, height)
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            val id = sessionId ?: return
            graph?.controller?.onCapturedContentVisibilityChanged(id, isVisible)
        }
    }

    private fun newReader(size: CaptureGeometry.Size): ImageReader =
        ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onImage(it) }, frameHandler)
        }

    private fun onImage(r: ImageReader) {
        val g = graph ?: return
        synchronized(frameLock) {
            if (torn || r !== reader) return
            val image = try {
                r.acquireLatestImage()
            } catch (_: IllegalStateException) {
                null
            } ?: return
            try {
                val snapshot = g.controller.snapshot
                var firstForeground: FrameForeground? = null
                val decision = sampler.decide(
                    nowMonoMs = SystemClock.elapsedRealtime(),
                    gates = g.controller.gates(),
                    sessionMatches = snapshot.session.captureSessionId == sessionId &&
                        snapshot.session.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION,
                    // A frame that could not be read is never copied (OCR unavailable on this device).
                    pipelineWantsFrames = g.pipeline.wantsFrames() && g.ocr.available,
                    foreground = { g.recordingFrameForeground().also { firstForeground = it } },
                )
                if (decision != FrameDecision.READ) return
                // Pixels are touched only here, after every gate passed at this instant.
                val bitmap = ImageFrames.toBitmap(image) ?: return
                // Re-check after the copy (app switch / lock / pause while copying ⇒ drop unread).
                val stillSession = g.controller.snapshot.session.let {
                    it.captureSessionId == sessionId && it.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION && it.epoch == snapshot.session.epoch
                }
                val again = try {
                    g.recordingFrameForeground()
                } catch (_: RuntimeException) {
                    FrameForeground.BLOCKED
                }
                if (!stillSession || !g.controller.gates().canAutoAnalyze || !FrameSettle.confirms(firstForeground ?: FrameForeground.BLOCKED, again)) {
                    bitmap.recycle()
                    return
                }
                val frame = BitmapFrame(SecureIds.opaqueId(), bitmap)
                val blank = ImageFrames.looksBlank(bitmap)
                try {
                    g.pipeline.submitAutomatic(
                        AutomaticObservation(
                            kind = ObservationKind.OCR_FRAME,
                            source = ContentSource.ANDROID_OCR,
                            appIdVerified = null, // Global A frames have no OS-verified package
                            windowInfo = null,
                            itemKey = FrameKeys.keyOf(FrameKeys.lumas(bitmap), frameSalt),
                            visibleFraction = 1.0,
                            screen = ScreenFlags(
                                interactive = snapshot.screen.interactive,
                                locked = snapshot.screen.locked,
                                foregroundStable = true,
                                offscreenPreload = false,
                                secureOrBlackFrame = blank,
                                overlayOrShadeVisible = false,
                            ),
                            text = null,
                            frame = frame,
                            epoch = snapshot.session.epoch,
                            at = SystemClock.elapsedRealtime(),
                        ),
                    )
                } catch (e: RuntimeException) {
                    frame.release()
                }
            } finally {
                image.close()
            }
        }
    }

    private fun resize(width: Int, height: Int) {
        val g = graph ?: return
        synchronized(frameLock) {
            if (torn) return
            val vd = display ?: return
            val size = CaptureGeometry.reduced(width, height, densityDpi)
            val old = reader
            val next = try {
                newReader(size)
            } catch (_: RuntimeException) {
                return
            }
            vd.resize(size.width, size.height, size.densityDpi)
            vd.surface = next.surface
            reader = next
            old?.setOnImageAvailableListener(null, null)
            old?.close()
            sampler.reset()
        }
        g.pipeline.onFrameSourceChanged()
    }

    /** CLEAR_FRAME_BUFFERS: drop whatever the reader still queues (nothing is retained between frames). */
    fun drainFrames() {
        synchronized(frameLock) {
            val r = reader ?: return
            try {
                r.acquireLatestImage()?.close()
            } catch (_: IllegalStateException) {
                // nothing queued
            }
            sampler.reset()
        }
    }

    /** STOP_OS_CAPTURE (controller). Idempotent; may be called from any thread. */
    fun stopCapture() {
        if (Looper.myLooper() == Looper.getMainLooper()) teardown() else main.post { teardown() }
    }

    private fun teardown() {
        val mp: MediaProjection?
        synchronized(frameLock) {
            if (torn && projection == null && display == null && reader == null) {
                finish()
                return
            }
            torn = true
            try {
                display?.release()
            } catch (_: RuntimeException) {
            }
            display = null
            reader?.setOnImageAvailableListener(null, null)
            try {
                reader?.close()
            } catch (_: RuntimeException) {
            }
            reader = null
            mp = projection
            projection = null
        }
        sessionId = null
        try {
            mp?.unregisterCallback(callback)
            mp?.stop()
        } catch (_: RuntimeException) {
        }
        frameThread?.quitSafely()
        frameThread = null
        frameHandler = null
        val g = graph
        if (g != null && g.capturePort.running === this) g.capturePort.running = null
        finish()
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        val id = sessionId
        if (id != null) {
            teardown()
            graph?.controller?.onProjectionStopped(id, ProjectionStopCause.of(keyguardLocked(), interactive()))
        }
        // This foreground service kept the process active; without it the process may become cached and miss the next
        // SCREEN_OFF, so the current nudge is removed now and the scam alerts stay minimal until a keep-alive is back
        // (on Android 15 QPR1+ this runs at every lock: Android ends the projection).
        graph?.notifications?.onKeepAliveLost(KeepAlive.CAPTURE)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        val d = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        if (d != null) d.getRealMetrics(metrics) else metrics.setTo(resources.displayMetrics)
        return metrics
    }

    private fun keyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true

    private fun interactive(): Boolean = getSystemService(PowerManager::class.java)?.isInteractive ?: false

    companion object {
        const val EXTRA_SESSION_ID = "com.cognitivefirewall.android.extra.SESSION_ID"
        const val EXTRA_RESULT_CODE = "com.cognitivefirewall.android.extra.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "com.cognitivefirewall.android.extra.RESULT_DATA"
    }
}
