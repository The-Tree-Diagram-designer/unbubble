package com.cognitivefirewall.android.platform.locale

import android.annotation.SuppressLint
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.cognitivefirewall.android.core.contracts.UiLocale
import java.util.Locale

/**
 * Android 13+ keeps a per-app language ("App languages", [LocaleManager]) and
 * applies it to our process when it starts an Activity. A process that Android starts for the accessibility service, a
 * notification action or alarm receiver, the Quick Settings tile or the foreground service keeps the PHONE's language
 * in its configuration (`dumpsys activity processes`: `[en_US]` with the app set to zh-CN) until an Activity runs, so a
 * nudge, its lock-screen form or a "Tap to resume" notification posted from it would come out in the phone's language
 * while the app's own screens are zh-CN.
 *
 * The fix: text shown outside an Activity (the notifications and their channels, the overlay chip, the tile label, the
 * scan coordinator's locale fixed at process start) reads the stored per-app language and, when the process's resources
 * do not follow it, comes from resources in that language first (then the phone's languages, the order Android itself
 * uses). With no per-app language ("System default"), or on Android 12 and lower (no per-app language
 * there), nothing changes.
 */
object AppLanguagePolicy {
    /**
     * Pure (JVM-tested): the language tags the resources must use, or null when nothing needs changing. [app] = the stored
     * per-app language tags in order (empty = follow the phone); [current] = the tags of the process's resources now;
     * [system] = the phone's tags. Null when no per-app language is set or [current] already starts with it.
     */
    fun overrideTags(app: List<String>, current: List<String>, system: List<String>): List<String>? {
        val wanted = clean(app)
        if (wanted.isEmpty()) return null
        if (clean(current).firstOrNull() == wanted.first()) return null
        return (wanted + clean(system)).distinct()
    }

    /**
     * Pure (JVM-tested): whether [AppLanguageContext.refresh] keeps the resources it built last time. Only while an
     * override is still needed ([tags] non-null), for the same language ([previousTags] == [tags]) and the same process
     * configuration ([sameBaseConfig]: font scale, dark theme, ... unchanged). A language change, a configuration change
     * and a first override rebuild them; "System default" or a process that follows the app language by itself ([tags]
     * null) drops the override and uses the process's own resources.
     */
    fun reuse(previousTags: List<String>?, tags: List<String>?, sameBaseConfig: Boolean): Boolean =
        tags != null && previousTags == tags && sameBaseConfig

    /** Well-formed BCP 47 tags in order, without blanks, "und" or repeats. */
    fun clean(tags: List<String>): List<String> =
        tags.map { Locale.forLanguageTag(it.trim()).toLanguageTag() }.filter { it.isNotEmpty() && it != "und" }.distinct()
}

/** The stored per-app language tags, in order; empty with none set, when unreadable, or on Android 12 and lower. */
fun appLanguageTags(context: Context): List<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
    return try {
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return emptyList()
        tagsOf(locales)
    } catch (_: RuntimeException) {
        emptyList()
    }
}

/**
 * The first language of the app's texts (the per-app language when one is set): the scan coordinator's locale at process
 * start, whichever component started the process.
 */
fun appLanguageLocale(context: Context): Locale = AppLanguageContext(context).locale

/**
 * A context whose resources follow the app's language ([AppLanguagePolicy]); everything else (system services, package
 * name, PendingIntents) is the base context's. [refresh] reads the stored per-app language again (one call to the
 * system) and is called before each notification is built, so a language changed while the process lives is followed;
 * between calls the last state is kept. While the process's own resources already follow the app language (after an
 * Activity ran, or with no per-app language), they are used as they are. Thread-safe.
 */
class AppLanguageContext(base: Context) : ContextWrapper(base) {
    private class State(val tags: List<String>?, val baseConfig: Configuration, val resources: Resources)

    @Volatile
    private var state: State = resolve(null)

    fun refresh(): AppLanguageContext {
        state = resolve(state)
        return this
    }

    /**
     * Refreshes, then returns a context whose resources are the ones in use NOW and stay so: a notification is
     * built from one snapshot, so a refresh on another thread (a language change landing in the middle of a build) cannot
     * give one notification two languages. With no override ([State.tags] null) the state holds the process's own live
     * Resources, which a configuration change updates in place on the main thread; the snapshot then gets a frozen copy
     * of that configuration. Everything else is the base context's.
     */
    fun snapshot(): Context {
        val s = resolve(state)
        state = s
        val frozen = if (s.tags == null) frozenResources(s.baseConfig) else s.resources
        return object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = frozen
        }
    }

    /** Resources of the base context fixed at a copy of [config]: a later configuration change does not reach them. */
    private fun frozenResources(config: Configuration): Resources = baseContext.createConfigurationContext(Configuration(config)).resources

    override fun getResources(): Resources = state.resources

    /** The language the texts are in now (the first locale of the resources in use). */
    val locale: Locale get() = state.resources.configuration.locales[0]

    private fun resolve(previous: State?): State {
        val base = baseContext
        val baseConfig = base.resources.configuration
        val tags = AppLanguagePolicy.overrideTags(appLanguageTags(base), tagsOf(baseConfig.locales), tagsOf(Resources.getSystem().configuration.locales))
        // Rebuilt only when the language or the process configuration (font scale, dark theme, ...) changed.
        if (previous != null && AppLanguagePolicy.reuse(previous.tags, tags, previous.baseConfig == baseConfig)) return previous
        if (tags == null) return State(null, baseConfig, base.resources)
        return State(tags, Configuration(baseConfig), localizedResources(base, tags))
    }
}

/**
 * Resources of [base] in [locale] (the language of a text that was rendered in that locale elsewhere, e.g. the overlay
 * chip's app name next to the scan coordinator's label): one language per chip whatever the process's
 * configuration or the stored per-app language does later.
 */
fun resourcesIn(base: Context, locale: UiLocale): Resources = localizedResources(base, listOf(languageTagOf(locale)))

/** The resource language of [locale] (values-zh-rCN, values). */
fun languageTagOf(locale: UiLocale): String = when (locale) {
    UiLocale.ZH_CN -> "zh-CN"
    UiLocale.EN_US -> "en-US"
}

/**
 * Resources of [base] with [tags] as the locale list. AppBundleLocaleChanges: the language applied is the per-app language
 * the user chose in Android's own settings, never one picked inside the app, and the app ships as one APK (no language
 * splits). Before an App Bundle release, the language split setting must be checked so that this language's resources
 * are installed.
 */
@SuppressLint("AppBundleLocaleChanges")
private fun localizedResources(base: Context, tags: List<String>): Resources {
    val config = Configuration(base.resources.configuration)
    config.setLocales(LocaleList.forLanguageTags(tags.joinToString(",")))
    return base.createConfigurationContext(config).resources
}

private fun tagsOf(locales: LocaleList): List<String> = locales.toLanguageTags().split(',').filter { it.isNotBlank() }
