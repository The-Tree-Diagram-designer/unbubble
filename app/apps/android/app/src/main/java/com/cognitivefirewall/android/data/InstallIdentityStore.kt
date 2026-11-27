package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.isValidInstallId
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** SecureRandom base64url (no padding) tokens: ids, nonces, salts. */
object SecureIds {
    private val random = SecureRandom()

    fun base64Url(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** 16 random bytes → 22 chars, matching InstallId / ClientRequestId / nonce alphabets. */
    fun opaqueId(): String = base64Url(16)
}

/**
 * Per-install identity, kept on the device only (the app has no network access). `hmacSalt` keys on-device content
 * ids / dedupe keys and is never logged. `installId` was only the relay's rate-limit header; nothing reads it any more (kept
 * so the stored identity keeps its shape).
 */
class InstallIdentity(val installId: String, val hmacSalt: String) {
    override fun toString(): String = "InstallIdentity(installId=$installId, hmacSalt=<redacted>)"
}

class InstallIdentityStore(private val context: Context) {
    private val idKey = stringPreferencesKey("install_id")
    private val saltKey = stringPreferencesKey("hmac_salt")
    private val mutex = Mutex()

    @Volatile
    private var cached: InstallIdentity? = null

    /** Created lazily on first use with SecureRandom; stable for the life of the install. */
    suspend fun identity(): InstallIdentity {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return@withLock it }
            val p = context.identityPrefs.current()
            val id = p[idKey]?.takeIf(::isValidInstallId) ?: SecureIds.opaqueId()
            val salt = p[saltKey]?.takeIf { it.length >= MIN_SALT_CHARS } ?: SecureIds.base64Url(32)
            if (p[idKey] != id || p[saltKey] != salt) {
                context.identityPrefs.edit {
                    it[idKey] = id
                    it[saltKey] = salt
                }
            }
            InstallIdentity(id, salt).also { cached = it }
        }
    }

    private companion object {
        /** TS ScanCoordinator MIN_INSTALL_SALT_CHARS. */
        const val MIN_SALT_CHARS = 16
    }
}
