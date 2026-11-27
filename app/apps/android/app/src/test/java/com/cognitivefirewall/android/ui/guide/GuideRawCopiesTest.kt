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
        const val EN_SHA256 = "c9d35ce9bbe6d2ad623d7be23b0bdbc2a33fd6368629e5b0d32d0aa12b482e92"

        /** res/raw-zh-rCN/how_it_works.md. */
        const val ZH_SHA256 = "20af2f41efdfaaef045f41964a3bff58d225aab3ef2cae0e863690eec874578d"
    }
}
