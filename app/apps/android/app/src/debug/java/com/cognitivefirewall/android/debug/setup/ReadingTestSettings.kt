package com.cognitivefirewall.android.debug.setup

import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig

/** Same consent/automatic/testbed-only fixture as the subtitle check (no relay). */
internal object ReadingTestSettings {
    fun protection() = SubtitleTestSettings.protection()
    fun grants(now: String, config: SelectiveAppsConfig, app: String = SubtitleTestSettings.TESTBED) = SubtitleTestSettings.grants(now, config, app)
}
