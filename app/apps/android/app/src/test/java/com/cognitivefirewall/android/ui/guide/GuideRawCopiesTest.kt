package com.cognitivefirewall.android.ui.guide

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The guide in the app is the approved text, byte for byte: res/raw/how_it_works.md (English) and
 * res/raw-zh-rCN/how_it_works.md (Chinese). When the guide changes, update these hashes.
 */
class GuideRawCopiesTest {
    private val res = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res")).first { it.isDirectory }

    private fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun theEnglishCopyIsTheApprovedText() {
        assertEquals(EN_SHA256, sha256(File(res, "raw/how_it_works.md")))
    }

    @Test fun theChineseCopyIsTheApprovedText() {
        assertEquals(ZH_SHA256, sha256(File(res, "raw-zh-rCN/how_it_works.md")))
    }

    companion object {
        /** res/raw/how_it_works.md. */
        const val EN_SHA256 = "4e2c241c2404b0a1270972535b3362acd4fbada1d7d9ac81746d70ad7942b7eb"

        /** res/raw-zh-rCN/how_it_works.md. */
        const val ZH_SHA256 = "5b8dd261fe58d2fac8c8a263911201cfbb7e4411b3bbb0b40549ca7339445f4d"
    }
}
