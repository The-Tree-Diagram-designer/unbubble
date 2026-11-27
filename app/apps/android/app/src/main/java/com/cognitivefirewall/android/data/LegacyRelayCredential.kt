package com.cognitivefirewall.android.data

import android.content.Context
import java.io.File
import java.security.KeyStore

/**
 * No relay, no network. Older builds stored a relay URL override and a
 * Keystore-encrypted per-install relay token (DataStore "cf_api", Keystore alias "cf_research_token_v1"). Nothing reads
 * them any more; this deletes both on every start so a test device that once enrolled keeps no dead credential. Only that
 * file and that key: settings, consent, grants, history and the digest are untouched. Never throws.
 */
object LegacyRelayCredential {
    /** DataStore's file for preferencesDataStore(name = "cf_api"). */
    internal const val PREFS_FILE = "datastore/cf_api.preferences_pb"
    internal const val KEY_ALIAS = "cf_research_token_v1"

    fun purge(context: Context) {
        purgeFile(context.filesDir)
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
            // No Keystore (JVM tests) or an OEM Keystore failure: the key is useless without the deleted blob anyway.
        }
    }

    /** Deletes the old relay settings file under [filesDir]; true when nothing is left. */
    internal fun purgeFile(filesDir: File): Boolean = try {
        val f = File(filesDir, PREFS_FILE)
        !f.exists() || f.delete()
    } catch (_: SecurityException) {
        false
    }
}
