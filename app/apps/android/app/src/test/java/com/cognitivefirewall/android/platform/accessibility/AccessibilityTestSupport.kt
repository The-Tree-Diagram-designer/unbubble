package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.StoredAppGrant
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.reduceProtection

/** Fake, made-up package names only. */
const val SOCIAL = "com.example.social"
const val NEWS = "com.example.news"
const val BANK = "com.chase.sig.android" // in the curated sensitive catalog
const val IME = "com.example.keyboard"

const val NOW_MS: Long = 1_760_000_000_000L
val NOW_ISO: String = IsoTime.formatMillis(NOW_MS)

fun reduceAll(start: ProtectionSnapshot, vararg events: ProtectionEvent): ProtectionSnapshot =
    events.fold(start) { s, e ->
        val t = reduceProtection(s, e)
        check(t.rejected == null) { "setup event ${e.eventType} rejected: ${t.rejected}" }
        t.snapshot
    }

/** Global A chosen (v2.5 defaults on Android: Selective Apps and always-on), no session. */
fun globalInactive(): ProtectionSnapshot = reduceAll(
    initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL),
    ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION),
    ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION),
)

fun selectiveActive(): ProtectionSnapshot = reduceAll(
    globalInactive(),
    ProtectionEvent.SelectiveAppsSet(true),
    ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION),
    ProtectionEvent.OsConsentGranted("fake-a11y-session", SessionAuthorization.ANDROID_ACCESSIBILITY),
)

/** Reading companion in the All-apps-except-sensitive scope (selectiveApps = false: the explicit choice). */
fun allAppsActive(): ProtectionSnapshot = reduceAll(
    globalInactive(),
    ProtectionEvent.SelectiveAppsSet(false),
    ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION),
    ProtectionEvent.OsConsentGranted("fake-a11y-session", SessionAuthorization.ANDROID_ACCESSIBILITY),
)

/** Screen recording mode (MediaProjection) session; refused under Selective Apps, so the explicit all-apps choice first. */
fun recordingActive(): ProtectionSnapshot = reduceAll(
    globalInactive(),
    ProtectionEvent.SelectiveAppsSet(false),
    ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.ANDROID_MEDIA_PROJECTION),
    ProtectionEvent.OsConsentGranted("fake-mp-session", SessionAuthorization.ANDROID_MEDIA_PROJECTION),
)

fun privateMode(): ProtectionSnapshot = reduceAll(
    initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL),
    ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL),
)

fun allowed(vararg apps: String): GrantMap = apps.associateWith {
    StoredAppGrant(Platform.ANDROID, it, AppGrantStatus.ALLOWED, AppGrantSource.EXPLICIT_USER_ACTION, NOW_ISO)
}

fun app(pkg: String?, active: Boolean = true, focused: Boolean = active, pip: Boolean = false) =
    WindowSample(WindowType.APPLICATION, active, focused, pip, pkg, systemBar = false)

fun window(type: WindowType, systemBar: Boolean = false, active: Boolean = false) =
    WindowSample(type, active, focused = active, pictureInPicture = false, packageName = null, systemBar = systemBar)
