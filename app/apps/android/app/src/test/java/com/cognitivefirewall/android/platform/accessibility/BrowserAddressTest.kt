package com.cognitivefirewall.android.platform.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The novel block's URL layer: the address bar is found by view id; only its host is matched. */
class BrowserAddressTest {
    private fun nodes(vararg p: Pair<String?, String?>) = p.asSequence().map { it.first to it.second as CharSequence? }

    @Test fun aFictionSiteInChromesAddressBar() {
        val page = nodes("com.android.chrome:id/toolbar" to null, "com.android.chrome:id/url_bar" to "jjwxc.net/onebook.php?novelid=1", null to "正文")
        assertEquals("jjwxc.net", BrowserAddress.hostOf(page)); assertTrue(BrowserAddress.isFictionSite(page))
        assertTrue(BrowserAddress.isFictionSite(nodes("org.mozilla.firefox:id/mozac_browser_toolbar_url_view" to "https://www.wattpad.com/story/1")))
    }

    @Test fun otherPagesSearchesAndNoAddressBar() {
        assertFalse(BrowserAddress.isFictionSite(nodes("com.android.chrome:id/url_bar" to "news.example.com/a")))
        assertFalse("a search being typed", BrowserAddress.isFictionSite(nodes("com.android.chrome:id/url_bar" to "jjwxc novel review")))
        assertNull("the page text never counts as an address", BrowserAddress.hostOf(nodes(null to "qidian.com", "com.example:id/title" to "qidian.com")))
    }
}
