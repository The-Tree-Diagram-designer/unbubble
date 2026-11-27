package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.BuildConfig

/**
 * Which edition this APK is, fixed at build time by `-Papp.edition=full|lite`
 * (BuildConfig.EDITION; app/build.gradle.kts):
 * - [FULL]: layer 1 + layer 2; phones that cannot hold both run layer 1 only (LayerPolicy).
 * - [LITE]: layer 1 only, on every phone, by design. Layer 2 is not in the APK, the runtime's layer status says
 *   LITE_EDITION (never a problem or a memory message) and Settings › About names the edition.
 */
enum class AppEdition(val key: String) {
    FULL("full"),
    LITE("lite"),
    ;

    /** True when this edition never runs layer 2. */
    val layer1Only: Boolean get() = this == LITE

    companion object {
        /** The edition of a key; null for anything else (the build accepts only full / lite). */
        fun of(key: String): AppEdition? = entries.firstOrNull { it.key == key }

        /** This APK's edition. An unknown key cannot be built; should one appear anyway, it is FULL (the default build). */
        val current: AppEdition by lazy { of(BuildConfig.EDITION) ?: FULL }
    }
}
