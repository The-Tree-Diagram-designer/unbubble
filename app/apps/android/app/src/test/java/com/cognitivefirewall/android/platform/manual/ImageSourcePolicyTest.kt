package com.cognitivefirewall.android.platform.manual

import com.cognitivefirewall.android.ui.model.ImageFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Review fix (confused deputy): the share target is exported, so another app could share a content Uri
 * served by one of OUR providers (readable by us, not by the sender) and have us OCR and later send it.
 */
class ImageSourcePolicyTest {
    private val own = "app.unbubble" // context.packageName = the installed id

    @Test
    fun onlyContentUrisOfOtherProvidersAreOpened() {
        assertNull(ImageSourcePolicy.refusal("content", "com.android.providers.media.module", own))
        // Source package not resolvable (no package visibility): it is certainly not one of ours.
        assertNull(ImageSourcePolicy.refusal("content", null, own))
        assertEquals(ImageFailure.UNSUPPORTED_SOURCE, ImageSourcePolicy.refusal("content", own, own))
        assertEquals(ImageFailure.UNSUPPORTED_SOURCE, ImageSourcePolicy.refusal("file", null, own))
        assertEquals(ImageFailure.UNSUPPORTED_SOURCE, ImageSourcePolicy.refusal("http", null, own))
        assertEquals(ImageFailure.UNSUPPORTED_SOURCE, ImageSourcePolicy.refusal(null, null, own))
    }
}
