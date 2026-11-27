package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureFeaturesPort
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.app.ProtectionStore
import com.cognitivefirewall.android.core.contracts.DEFAULT_ALERT_THRESHOLD
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.ui.model.SetupProgressPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** A stored setup step is an upper-case enum name only (never content). */
private val SETUP_STEP_NAME = Regex("[A-Z_]{1,32}")

/**
 * Pure codec for the persisted protection fields (PERSIST_SETTINGS). Never the
 * session, epoch or capability: a process start can therefore never resurrect a capture session.
 */
object PersistedProtectionCodec {
    data class Raw(
        val mode: String?,
        val disclosureAcceptedVersion: String?,
        val selectiveApps: Boolean?,
        val autoScan: Boolean?,
        val automaticAlerts: Boolean?,
        val alertThreshold: Int?,
        val alwaysOn: Boolean? = null,
        val lastUserAction: String? = null,
    )

    /**
     * null = first run. Unknown/corrupted values fall back to the most private defaults: always-on off when
     * absent (an older store), and an unreadable last user action counts as a user Stop (no auto-start).
     */
    fun decode(raw: Raw): PersistedProtection? {
        val modeName = raw.mode ?: return null
        val mode = PrivacyMode.entries.firstOrNull { it.wireName() == modeName } ?: PrivacyMode.UNSELECTED
        val threshold = raw.alertThreshold?.takeIf { it in 0..100 } ?: DEFAULT_ALERT_THRESHOLD
        return PersistedProtection(
            mode = mode,
            disclosureAcceptedVersion = raw.disclosureAcceptedVersion?.takeIf { it.isNotEmpty() },
            selectiveApps = raw.selectiveApps == true,
            settings = ProtectionSettings(
                autoScan = raw.autoScan ?: true,
                automaticAlerts = raw.automaticAlerts ?: true,
                alertThreshold = threshold,
                alwaysOn = raw.alwaysOn == true,
            ),
            lastUserAction = raw.lastUserAction?.let { name ->
                UserProtectionAction.entries.firstOrNull { it.wireName() == name } ?: UserProtectionAction.STOP
            },
        )
    }

    fun encode(value: PersistedProtection): Raw = Raw(
        mode = value.mode.wireName(),
        disclosureAcceptedVersion = value.disclosureAcceptedVersion,
        selectiveApps = value.selectiveApps,
        autoScan = value.settings.autoScan,
        automaticAlerts = value.settings.automaticAlerts,
        alertThreshold = value.settings.alertThreshold,
        alwaysOn = value.settings.alwaysOn,
        lastUserAction = value.lastUserAction?.wireName(),
    )
}

/** Pure codec for [CaptureFeatures]; unknown/missing values fall back to the defaults (video text OFF). */
object CaptureFeaturesCodec {
    fun decode(method: String?, windowScreenshots: Boolean?, videoSubtitles: Boolean? = null, videoConsentVersion: Int? = null): CaptureFeatures = CaptureFeatures(
        method = CaptureMethod.fromWire(method),
        windowScreenshots = windowScreenshots ?: true,
        videoSubtitles = videoSubtitles == true && videoConsentVersion == com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION,
        videoConsentVersion = videoConsentVersion ?: 0,
    )
}

/**
 * Pure codec for [NudgePreferences] (delivery choices, topics). Missing keys take the contract defaults
 * (instant nudges and digest on, overlay labels OFF, every topic on, opinion labels on); an out-of-range threshold
 * falls back to the default.
 *
 * Enabled topics are stored as ONE string of topic codes joined by "," ("" = no topic on, only scam warnings), so an
 * empty choice and a missing key (older store → every topic) stay distinct. On read, unknown codes (a newer
 * version, a corrupted value) are ignored, duplicates collapse and the order is normalized to TOPIC_DISPLAY_ORDER:
 * a stored value can never enable a topic it does not name. Local only (app-private DataStore, no backup).
 */
object NudgePreferencesCodec {
    private const val TOPIC_SEPARATOR = ","

    fun decode(
        instant: Boolean?,
        digest: Boolean?,
        overlay: Boolean?,
        threshold: Int?,
        enabledTopics: String? = null,
        opinionLabels: Boolean? = null,
    ): NudgePreferences = NudgePreferences(
        instantNudges = instant ?: DEFAULT_NUDGE_PREFERENCES.instantNudges,
        readingDigest = digest ?: DEFAULT_NUDGE_PREFERENCES.readingDigest,
        overlayLabels = overlay == true,
        nudgeThreshold = threshold?.takeIf { it in 0..100 } ?: DEFAULT_NUDGE_PREFERENCES.nudgeThreshold,
        enabledTopics = decodeTopics(enabledTopics),
        opinionLabels = opinionLabels ?: DEFAULT_NUDGE_PREFERENCES.opinionLabels,
    )

    /** null (key absent) → every topic; otherwise the known codes it names, in display order. */
    fun decodeTopics(stored: String?): List<Topic> {
        if (stored == null) return DEFAULT_NUDGE_PREFERENCES.enabledTopics
        val named = stored.split(TOPIC_SEPARATOR).map { it.trim() }.toSet()
        return TOPIC_DISPLAY_ORDER.filter { it.wireName() in named }
    }

    /** Topic codes in display order (unique), joined by ","; "" when none is on. */
    fun encodeTopics(topics: List<Topic>): String = TOPIC_DISPLAY_ORDER.filter { it in topics }.joinToString(TOPIC_SEPARATOR) { it.wireName() }
}

/** UI / pipeline seam for the nudge delivery choices. */
interface NudgePreferencesPort {
    val nudgePreferences: StateFlow<NudgePreferences>

    suspend fun setNudgePreferences(value: NudgePreferences)
}

/**
 * The device-only "Pop-up nudges" choice (default ON). On: instant nudges pop up (heads-up, no sound or
 * vibration); off: they are delivered quietly. Not part of the shared NudgePreferences contract: it only picks the
 * Android notification channel ([com.cognitivefirewall.android.platform.notifications.NudgeChannels]), never what is
 * analyzed or whether a nudge is shown. Local only (app-private DataStore, never uploaded).
 */
interface NudgeDeliveryPort {
    val popUpNudges: StateFlow<Boolean>

    suspend fun setPopUpNudges(enabled: Boolean)
}

/** Pure codec for "Pop-up nudges": a missing or unreadable value is the default (ON). */
object NudgeDeliveryCodec {
    const val DEFAULT_POP_UP_NUDGES = true

    /**
     * The stored choice wins; without one the default (ON) applies, except while a quiet seed from a blocked old channel
     * could not be stored yet ([pendingQuiet], in memory only until the migration is retried at the next start).
     */
    fun decodePopUp(stored: Boolean?, pendingQuiet: Boolean = false): Boolean =
        stored ?: if (pendingQuiet) false else DEFAULT_POP_UP_NUDGES

    /**
     * The one-time upgrade migration, applied in ONE DataStore edit together with its marker (so a failed or
     * interrupted write leaves neither, and the next start decides again from the unchanged old channel). Returns the
     * value to store for "Pop-up nudges", or null to store nothing:
     * - false only when the migration never ran ([migrated] not true), the user never chose ([stored] null) and the old,
     *   now quiet, channel was blocked in system settings ([quietBlocked]): nothing may start popping up for a user who
     *   had turned nudge notifications off;
     * - null otherwise: a fresh install or an ordinary upgrade gets the default (pop-up), and a stored choice is kept.
     */
    fun migrationWrite(migrated: Boolean?, stored: Boolean?, quietBlocked: Boolean): Boolean? =
        if (migrated != true && stored == null && quietBlocked) false else null
}

/**
 * DataStore-backed [ProtectionStore] plus small app preferences (wake apps, capture features, last launched version,
 * the pending first-run setup step). [scope] runs the asynchronous setup-step writes (null: kept in memory only).
 */
class ProtectionSettingsStore(
    private val context: Context,
    private val scope: CoroutineScope? = null,
) : ProtectionStore, CaptureFeaturesPort, NudgePreferencesPort, NudgeDeliveryPort, SetupProgressPort {
    private object Keys {
        val MODE = stringPreferencesKey("mode")
        val DISCLOSURE = stringPreferencesKey("disclosure_accepted_version")
        val SELECTIVE = booleanPreferencesKey("selective_apps")
        val AUTO_SCAN = booleanPreferencesKey("auto_scan")
        val ALERTS = booleanPreferencesKey("automatic_alerts")
        val THRESHOLD = intPreferencesKey("alert_threshold")
        val ALWAYS_ON = booleanPreferencesKey("always_on")
        val LAST_USER_ACTION = stringPreferencesKey("last_user_action")
        val WAKE_APPS = stringSetPreferencesKey("wake_apps")
        val LAST_VERSION_CODE = intPreferencesKey("last_version_code")
        val CAPTURE_METHOD = stringPreferencesKey("capture_method")
        val WINDOW_SCREENSHOTS = booleanPreferencesKey("window_screenshots")
        val VIDEO_SUBTITLES = booleanPreferencesKey("video_subtitles")
        val VIDEO_CONSENT = intPreferencesKey("video_subtitle_consent")
        /** Written by earlier builds only; removed at the next save. */
        val LIVE_CAPTIONS = booleanPreferencesKey("live_captions_experiment")
        val INSTANT_NUDGES = booleanPreferencesKey("instant_nudges")
        val READING_DIGEST = booleanPreferencesKey("reading_digest")
        val OVERLAY_LABELS = booleanPreferencesKey("overlay_labels")
        val NUDGE_THRESHOLD = intPreferencesKey("nudge_threshold")
        val ENABLED_TOPICS = stringPreferencesKey("enabled_topics")
        val OPINION_LABELS = booleanPreferencesKey("opinion_labels")
        val POP_UP_NUDGES = booleanPreferencesKey("pop_up_nudges")
        val NUDGE_DELIVERY_MIGRATED = booleanPreferencesKey("nudge_delivery_a15_migrated")
        val SETUP_STEP = stringPreferencesKey("setup_step")
    }

    private val _setupStep = MutableStateFlow<String?>(null)
    private val setupWrites = MutableStateFlow<Pair<Long, String?>?>(null)
    private var setupWriteSeq = 0L

    /** The pending first-run setup step (a step NAME only). Loaded with [load], before the controller boots. */
    override val setupStep: StateFlow<String?> = _setupStep.asStateFlow()

    override fun setSetupStep(step: String?) {
        val value = step?.takeIf { SETUP_STEP_NAME.matches(it) }
        _setupStep.value = value
        synchronized(this) { setupWrites.value = ++setupWriteSeq to value }
    }

    init {
        scope?.launch {
            setupWrites.filterNotNull().collect { (_, step) ->
                try {
                    context.protectionPrefs.edit { if (step == null) it.remove(Keys.SETUP_STEP) else it[Keys.SETUP_STEP] = step }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Not persisted: the in-memory step stays authoritative for this process.
                }
            }
        }
    }

    private val _nudgePreferences = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES)

    /** The user's nudge delivery choices (contract defaults until [load] ran). Never uploaded. */
    override val nudgePreferences: StateFlow<NudgePreferences> = _nudgePreferences.asStateFlow()

    override suspend fun setNudgePreferences(value: NudgePreferences) {
        // There is no topic choice in the app: every topic is always on, whatever a caller passes.
        val p = value.copy(enabledTopics = DEFAULT_NUDGE_PREFERENCES.enabledTopics)
        if (p.validate().isNotEmpty()) return
        context.protectionPrefs.edit {
            it[Keys.INSTANT_NUDGES] = p.instantNudges
            it[Keys.READING_DIGEST] = p.readingDigest
            it[Keys.OVERLAY_LABELS] = p.overlayLabels
            it[Keys.NUDGE_THRESHOLD] = p.nudgeThreshold
            it[Keys.ENABLED_TOPICS] = NudgePreferencesCodec.encodeTopics(p.enabledTopics)
            it[Keys.OPINION_LABELS] = p.opinionLabels
        }
        _nudgePreferences.value = p
    }

    private val _popUpNudges = MutableStateFlow(NudgeDeliveryCodec.DEFAULT_POP_UP_NUDGES)

    /** "Pop-up nudges" (default ON until [load] ran). Read by the nudge sink at post time. Never uploaded. */
    override val popUpNudges: StateFlow<Boolean> = _popUpNudges.asStateFlow()

    override suspend fun setPopUpNudges(enabled: Boolean) {
        context.protectionPrefs.edit { it[Keys.POP_UP_NUDGES] = enabled }
        _popUpNudges.value = enabled
    }

    /** A quiet seed that could not be stored this start ([migrateNudgeDelivery]); memory only, retried next start. */
    @Volatile
    private var pendingQuietSeed = false

    /**
     * The upgrade migration ([NudgeDeliveryCodec.migrationWrite]), run at every process start before boot: the seed
     * and the "migrated" marker are written in ONE edit, so it is decided exactly once and a failed write is retried
     * at the next start (the old channel's importance is unchanged until the user touches it). [quietBlocked]: the old,
     * now quiet, nudge channel was blocked in system settings, read before the channels were (re)created. When the
     * write fails, a blocked old channel still keeps quiet delivery in memory for this process, so nothing pops up.
     * Never throws (except cancellation).
     */
    suspend fun migrateNudgeDelivery(quietBlocked: Boolean) {
        var stored: Boolean? = null
        try {
            context.protectionPrefs.edit {
                NudgeDeliveryCodec.migrationWrite(it[Keys.NUDGE_DELIVERY_MIGRATED], it[Keys.POP_UP_NUDGES], quietBlocked)
                    ?.let { seed -> it[Keys.POP_UP_NUDGES] = seed }
                it[Keys.NUDGE_DELIVERY_MIGRATED] = true
                stored = it[Keys.POP_UP_NUDGES]
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            pendingQuietSeed = quietBlocked
            if (quietBlocked) _popUpNudges.value = false
            return
        }
        pendingQuietSeed = false
        _popUpNudges.value = NudgeDeliveryCodec.decodePopUp(stored)
    }

    private val _captureFeatures = MutableStateFlow(CaptureFeatures())

    /** Capture method / window screenshots / video text. Defaults until [load] ran. */
    override val features: StateFlow<CaptureFeatures> = _captureFeatures.asStateFlow()

    override suspend fun set(features: CaptureFeatures) {
        context.protectionPrefs.edit {
            it[Keys.CAPTURE_METHOD] = features.method.wire
            it[Keys.WINDOW_SCREENSHOTS] = features.windowScreenshots
            it.remove(Keys.LIVE_CAPTIONS)
            it[Keys.VIDEO_SUBTITLES] = features.videoSubtitles
            it[Keys.VIDEO_CONSENT] = features.videoConsentVersion
        }
        _captureFeatures.value = features
    }

    private val _wakeApps = MutableStateFlow<Set<String>>(emptySet())

    /** Packages the user marked as wake apps (foreground → WAKE_TRIGGER prepare). Metadata only. */
    val wakeApps: StateFlow<Set<String>> = _wakeApps.asStateFlow()

    override suspend fun load(): PersistedProtection? {
        val p = context.protectionPrefs.current()
        _wakeApps.value = p[Keys.WAKE_APPS].orEmpty().filter(::isWellFormedPackageName).toSet()
        _captureFeatures.value = CaptureFeaturesCodec.decode(p[Keys.CAPTURE_METHOD], p[Keys.WINDOW_SCREENSHOTS], p[Keys.VIDEO_SUBTITLES], p[Keys.VIDEO_CONSENT])
        _popUpNudges.value = NudgeDeliveryCodec.decodePopUp(p[Keys.POP_UP_NUDGES], pendingQuiet = pendingQuietSeed)
        _nudgePreferences.value = NudgePreferencesCodec.decode(
            p[Keys.INSTANT_NUDGES],
            p[Keys.READING_DIGEST],
            p[Keys.OVERLAY_LABELS],
            p[Keys.NUDGE_THRESHOLD],
            // Every topic is on: a topic choice stored by an earlier build is ignored.
            null,
            p[Keys.OPINION_LABELS],
        )
        if (setupWriteSeq == 0L) _setupStep.value = p[Keys.SETUP_STEP]?.takeIf { SETUP_STEP_NAME.matches(it) }
        return PersistedProtectionCodec.decode(
            PersistedProtectionCodec.Raw(
                mode = p[Keys.MODE],
                disclosureAcceptedVersion = p[Keys.DISCLOSURE],
                selectiveApps = p[Keys.SELECTIVE],
                autoScan = p[Keys.AUTO_SCAN],
                automaticAlerts = p[Keys.ALERTS],
                alertThreshold = p[Keys.THRESHOLD],
                alwaysOn = p[Keys.ALWAYS_ON],
                lastUserAction = p[Keys.LAST_USER_ACTION],
            ),
        )
    }

    override suspend fun save(value: PersistedProtection) {
        val raw = PersistedProtectionCodec.encode(value)
        context.protectionPrefs.edit { p ->
            p[Keys.MODE] = raw.mode ?: PrivacyMode.UNSELECTED.wireName()
            val disclosure = raw.disclosureAcceptedVersion
            if (disclosure == null) p.remove(Keys.DISCLOSURE) else p[Keys.DISCLOSURE] = disclosure
            p[Keys.SELECTIVE] = raw.selectiveApps == true
            p[Keys.AUTO_SCAN] = raw.autoScan != false
            p[Keys.ALERTS] = raw.automaticAlerts != false
            p[Keys.THRESHOLD] = raw.alertThreshold ?: DEFAULT_ALERT_THRESHOLD
            p[Keys.ALWAYS_ON] = raw.alwaysOn == true
            val last = raw.lastUserAction
            if (last == null) p.remove(Keys.LAST_USER_ACTION) else p[Keys.LAST_USER_ACTION] = last
        }
    }

    /** Returns false (and stores nothing) for a malformed package name. */
    suspend fun setWakeApp(packageName: String, enabled: Boolean): Boolean {
        if (!isWellFormedPackageName(packageName)) return false
        val next = if (enabled) _wakeApps.value + packageName else _wakeApps.value - packageName
        context.protectionPrefs.edit { it[Keys.WAKE_APPS] = next }
        _wakeApps.value = next
        return true
    }

    /** Stores the current version code and returns the previous one (null on first run). */
    suspend fun swapLastVersionCode(current: Int): Int? {
        val previous = context.protectionPrefs.current()[Keys.LAST_VERSION_CODE]
        if (previous != current) context.protectionPrefs.edit { it[Keys.LAST_VERSION_CODE] = current }
        return previous
    }
}
