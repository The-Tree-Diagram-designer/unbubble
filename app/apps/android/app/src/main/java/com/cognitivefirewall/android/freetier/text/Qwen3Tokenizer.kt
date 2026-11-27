package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.text.isLetterCp
import com.cognitivefirewall.android.core.text.isNumberCp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.PriorityQueue

/*
 * Layer-2 tokenizer: the Qwen3 vocabulary as BidirLM-0.6B-Base (and its Qwen3Guard merges, which byte-copy BidirLM's tokenizer
 * files) ship it, called the way the training does: `tok(sentence, add_special_tokens=False)` (bakeoff_common.encode_items).
 * tokenizers runs tokenizer.json as follows; this file implements exactly that pipeline and [fromTokenizerJson] refuses any
 * tokenizer.json whose pipeline differs:
 *
 * 1. Added tokens, as tokenizers' AddedVocabulary does it: tokens with `normalized: false` split the RAW text at their
 *    occurrences (leftmost-longest, non-overlapping; each occurrence is its id: <|endoftext|> 151643, <|im_start|> 151644, ...),
 *    then tokens with `normalized: true` split each remaining segment after NFC. Per token options (find_matches): `single_word`
 *    = the match counts only when no word character (Rust regex `\w`) touches it on either side (else the text stays ordinary
 *    text and the search goes on after it); `lstrip` = the whitespace run before it (White_Space) is swallowed by the token
 *    (not past the previous match); `rstrip` = the whitespace run after it is swallowed. BidirLM's `<|mask|>` (151663) is lstrip.
 * 2. Normalizer NFC on every other segment.
 * 3. Pre-tokenizer Sequence[Split(Regex [SPLIT_PATTERN], Isolated), ByteLevel(add_prefix_space false, use_regex false)]: the
 *    segment is cut into the regex's matches (Oniguruma, leftmost-first alternation, greedy with backtracking; implemented as a
 *    scanner, [pieces], because java.util.regex's `\s` and Unicode tables differ from Oniguruma's), then each piece's UTF-8 bytes
 *    are mapped to the GPT-2 byte alphabet.
 * 4. Model BPE (no unk, no byte fallback, no dropout): one symbol per byte, merges by rank with tokenizers' priority queue
 *    (lowest rank, then leftmost; a queued entry is stale unless the pair at its position still yields the same id). With
 *    `ignore_merges` a piece that is itself a vocabulary token is emitted whole.
 * Unicode tables: letters / numbers from core/text (Unicode 17, the reference's tables); tokenizers' Oniguruma has Unicode 15:
 * code points assigned after 15.0 may be classified differently (rare scripts, CJK ext. I / J). `\s` = White_Space (Oniguruma's
 * CR_Space). Unpaired surrogates (Python cannot pass them to tokenizers) are treated as U+FFFD.
 *
 * On the phone the compact form ([writeCompact] / [load], built from tokenizer.json by a JVM test entry point, see
 * Qwen3TokenizerTest) is loaded: no JSON parsing, ~6 MB of arrays. Instances are immutable and thread-safe.
 */
class Qwen3Tokenizer private constructor(
    /** sha256 (hex) of the tokenizer.json this was built from. */
    val sourceSha256: String,
    /** Number of ids of the BPE model's vocabulary (added tokens may lie beyond it). */
    val vocabSize: Int,
    private val ignoreMerges: Boolean,
    private val byteIds: IntArray,
    private val tokenOffsets: IntArray,
    private val tokenBytes: ByteArray,
    private val mergeLeft: IntArray,
    private val mergeRight: IntArray,
    private val mergeResult: IntArray,
    private val added: Map<String, Int>,
    private val addedSpecial: Set<String>,
    /** Per added token: [LSTRIP] / [RSTRIP] / [SINGLE_WORD] / [NORMALIZED] bits (absent = none). */
    private val addedFlags: Map<String, Int> = emptyMap(),
) {
    private val slotShift: Int
    private val slots: IntArray
    /** Added tokens matched on the raw text (normalized = false) and on the NFC segments (normalized = true). */
    private val rawSet: AddedSet
    private val normSet: AddedSet
    private val addedById: Map<Int, String> = added.entries.associate { (k, v) -> v to k }
    /** bytes -> id, only for ignore_merges (and decode does not need it). */
    private val wholeTokens: HashMap<ByteKey, Int>?

    init {
        require(byteIds.size == 256 && byteIds.all { it >= 0 }) { "byte alphabet incomplete" }
        require(mergeLeft.size == mergeRight.size && mergeLeft.size == mergeResult.size)
        var bits = 1
        while ((1 shl bits) < mergeLeft.size * 2 + 16) bits++
        slotShift = 64 - bits
        slots = IntArray(1 shl bits)
        val mask = slots.size - 1
        for (r in mergeLeft.indices) {
            var s = slot(mergeLeft[r], mergeRight[r])
            while (true) {
                val e = slots[s] - 1
                if (e < 0) { slots[s] = r + 1; break }
                if (mergeLeft[e] == mergeLeft[r] && mergeRight[e] == mergeRight[r]) { slots[s] = r + 1; break } // a later duplicate overrides (HashMap insert)
                s = (s + 1) and mask
            }
        }
        rawSet = AddedSet(added.keys.filter { (addedFlags[it] ?: 0) and NORMALIZED == 0 })
        normSet = AddedSet(added.keys.filter { (addedFlags[it] ?: 0) and NORMALIZED != 0 })
        wholeTokens = if (ignoreMerges) HashMap<ByteKey, Int>(vocabSize * 2).also { m ->
            for (id in 0 until vocabSize) { val a = tokenOffsets[id]; val b = tokenOffsets[id + 1]; if (b > a) m[ByteKey(tokenBytes.copyOfRange(a, b))] = id }
        } else null
    }

    private class ByteKey(val b: ByteArray) {
        override fun equals(other: Any?) = other is ByteKey && other.b.contentEquals(b)
        override fun hashCode() = b.contentHashCode()
    }

    private fun slot(l: Int, r: Int): Int = (((l.toLong() shl 32) or (r.toLong() and 0xffffffffL)) * -0x61c8864680b583ebL ushr slotShift).toInt()

    /** Merge rank of the pair (l, r), or -1. */
    private fun rankOf(l: Int, r: Int): Int {
        val mask = slots.size - 1
        var s = slot(l, r)
        while (true) {
            val e = slots[s] - 1
            if (e < 0) return -1
            if (mergeLeft[e] == l && mergeRight[e] == r) return e
            s = (s + 1) and mask
        }
    }

    /** Id of an added token (e.g. "<|im_start|>" -> 151644), or null. */
    fun addedTokenId(content: String): Int? = added[content]

    /** Leftmost-longest matching of a set of added tokens (by first char, longest first). */
    private class AddedSet(tokens: List<String>) {
        val first: CharArray
        val byFirst: Array<Array<String>>
        init {
            val groups = tokens.filter { it.isNotEmpty() }.groupBy { it[0] }.toSortedMap()
            first = groups.keys.toCharArray()
            byFirst = groups.values.map { g -> g.sortedByDescending { it.length }.toTypedArray() }.toTypedArray()
        }
        val empty: Boolean get() = first.isEmpty()
        /** The longest token starting at [i], or null. */
        fun at(text: String, i: Int): String? {
            val k = if (first.isEmpty()) -1 else first.binarySearch(text[i])
            return if (k < 0) null else byFirst[k].firstOrNull { text.regionMatches(i, it, 0, it.length) }
        }
    }

    /**
     * tokenizers' AddedVocabulary.find_matches over [text] with [set]: [emit] gets each ordinary segment (id -1) and each token
     * (its id) in order. A single_word token touched by a word character is skipped (the search resumes after it); lstrip /
     * rstrip widen the match over adjacent whitespace (lstrip never past the previous match).
     */
    private inline fun splitAdded(text: String, set: AddedSet, emit: (String, Int) -> Unit) {
        if (set.empty) { if (text.isNotEmpty()) emit(text, -1); return }
        var startOffset = 0
        var i = 0
        while (i < text.length) {
            val hit = set.at(text, i)
            if (hit == null) { i++; continue }
            val matchEnd = i + hit.length
            var start = i
            var stop = matchEnd
            val f = addedFlags[hit] ?: 0
            if (f and SINGLE_WORD != 0) {
                val startSpace = start == 0 || !isWordCp(text.codePointBefore(start))
                val stopSpace = stop == text.length || !isWordCp(text.codePointAt(stop))
                if (!startSpace || !stopSpace) { i = matchEnd; continue }
            }
            if (f and LSTRIP != 0) {
                var j = start
                while (j > 0 && isWs(text.codePointBefore(j))) j -= Character.charCount(text.codePointBefore(j))
                start = maxOf(j, startOffset)
            }
            if (f and RSTRIP != 0) {
                while (stop < text.length && isWs(text.codePointAt(stop))) stop += Character.charCount(text.codePointAt(stop))
            }
            if (startOffset < start) emit(text.substring(startOffset, start), -1)
            emit(hit, added.getValue(hit))
            startOffset = stop
            i = matchEnd
        }
        if (startOffset < text.length) emit(text.substring(startOffset), -1)
    }

    /** `tok(text, add_special_tokens=False)['input_ids']`. */
    fun encode(text: String): IntArray {
        val out = IntList(text.length / 2 + 8)
        splitAdded(text, rawSet) { seg, id ->
            when {
                id >= 0 -> out.add(id)
                normSet.empty -> encodeSegment(seg, out)
                else -> splitAdded(Normalizer.normalize(scrubSurrogates(seg), Normalizer.Form.NFC), normSet) { s2, id2 -> if (id2 >= 0) out.add(id2) else encodeSegment(s2, out) }
            }
        }
        return out.toArray()
    }

    private fun encodeSegment(raw: String, out: IntList) {
        val s = Normalizer.normalize(scrubSurrogates(raw), Normalizer.Form.NFC)
        var p = 0
        while (p < s.length) {
            val e = matchEnd(s, p)
            bpe(s.substring(p, e).toByteArray(Charsets.UTF_8), out)
            p = e
        }
    }

    /** The Split pre-tokenizer's pieces of [s] (for tests): UTF-16 ranges in order, covering [s]. */
    fun pieces(s: String): List<String> { val out = ArrayList<String>(); var p = 0; while (p < s.length) { val e = matchEnd(s, p); out.add(s.substring(p, e)); p = e }; return out }

    private fun bpe(b: ByteArray, out: IntList) {
        val n = b.size
        if (n == 0) return
        if (wholeTokens != null) { wholeTokens[ByteKey(b)]?.let { out.add(it); return } }
        val sym = IntArray(n) { byteIds[b[it].toInt() and 0xff] }
        if (n == 1) { out.add(sym[0]); return }
        val prev = IntArray(n) { it - 1 }
        val next = IntArray(n) { if (it + 1 < n) it + 1 else -1 }
        val alive = BooleanArray(n) { true }
        // queue entries: rank (high 32 bits) then position (low 32 bits): the smallest rank first, then the leftmost
        val q = PriorityQueue<Long>(n)
        for (i in 0 until n - 1) { val r = rankOf(sym[i], sym[i + 1]); if (r >= 0) q.add((r.toLong() shl 32) or i.toLong()) }
        while (q.isNotEmpty()) {
            val top = q.poll()
            val rank = (top ushr 32).toInt(); val pos = (top and 0xffffffffL).toInt()
            if (!alive[pos]) continue
            val nx = next[pos]
            if (nx < 0) continue
            val r = rankOf(sym[pos], sym[nx])
            if (r < 0 || mergeResult[r] != mergeResult[rank]) continue // stale (tokenizers compares the new id)
            sym[pos] = mergeResult[rank]
            alive[nx] = false
            val nn = next[nx]
            next[pos] = nn
            if (nn >= 0) prev[nn] = pos
            val pv = prev[pos]
            if (pv >= 0) { val r2 = rankOf(sym[pv], sym[pos]); if (r2 >= 0) q.add((r2.toLong() shl 32) or pv.toLong()) }
            if (nn >= 0) { val r3 = rankOf(sym[pos], sym[nn]); if (r3 >= 0) q.add((r3.toLong() shl 32) or pos.toLong()) }
        }
        var i = 0
        while (i >= 0) { out.add(sym[i]); i = next[i] }
    }

    /** Byte-level decode (tests and debugging; the phone never decodes): added tokens as their content. */
    fun decode(ids: IntArray): String {
        val buf = java.io.ByteArrayOutputStream()
        for (id in ids) {
            val a = addedById[id]
            if (a != null) { buf.write(a.toByteArray(Charsets.UTF_8)); continue }
            require(id in 0 until vocabSize) { "id $id" }
            buf.write(tokenBytes, tokenOffsets[id], tokenOffsets[id + 1] - tokenOffsets[id])
        }
        return String(buf.toByteArray(), Charsets.UTF_8)
    }

    /** The compact form (format in [load]). */
    fun writeCompact(o: OutputStream) {
        val d = DataOutputStream(o)
        d.writeInt(MAGIC); d.writeInt(2)
        val sha = sourceSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(); require(sha.size == 32); d.write(sha)
        d.writeInt(vocabSize); d.writeInt(if (ignoreMerges) 1 else 0)
        for (v in byteIds) d.writeInt(v)
        for (k in 0..vocabSize) d.writeInt(tokenOffsets[k])
        d.writeInt(tokenBytes.size); d.write(tokenBytes)
        d.writeInt(mergeLeft.size); for (v in mergeLeft) d.writeInt(v); for (v in mergeRight) d.writeInt(v); for (v in mergeResult) d.writeInt(v)
        d.writeInt(added.size)
        for ((k, v) in added) { val b = k.toByteArray(Charsets.UTF_8); d.writeInt(v); d.writeInt(b.size); d.write(b); d.writeBoolean(k in addedSpecial); d.writeByte(addedFlags[k] ?: 0) }
        d.flush()
    }

    override fun toString(): String = "Qwen3Tokenizer(vocab=$vocabSize, merges=${mergeLeft.size}, added=${added.size}, sha=${sourceSha256.take(12)})"

    companion object {
        private const val MAGIC = 0x43465133 // "CFQ3"

        /** Added-token option bits (tokenizer.json added_tokens[]: lstrip, rstrip, single_word, normalized). */
        const val LSTRIP = 1
        const val RSTRIP = 2
        const val SINGLE_WORD = 4
        const val NORMALIZED = 8

        /** Rust regex `\w` (Unicode): Alphabetic, marks, decimal numbers, connector punctuation, Join_Control. For single_word. */
        fun isWordCp(cp: Int): Boolean = Character.isAlphabetic(cp) || cp == 0x200C || cp == 0x200D || when (Character.getType(cp).toByte()) {
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK, Character.DECIMAL_DIGIT_NUMBER, Character.CONNECTOR_PUNCTUATION -> true
            else -> false
        }

        /** Qwen2 / Qwen3 Split pattern (tokenizer.json pre_tokenizer.pretokenizers[0].pattern.Regex). */
        const val SPLIT_PATTERN: String = "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"

        /** GPT-2 bytes_to_unicode: byte -> its alphabet code point. */
        val BYTE_CHARS: IntArray = IntArray(256).also { t ->
            var n = 0
            for (b in 0 until 256) {
                val printable = b in 0x21..0x7E || b in 0xA1..0xAC || b in 0xAE..0xFF
                t[b] = if (printable) b else 256 + n++
            }
        }

        /** Oniguruma `\s` for Unicode (White_Space). */
        fun isWs(cp: Int): Boolean = cp in 0x09..0x0D || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
            cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

        private fun isCrLf(cp: Int) = cp == 0x0A || cp == 0x0D
        private fun isL(cp: Int) = isLetterCp(cp)
        private fun isN(cp: Int) = isNumberCp(cp)
        private fun isOther(cp: Int) = !isWs(cp) && !isL(cp) && !isN(cp)

        private fun scrubSurrogates(s: String): String {
            var bad = false
            var i = 0
            while (i < s.length) { val c = s[i]; if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) i += 2 else { if (Character.isSurrogate(c)) { bad = true; break }; i++ } }
            if (!bad) return s
            val sb = StringBuilder(s.length); i = 0
            while (i < s.length) { val c = s[i]; if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) { sb.append(c).append(s[i + 1]); i += 2 } else { sb.append(if (Character.isSurrogate(c)) '\uFFFD' else c); i++ } }
            return sb.toString()
        }

        /** End (UTF-16 index) of the Split regex's match starting at [i] (every position matches one alternative). */
        internal fun matchEnd(s: String, i: Int): Int {
            val n = s.length
            fun cp(k: Int) = if (k < n) s.codePointAt(k) else -1
            fun nextIdx(k: Int) = k + Character.charCount(s.codePointAt(k))
            val c0 = cp(i)
            val i1 = nextIdx(i)
            // 1. (?i:'s|'t|'re|'ve|'m|'ll|'d)
            if (c0 == '\''.code) {
                fun lower(k: Int): Int { val c = cp(k); return when { c in 'A'.code..'Z'.code -> c + 32; c == 0x17F -> 's'.code; else -> c } }
                val a = lower(i1)
                val a2 = if (i1 < n) lower(nextIdx(i1)) else -1
                when {
                    a == 's'.code || a == 't'.code || a == 'm'.code || a == 'd'.code -> return nextIdx(i1)
                    (a == 'r'.code || a == 'v'.code) && a2 == 'e'.code -> return nextIdx(nextIdx(i1))
                    a == 'l'.code && a2 == 'l'.code -> return nextIdx(nextIdx(i1))
                }
            }
            // 2. [^\r\n\p{L}\p{N}]?\p{L}+
            fun letterRun(k: Int): Int { var e = k; while (e < n && isL(s.codePointAt(e))) e = nextIdx(e); return e }
            if (!isCrLf(c0) && !isL(c0) && !isN(c0) && i1 < n && isL(cp(i1))) return letterRun(i1)
            if (isL(c0)) return letterRun(i)
            // 3. \p{N}
            if (isN(c0)) return i1
            // 4.  ?[^\s\p{L}\p{N}]+[\r\n]*
            fun otherRun(k: Int): Int { var e = k; while (e < n && isOther(s.codePointAt(e))) e = nextIdx(e); while (e < n && isCrLf(s[e].code)) e++; return e }
            if (c0 == ' '.code && i1 < n && isOther(cp(i1))) return otherRun(i1)
            if (isOther(c0)) return otherRun(i)
            // whitespace from here on (c0 is \s)
            var j = i
            while (j < n && isWs(s.codePointAt(j))) j = nextIdx(j)
            // 5. \s*[\r\n]+ : the last CR / LF inside the whitespace run ends the match
            var lastCrLf = -1
            run { var k = i; while (k < j) { if (isCrLf(s[k].code)) lastCrLf = k; k = nextIdx(k) } }
            if (lastCrLf >= 0) return lastCrLf + 1
            // 6. \s+(?!\S) ; 7. \s+
            if (j == n) return j
            val back = s.offsetByCodePoints(j, -1)
            return if (back > i) back else j
        }

        /**
         * Builds the tokenizer from tokenizer.json (Qwen3 / BidirLM layout; refuses anything else). [sha256] = the file's sha256.
         * Used on the JVM (tests, the compact-file builder), not on the phone.
         */
        fun fromTokenizerJson(json: String, sha256: String): Qwen3Tokenizer {
            val t = Json.parseToJsonElement(json).jsonObject
            fun fail(m: String): Nothing = throw IllegalArgumentException("unsupported tokenizer.json: $m")
            val norm = t["normalizer"] as? JsonObject
            if (norm?.get("type")?.jsonPrimitive?.content != "NFC") fail("normalizer ${t["normalizer"]}")
            val pre = t["pre_tokenizer"] as? JsonObject ?: fail("pre_tokenizer")
            val seq = (pre["pretokenizers"] as? JsonArray)?.map { it.jsonObject }
            if (pre["type"]?.jsonPrimitive?.content != "Sequence" || seq == null || seq.size != 2) fail("pre_tokenizer $pre")
            val split = seq[0]; val bl = seq[1]
            if (split["type"]?.jsonPrimitive?.content != "Split" || split["behavior"]?.jsonPrimitive?.content != "Isolated" || split["invert"]?.jsonPrimitive?.booleanOrNull != false) fail("split $split")
            if ((split["pattern"] as? JsonObject)?.get("Regex")?.jsonPrimitive?.content != SPLIT_PATTERN) fail("split pattern ${split["pattern"]}")
            if (bl["type"]?.jsonPrimitive?.content != "ByteLevel" || bl["add_prefix_space"]?.jsonPrimitive?.booleanOrNull != false || bl["use_regex"]?.jsonPrimitive?.booleanOrNull != false) fail("byte level $bl")
            val m = t["model"] as? JsonObject ?: fail("model")
            fun emptyOrNull(k: String) = m[k] == null || m[k] is JsonNull || m[k]?.jsonPrimitive?.content == ""
            if (m["type"]?.jsonPrimitive?.content != "BPE" || !(m["dropout"] == null || m["dropout"] is JsonNull) || !(m["unk_token"] == null || m["unk_token"] is JsonNull) ||
                !emptyOrNull("continuing_subword_prefix") || !emptyOrNull("end_of_word_suffix") || m["byte_fallback"]?.jsonPrimitive?.booleanOrNull == true) fail("model options")
            val ignore = m["ignore_merges"]?.jsonPrimitive?.booleanOrNull ?: false
            val vocab = m["vocab"]!!.jsonObject
            val size = vocab.values.maxOf { it.jsonPrimitive.intOrNull ?: fail("vocab id") } + 1
            val inv = IntArray(256) { -1 }; for (b in 0 until 256) inv[0] = 0
            val charToByte = HashMap<Int, Int>(512).apply { for (b in 0 until 256) put(BYTE_CHARS[b], b) }
            val byStr = HashMap<String, Int>(vocab.size * 2)
            val bytesOf = arrayOfNulls<ByteArray>(size)
            for ((k, v) in vocab) {
                val id = v.jsonPrimitive.intOrNull!!
                byStr[k] = id
                val cps = k.codePoints().toArray()
                bytesOf[id] = ByteArray(cps.size) { (charToByte[cps[it]] ?: fail("token $id is not byte-level")).toByte() }
            }
            val byteIds = IntArray(256) { b -> byStr[String(Character.toChars(BYTE_CHARS[b]))] ?: fail("byte $b has no token") }
            val offsets = IntArray(size + 1)
            for (id in 0 until size) offsets[id + 1] = offsets[id] + (bytesOf[id]?.size ?: 0)
            val tb = ByteArray(offsets[size]); for (id in 0 until size) bytesOf[id]?.copyInto(tb, offsets[id])
            val merges = m["merges"]!!.jsonArray
            val ml = IntArray(merges.size); val mr = IntArray(merges.size); val mres = IntArray(merges.size)
            for ((r, e) in merges.withIndex()) {
                val (a, b) = when (e) {
                    is JsonPrimitive -> e.content.split(' ', limit = 2).also { if (it.size != 2) fail("merge $r") }.let { it[0] to it[1] }
                    is JsonArray -> e[0].jsonPrimitive.content to e[1].jsonPrimitive.content
                    else -> fail("merge $r")
                }
                ml[r] = byStr[a] ?: fail("merge $r left"); mr[r] = byStr[b] ?: fail("merge $r right"); mres[r] = byStr[a + b] ?: fail("merge $r result")
            }
            val added = LinkedHashMap<String, Int>(); val special = HashSet<String>(); val flags = HashMap<String, Int>()
            for (a in (t["added_tokens"] as? JsonArray ?: JsonArray(emptyList())).map { it.jsonObject }) {
                fun opt(k: String) = a[k]?.jsonPrimitive?.booleanOrNull ?: false
                val c = a["content"]!!.jsonPrimitive.content
                if (c.isEmpty()) fail("empty added token")
                added[c] = a["id"]!!.jsonPrimitive.intOrNull!!
                if (opt("special")) special.add(c)
                val f = (if (opt("lstrip")) LSTRIP else 0) or (if (opt("rstrip")) RSTRIP else 0) or (if (opt("single_word")) SINGLE_WORD else 0) or (if (opt("normalized")) NORMALIZED else 0)
                if (f != 0) flags[c] = f
            }
            return Qwen3Tokenizer(sha256, size, ignore, byteIds, offsets, tb, ml, mr, mres, added, special, flags)
        }

        /**
         * The compact form: big-endian ints. "CFQ3", version 1, sha256 (32 bytes) of the source tokenizer.json, vocabSize,
         * ignoreMerges (0/1), byteIds[256], tokenOffsets[vocabSize + 1], nTokenBytes, tokenBytes, nMerges, left[], right[],
         * result[] (index = rank), nAdded, per added token: id, utf8 length, utf8 bytes, special (1 byte); version 2 adds one
         * option byte per added token ([LSTRIP] / [RSTRIP] / [SINGLE_WORD] / [NORMALIZED]). Version 1 files (no option byte) load
         * with no options.
         */
        fun load(input: InputStream): Qwen3Tokenizer {
            val d = DataInputStream(input.buffered(1 shl 16))
            require(d.readInt() == MAGIC) { "not a CFQ3 tokenizer file" }
            val version = d.readInt()
            require(version == 1 || version == 2) { "CFQ3 version $version" }
            val sha = ByteArray(32).also { d.readFully(it) }.joinToString("") { "%02x".format(it) }
            val size = d.readInt(); val ignore = d.readInt() == 1
            val byteIds = IntArray(256) { d.readInt() }
            val offsets = IntArray(size + 1) { d.readInt() }
            val tb = ByteArray(d.readInt()).also { d.readFully(it) }
            val nm = d.readInt()
            val ml = IntArray(nm) { d.readInt() }; val mr = IntArray(nm) { d.readInt() }; val mres = IntArray(nm) { d.readInt() }
            val na = d.readInt()
            val added = LinkedHashMap<String, Int>(); val special = HashSet<String>(); val flags = HashMap<String, Int>()
            repeat(na) {
                val id = d.readInt(); val b = ByteArray(d.readInt()).also { d.readFully(it) }; val sp = d.readBoolean()
                val f = if (version >= 2) d.readUnsignedByte() else 0
                val c = String(b, Charsets.UTF_8); added[c] = id; if (sp) special.add(c); if (f != 0) flags[c] = f
            }
            require(d.read() == -1) { "trailing bytes in CFQ3 file" }
            return Qwen3Tokenizer(sha, size, ignore, byteIds, offsets, tb, ml, mr, mres, added, special, flags)
        }
    }
}

/**
 * Port of the training-side `encode_items` (layer 2): `<|im_start|>` + per sentence (its tokens +
 * the "\n" end marker) + `<|endoftext|>`, at most [maxLen] ids; [EncodedPost.starts] = the END MARKER positions (one per
 * sentence kept: the pointer reads them). Keep the start, cut the end; a sentence cut by the limit keeps its first tokens and
 * gets its marker. Ids from the manifest (StudentManifest2.Encoding.Layer2).
 */
class Qwen3Encoder(val tokenizer: Qwen3Tokenizer, val imStart: Int, val eot: Int, val nl: Int, val maxLen: Int = 2048) {
    fun encode(sentences: List<String>): EncodedPost {
        val toks = sentences.map { tokenizer.encode(it) }
        val fullLen = 2 + toks.sumOf { it.size + 1 }
        val ids = IntList(minOf(maxLen, fullLen))
        val ends = IntList(sentences.size)
        var trunc = false
        ids.add(imStart)
        for (t in toks) {
            if (ids.size + t.size + 1 + 1 > maxLen) {
                val room = maxLen - 1 - ids.size - 1
                if (room >= 1) { for (k in 0 until room) ids.add(t[k]); ids.add(nl); ends.add(ids.size - 1) }
                trunc = true
                break
            }
            for (v in t) ids.add(v)
            ids.add(nl); ends.add(ids.size - 1)
        }
        ids.add(eot)
        return EncodedPost(ids.toArray(), ends.toArray(), trunc, fullLen, sentences.size)
    }
}
