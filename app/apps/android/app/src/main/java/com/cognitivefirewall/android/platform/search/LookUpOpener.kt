package com.cognitivefirewall.android.platform.search

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import com.cognitivefirewall.android.ui.reminder.SearchEngine
import com.cognitivefirewall.android.ui.reminder.SearchUrls

/*
 * "Look it up": the search opens in a Custom Tab, drawn on top of this app by the USER'S OWN browser, which makes
 * the request; closing it returns to the detail page. This app still has no network permission and never
 * starts, binds or warms up the browser before the tap, and never prefetches (no warm-up call, no early page load,
 * no service binding; LookUpPolicyTest). Finding a Custom Tabs browser only asks the package manager (the manifest's one
 * <queries> entry for the Custom Tabs service). Without such a browser it hands the terms to the phone's default web
 * search, and failing that to any browser. Ephemeral (incognito-like) tabs only when the user turned it on AND the browser
 * says it supports them.
 */
class LookUpOpener(context: Context) {
    private val app = context.applicationContext

    enum class Outcome { CUSTOM_TAB, WEB_SEARCH, BROWSER, NOTHING }

    /** The browser that will draw the tab: the default browser if it supports Custom Tabs, else the first one that does. */
    fun customTabsPackage(): String? = try {
        val services = app.packageManager.queryIntentServices(Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION), 0)
            .mapNotNull { it.serviceInfo?.packageName }.distinct()
        if (services.isEmpty()) null else CustomTabsClient.getPackageName(app, services)
    } catch (_: RuntimeException) {
        null
    }

    /** Show the ephemeral option only when the browser supports it. */
    fun ephemeralSupported(): Boolean = customTabsPackage()?.let { pkg ->
        try {
            CustomTabsClient.isEphemeralBrowsingSupported(app, pkg)
        } catch (_: RuntimeException) {
            false
        }
    } ?: false

    /** Opens [terms] on [engine]. [activity] is the visible Activity whose tap this is (the tab stacks on it). */
    fun open(activity: Context, engine: SearchEngine, terms: String, ephemeral: Boolean): Outcome {
        val url = Uri.parse(SearchUrls.url(engine, terms))
        val pkg = customTabsPackage()
        if (pkg != null) {
            try {
                val builder = CustomTabsIntent.Builder()
                if (ephemeral && CustomTabsClient.isEphemeralBrowsingSupported(app, pkg)) builder.setEphemeralBrowsingEnabled(true)
                val tab = builder.build()
                tab.intent.setPackage(pkg)
                tab.launchUrl(activity, url)
                return Outcome.CUSTOM_TAB
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        if (start(activity, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, terms))) return Outcome.WEB_SEARCH
        if (start(activity, Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))) return Outcome.BROWSER
        return Outcome.NOTHING
    }

    private fun start(activity: Context, intent: Intent): Boolean = try {
        activity.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        // e.g. a browser's WEB_SEARCH activity that is not exported.
        false
    }
}
