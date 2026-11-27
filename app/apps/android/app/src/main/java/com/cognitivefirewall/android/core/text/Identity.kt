package com.cognitivefirewall.android.core.text

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * Port of the TypeScript reference content identity: content identity and local de-duplication
 * (contentId, "warn no more than once"). The message layout is the cross-platform
 * contract, pinned by known-answer tests (IdentityTest mirrors identity.test.ts).
 */

const val CONTENT_ID_LENGTH: Int = 32
const val MIN_INSTALL_SALT_CHARS: Int = 16
private const val CONTENT_ID_DOMAIN = "cf.content.v1\n"
private const val DEDUPE_DOMAIN = "cf.dedupe.v1"
private const val FIELD_SEPARATOR = '\u001F'

/**
 * UTF-8 exactly like Node's `Buffer.from(s, 'utf8')`: a lone surrogate becomes U+FFFD (EF BF BD).
 * (`String.toByteArray(UTF_8)` would write '?' instead and break cross-platform ids.)
 */
internal fun utf8(s: String): ByteArray {
    val out = ByteArrayOutputStream(s.length + 16)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        var cp = c.code
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            cp = Character.toCodePoint(c, s[i + 1])
            i++
        } else if (c.isSurrogate()) {
            cp = 0xFFFD
        }
        i++
        when {
            cp < 0x80 -> out.write(cp)
            cp < 0x800 -> {
                out.write(0xC0 or (cp shr 6))
                out.write(0x80 or (cp and 0x3F))
            }
            cp < 0x10000 -> {
                out.write(0xE0 or (cp shr 12))
                out.write(0x80 or ((cp shr 6) and 0x3F))
                out.write(0x80 or (cp and 0x3F))
            }
            else -> {
                out.write(0xF0 or (cp shr 18))
                out.write(0x80 or ((cp shr 12) and 0x3F))
                out.write(0x80 or ((cp shr 6) and 0x3F))
                out.write(0x80 or (cp and 0x3F))
            }
        }
    }
    return out.toByteArray()
}

private fun requireSalt(salt: String) {
    require(salt.length >= MIN_INSTALL_SALT_CHARS) { "installSalt must be at least $MIN_INSTALL_SALT_CHARS characters" }
}

private fun hmacSha256(key: String, message: String): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(utf8(key), "HmacSHA256"))
    return mac.doFinal(utf8(message))
}

private fun base64Url32(digest: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, CONTENT_ID_LENGTH)

/**
 * Non-reversible content identifier: base64url(HMAC-SHA256(installSalt, "cf.content.v1\n" +
 * normalizeForKey(text))) truncated to 32 chars. Only non-reversible while the per-install salt
 * stays secret on the device (never uploaded). Throws IllegalArgumentException for a salt shorter
 * than [MIN_INSTALL_SALT_CHARS] UTF-16 units.
 */
fun contentIdFor(normalizedText: String, installSalt: String): String {
    requireSalt(installSalt)
    return base64Url32(hmacSha256(installSalt, CONTENT_ID_DOMAIN + normalizeForKey(normalizedText)))
}

private fun stripControls(s: String): String = s.filter { it.code !in 0x00..0x1F && it.code != 0x7F }

/**
 * De-dup key "normalized claim + app + session" as a 32-char base64url digest, so the cache never
 * holds text. Material: "cf.dedupe.v1" US appId US captureSessionId US key (US = U+001F, control
 * characters removed from the ids). With [salt] the digest is an HMAC, otherwise plain SHA-256.
 * [appId] must be an OS-verified package id; omit it rather than inventing one.
 */
fun dedupeKey(normalizedClaim: String, appId: String? = null, captureSessionId: String? = null, salt: String? = null): String {
    val material = listOf(
        DEDUPE_DOMAIN,
        stripControls(appId ?: ""),
        stripControls(captureSessionId ?: ""),
        normalizeForKey(normalizedClaim),
    ).joinToString(FIELD_SEPARATOR.toString())
    val digest = if (salt != null) {
        requireSalt(salt)
        hmacSha256(salt, material)
    } else {
        MessageDigest.getInstance("SHA-256").digest(utf8(material))
    }
    return base64Url32(digest)
}

private fun isDigestKey(key: String): Boolean =
    key.length in 16..128 && key.all { isAsciiAlnumCode(it.code) || it == '_' || it == '-' }

/**
 * Short-lived LRU + TTL set of de-dup keys. Stores keys and expiry times only — never text — and
 * rejects anything that does not look like a digest. A hit refreshes LRU recency but not expiry.
 * Thread-safe (every method is synchronized).
 */
class TtlDedupeCache(private val maxEntries: Int, private val ttlMs: Long, private val clock: () -> Long) {
    private val entries = LinkedHashMap<String, Long>()

    init {
        require(maxEntries >= 1) { "maxEntries must be a positive integer" }
        require(ttlMs > 0) { "ttlMs must be positive" }
    }

    /** True if the key was recorded within the TTL. */
    @Synchronized
    fun has(key: String): Boolean {
        val expiresAt = entries[key] ?: return false
        if (expiresAt <= clock()) {
            entries.remove(key)
            return false
        }
        entries.remove(key)
        entries[key] = expiresAt
        return true
    }

    /** Records (or re-records, restarting the TTL) a key, evicting expired then least-recently-used keys. */
    @Synchronized
    fun add(key: String) {
        require(isDigestKey(key)) { "TtlDedupeCache only stores digest keys (see dedupeKey)" }
        entries.remove(key)
        if (entries.size >= maxEntries) prune()
        while (entries.size >= maxEntries) {
            val oldest = entries.keys.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
        entries[key] = clock() + ttlMs
    }

    /** Returns true if [key] is a fresh duplicate; otherwise records it and returns false. */
    @Synchronized
    fun checkAndAdd(key: String): Boolean {
        if (has(key)) return true
        add(key)
        return false
    }

    @Synchronized
    fun delete(key: String): Boolean = entries.remove(key) != null

    /** Drops everything, e.g. on Stop/Pause or a mode switch. */
    @Synchronized
    fun clear() = entries.clear()

    /** Removes expired keys; returns how many were removed. */
    @Synchronized
    fun prune(): Int {
        val now = clock()
        var removed = 0
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= now) {
                it.remove()
                removed++
            }
        }
        return removed
    }

    /** Number of live (unexpired) keys. */
    @get:Synchronized
    val size: Int
        get() {
            prune()
            return entries.size
        }
}
