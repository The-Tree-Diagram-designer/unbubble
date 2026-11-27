package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/*
 * App-private DataStore files (android:allowBackup="false", android:fullBackupContent="false" and data extraction rules
 * excluding every domain, so none of this leaves the device through backups or device-to-device transfer). Settings,
 * consent state, grants, prompt metadata, an install id/salt, text-free history rows and counts-only reading-digest rows
 * (local only, deletable). The old relay settings file "cf_api" (relay URL + encrypted relay token) is gone with the relay;
 * LegacyRelayCredential deletes a leftover copy. The ONE exception to "no screen content" is cf_history_excerpts:
 * the ~30-character redacted excerpt of a shown nudge, label or scam alert, AES-GCM encrypted with a
 * Keystore key and deleted after 24 hours (HistoryExcerptStore).
 */

internal val Context.protectionPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_protection")
internal val Context.grantPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_grants")
internal val Context.identityPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_identity")
internal val Context.historyPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_history")
internal val Context.digestPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_digest")
internal val Context.excerptPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_history_excerpts")

/** Reads the current preferences; a corrupted/unreadable file reads as empty (fail closed to defaults). */
internal suspend fun DataStore<Preferences>.current(): Preferences =
    data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()
