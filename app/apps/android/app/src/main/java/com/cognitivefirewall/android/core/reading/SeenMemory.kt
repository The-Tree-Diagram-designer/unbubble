package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.text.MIN_INSTALL_SALT_CHARS
import com.cognitivefirewall.android.core.text.normalizeForKey
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Text-free fingerprints for the reading flow ("seen-before memory"). Nothing here keeps or returns
 * text: every function maps text to a digest. Keys that live past the moment (the seen memory) are HMACs under the per-install
 * salt, so they are not reversible by a dictionary attack while the salt stays on the device; the in-the-moment stability key is
 * a plain truncated SHA-256 that only lives in memory for one dwell.
 */
object ReadingFingerprint {
    private const val SEEN_DOMAIN = "cf.reading.seen.v1\n"
    private const val SENTENCE_DOMAIN = "cf.reading.sentence.v1\n"
    private const val STABILITY_DOMAIN = "cf.reading.stable.v1\n"
    private val DIGITS = Regex("[0-9０-９]+")

    /** Normal form the fingerprints read: normalizeForKey (NFKC, root lower case, punctuation / symbols to spaces, CJK spacing). */
    fun normalized(text: String): String = normalizeForKey(text)

    /**
     * Stability key of the visible text for the dwell gate: the normal form with every digit run collapsed to "0", so a ticking
     * "3 分钟前" or a like counter does not restart the 1.5 s, hashed (SHA-256, 128 bits, base64url). Memory only, one dwell.
     */
    fun stabilityKey(visibleText: String): String =
        sha(STABILITY_DOMAIN + DIGITS.replace(normalized(visibleText), "0"))

    /** Exact seen-key of an analysed text: HMAC-SHA256(salt, domain + normal form), 128 bits, base64url. */
    fun seenKey(text: String, salt: String): String = hmac(salt, SEEN_DOMAIN + normalized(text))

    /** Key of one sentence (stitching de-duplication, reminder de-duplication). */
    fun sentenceKey(sentence: String, salt: String): String = hmac(salt, SENTENCE_DOMAIN + normalized(sentence))

    /**
     * 64-bit similarity fingerprint (SimHash over character 3-grams of the normal form, each gram hashed with a salt-derived
     * seed): near-identical texts differ in few bits. Texts shorter than [MIN_SIMHASH_CHARS] get 0 (no near matching: on short
     * text one changed word is a different text). Salted so the same text gives different fingerprints on different phones.
     */
    fun simHash(text: String, salt: String): Long {
        val n = normalized(text).replace(" ", "")
        if (n.codePointCount(0, n.length) < MIN_SIMHASH_CHARS) return 0L
        val cps = n.codePoints().toArray()
        val seed = seedOf(salt)
        val v = IntArray(64)
        for (i in 0..cps.size - 3) {
            var h = seed
            for (k in 0 until 3) { h = (h xor cps[i + k].toLong()) * FNV_PRIME }
            h = mix(h)
            for (b in 0 until 64) v[b] += if ((h ushr b) and 1L == 1L) 1 else -1
        }
        var out = 0L
        for (b in 0 until 64) if (v[b] > 0) out = out or (1L shl b)
        return if (out == 0L) 1L else out // 0 is reserved for "no fingerprint"
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    const val MIN_SIMHASH_CHARS: Int = 40
    private const val FNV_PRIME = 0x100000001b3L

    private fun mix(x0: Long): Long { // splitmix64 finaliser
        var x = x0
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        return x xor (x ushr 31)
    }

    private fun seedOf(salt: String): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(("cf.reading.simhash.v1\n$salt").toByteArray(Charsets.UTF_8))
        var s = 0L
        for (i in 0 until 8) s = (s shl 8) or (d[i].toLong() and 0xff)
        return s
    }

    private fun sha(s: String): String = b64(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))

    private fun hmac(salt: String, s: String): String {
        require(salt.length >= MIN_INSTALL_SALT_CHARS) { "salt must be at least $MIN_INSTALL_SALT_CHARS characters" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return b64(mac.doFinal(s.toByteArray(Charsets.UTF_8)))
    }

    private fun b64(d: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(d.copyOf(16))
}

/**
 * The seen-before memory (a text analysed once is remembered and not analysed again). Bounded LRU of text-free entries:
 * the exact [ReadingFingerprint.seenKey], the [ReadingFingerprint.simHash], first / last seen (wall ms) and, in memory only, the
 * earlier result [V] so an identical text reuses it instead of a new model run. Near-identical text (SimHash Hamming distance
 * ≤ [nearBits] (8), both ≥ 40 characters) is NOT reused (one changed word can change the verdict); it is only reported with its
 * first-seen time ("you saw nearly the same content N days ago" after ≥ 7 days). Never uploaded; [entries] / [restore]
 * carry only the text-free fields for a future on-device store, deleted with local data ([clear]).
 * Thread-safe (synchronized).
 */
class SeenTextMemory<V : Any>(
    private val salt: String,
    private val wallClock: () -> Long,
    val maxEntries: Int = 2_048,
    /** Near-identical = SimHash Hamming distance ≤ this. Random texts sit near 32 bits (P(≤ 8 of 64) ≈ 1e-7); one changed
     *  character in a 200-character text moves about 3–4 bits, in a 50-character text about 7. */
    val nearBits: Int = 8,
    /** Entries older than this are forgotten (the first-seen date is kept; 30 days bounds what a phone remembers). */
    val maxAgeMs: Long = 30L * 24 * 60 * 60 * 1000,
) {
    init { require(maxEntries > 0 && nearBits in 0..16 && maxAgeMs > 0) }

    /** One remembered text: no text, only digests and times. [result] stays in memory and is not part of [entries]. */
    class Entry<V>(val key: String, val simHash: Long, val firstSeenAt: Long, var lastSeenAt: Long, var result: V?)

    /** A lookup hit: [exact] (same normal form; [result] reusable) or near (similar; [result] is null). */
    class Hit<V>(val exact: Boolean, val firstSeenAt: Long, val result: V?) {
        fun daysSince(now: Long): Long = ((now - firstSeenAt) / DAY_MS).coerceAtLeast(0)
    }

    private val map = object : LinkedHashMap<String, Entry<V>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<V>>?) = size > maxEntries
    }

    @get:Synchronized val size: Int get() = map.size

    @Synchronized
    fun lookup(text: String): Hit<V>? {
        prune()
        val key = ReadingFingerprint.seenKey(text, salt)
        map[key]?.let { return Hit(true, it.firstSeenAt, it.result) }
        val sh = ReadingFingerprint.simHash(text, salt)
        if (sh == 0L) return null
        val near = map.values.filter { it.simHash != 0L && ReadingFingerprint.hamming(it.simHash, sh) <= nearBits }.minByOrNull { it.firstSeenAt } ?: return null
        return Hit(false, near.firstSeenAt, null)
    }

    /** Whether this exact text (normal form) was analysed before (no LRU refresh side effect beyond the access order). */
    @Synchronized
    fun contains(text: String): Boolean { prune(); return map.containsKey(ReadingFingerprint.seenKey(text, salt)) }

    /** Remember [text] as analysed, with the result to reuse for an identical text. Keeps the first-seen time of a re-seen text. */
    @Synchronized
    fun remember(text: String, result: V?) {
        val now = wallClock()
        val key = ReadingFingerprint.seenKey(text, salt)
        val e = map[key]
        if (e != null) { e.lastSeenAt = now; if (result != null) e.result = result; return }
        map[key] = Entry(key, ReadingFingerprint.simHash(text, salt), now, now, result)
    }

    /** Text-free snapshot (keys, SimHashes, times) for an on-device store. */
    @Synchronized
    fun entries(): List<Entry<Nothing>> = map.values.map { Entry(it.key, it.simHash, it.firstSeenAt, it.lastSeenAt, null) }

    /** Restores a snapshot made by [entries] (results are not restored: an identical text after a restart is analysed again). */
    @Synchronized
    fun restore(saved: List<Entry<*>>) {
        for (s in saved.sortedBy { it.lastSeenAt }) if (s.key.length in 16..64) map[s.key] = Entry(s.key, s.simHash, s.firstSeenAt, s.lastSeenAt, null)
        prune()
    }

    /** Deletes everything (local data deletion, consent withdrawn). */
    @Synchronized
    fun clear() = map.clear()

    private fun prune() {
        val now = wallClock()
        map.values.removeAll { now - it.lastSeenAt > maxAgeMs || it.lastSeenAt > now + DAY_MS }
    }

    companion object { const val DAY_MS: Long = 24L * 60 * 60 * 1000 }
}
