package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cognitivefirewall.android.ui.reminder.DeliveryMode
import com.cognitivefirewall.android.ui.reminder.ReminderSettings
import com.cognitivefirewall.android.ui.reminder.SearchEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * Device-only reminder settings: the pop-up mode, per-item notifications for to-check items (default off), the
 * daily-digest notification (off by default), the "Look it up" search engine and ephemeral option. (There are no
 * comparison switches: there is no self-question, and the notification shows the sentence when unlocked.)
 * Its own app-private DataStore file (no backup, no device transfer; ManifestPolicyTest). Never uploaded.
 */

private val Context.reminderSettingsPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_reminder_settings")

/** Pure codec: a missing or unknown stored value is the default ([ReminderSettings] defaults = the candidate's recommendation). */
object ReminderSettingsCodec {
    fun decode(
        mode: String?,
        lookUpPerItem: Boolean?,
        payCheckPerItem: Boolean?,
        digestNotification: Boolean?,
        engine: String?,
        ephemeral: Boolean?,
    ): ReminderSettings {
        val d = ReminderSettings()
        return ReminderSettings(
            deliveryMode = DeliveryMode.entries.firstOrNull { it.name == mode } ?: d.deliveryMode,
            lookUpPerItem = lookUpPerItem ?: d.lookUpPerItem,
            payCheckPerItem = payCheckPerItem ?: d.payCheckPerItem,
            digestNotification = digestNotification ?: d.digestNotification,
            searchEngine = SearchEngine.entries.firstOrNull { it.name == engine },
            ephemeralSearch = ephemeral ?: d.ephemeralSearch,
        )
    }
}

interface ReminderSettingsPort {
    val settings: StateFlow<ReminderSettings>

    suspend fun update(transform: (ReminderSettings) -> ReminderSettings)
}

class ReminderSettingsStore(private val context: Context) : ReminderSettingsPort {
    private object Keys {
        val MODE = stringPreferencesKey("delivery_mode")
        val LOOK_UP_PER_ITEM = booleanPreferencesKey("look_up_per_item")
        val PAY_CHECK_PER_ITEM = booleanPreferencesKey("pay_check_per_item")
        val DIGEST_NOTIFICATION = booleanPreferencesKey("digest_notification")
        val ENGINE = stringPreferencesKey("search_engine")
        val EPHEMERAL = booleanPreferencesKey("ephemeral_search")
    }

    private val _settings = MutableStateFlow(ReminderSettings())
    override val settings: StateFlow<ReminderSettings> = _settings.asStateFlow()

    suspend fun load() {
        val p = context.reminderSettingsPrefs.current()
        _settings.value = ReminderSettingsCodec.decode(
            p[Keys.MODE], p[Keys.LOOK_UP_PER_ITEM], p[Keys.PAY_CHECK_PER_ITEM], p[Keys.DIGEST_NOTIFICATION],
            p[Keys.ENGINE], p[Keys.EPHEMERAL],
        )
    }

    override suspend fun update(transform: (ReminderSettings) -> ReminderSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        try {
            context.reminderSettingsPrefs.edit {
                it[Keys.MODE] = next.deliveryMode.name
                it[Keys.LOOK_UP_PER_ITEM] = next.lookUpPerItem
                it[Keys.PAY_CHECK_PER_ITEM] = next.payCheckPerItem
                it[Keys.DIGEST_NOTIFICATION] = next.digestNotification
                if (next.searchEngine == null) it.remove(Keys.ENGINE) else it[Keys.ENGINE] = next.searchEngine.name
                it[Keys.EPHEMERAL] = next.ephemeralSearch
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Not persisted: the in-memory value stays authoritative for this process.
        }
    }

    /** "Delete all local data": back to the defaults. */
    suspend fun clear() {
        _settings.value = ReminderSettings()
        try {
            context.reminderSettingsPrefs.edit { it.clear() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }
}
