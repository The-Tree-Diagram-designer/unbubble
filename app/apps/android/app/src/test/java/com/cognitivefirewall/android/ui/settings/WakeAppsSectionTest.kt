package com.cognitivefirewall.android.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wake apps are typed as package names: release builds show the section only to manage entries already stored. */
class WakeAppsSectionTest {
    @Test
    fun debugBuildsAlwaysShowTheSection() {
        assertTrue(wakeAppsSectionShown(debugBuild = true, stored = emptySet()))
        assertTrue(wakeAppsSectionShown(debugBuild = true, stored = setOf("com.example.news")))
    }

    @Test
    fun releaseBuildsHideItWhenNothingIsStored() {
        assertFalse(wakeAppsSectionShown(debugBuild = false, stored = emptySet()))
    }

    @Test
    fun releaseBuildsStillListStoredWakeApps() {
        assertTrue(wakeAppsSectionShown(debugBuild = false, stored = setOf("com.example.news")))
    }
}
