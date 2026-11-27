package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.gating.FictionBlocklist

/**
 * The URL layer of the novel block: when a browser's address bar can be read through accessibility, a page
 * whose host is a fiction site (core/gating FictionBlocklist.siteMatch: listed domains, mirror keywords such as biquge) is
 * not analysed at all. The address bar is found by its view id (FictionBlocklist.addressBarIdSuffixes: Chrome's ":id/url_bar"
 * and the other browsers' ids, most still to be checked on a device). The host is used on the device only for this match:
 * never stored, logged or sent. Pure (no Android types): the caller passes (view id, text) of the nodes it already fetched.
 * Device behaviour is UNVERIFIED.
 */
object BrowserAddress {
    /** The host shown in an address bar among [nodes] ((viewIdResourceName, text) pairs), or null. */
    fun hostOf(nodes: Sequence<Pair<String?, CharSequence?>>, list: FictionBlocklist = FictionBlocklist.bundled): String? =
        nodes.firstNotNullOfOrNull { (id, text) ->
            if (id == null || text.isNullOrBlank() || list.addressBarIdSuffixes.none { id.endsWith(it) }) null
            else FictionBlocklist.hostOf(text.toString())
        }

    /** Whether the page in front is a fiction site (by its address bar). */
    fun isFictionSite(nodes: Sequence<Pair<String?, CharSequence?>>, list: FictionBlocklist = FictionBlocklist.bundled): Boolean =
        hostOf(nodes, list)?.let { list.siteMatch(it) } != null
}
