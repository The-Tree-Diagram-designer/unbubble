package com.cognitivefirewall.android.debug.setup

import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.reduceProtection
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.applyGrantAction

/** A fresh test fixture, using the same disclosure version and reducer as onboarding. No OS grant is synthesized. */
internal object SubtitleTestSettings {
    const val TESTBED = "com.cognitivefirewall.testbed"
    const val SOURCE = "test_setup"

    fun grants(now: String, config: SelectiveAppsConfig, app: String = TESTBED): GrantMap {
        val result = applyGrantAction(emptyMap(), GrantActionRequest(
            app, GrantAction.ALLOW, AppGrantSource.ONBOARDING,
        ), now, config)
        check(result is GrantActionResult.Ok)
        return result.grants
    }

    fun protection(): PersistedProtection {
        var snapshot = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
        for (event in listOf(
            ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION),
            ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION),
            ProtectionEvent.AutoScanSet(true),
        )) {
            val transition = reduceProtection(snapshot, event)
            check(transition.rejected == null)
            snapshot = transition.snapshot
        }
        return PersistedProtection.of(snapshot)
    }
}
