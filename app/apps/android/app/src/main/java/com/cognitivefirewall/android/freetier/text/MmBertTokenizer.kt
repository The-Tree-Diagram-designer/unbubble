package com.cognitivefirewall.android.freetier.text

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * Exact port of the jhu-clsp/mmBERT-small tokenizer (Gemma-2 BPE vocabulary, MIT licence; tokenizer.json sha256
 * 197d4cc5406ee12cc50c8b5511f2393cc32d9db321545979ce041c1199178356, snapshot abc32620dd4f6ab06f5fbe905dc25f310618e09f) as the
 * training run calls it: `tok(text, add_special_tokens=False)` of transformers 5.22.0 / tokenizers 0.23.3 (TokenizersBackend,
 * which runs tokenizer.json unchanged). The pipeline, step by step as tokenizers runs it:
 *
 * 1. Added tokens (249, all `normalized: false`, no rstrip / single_word): the RAW text is split at their
 *    occurrences, leftmost-longest (tokenizers' Aho-Corasick `LeftmostLongest`); each occurrence becomes its id. `<mask>` (id 4)
 *    is lstrip: tokenizer.json says no, but the snapshot's tokenizer_config.json (added_tokens_decoder) says lstrip = true and
 *    transformers' AutoTokenizer applies that on load, so the training's ids drop the whitespace run before `<mask>` (never past
 *    the previous match). Found by golden comparison (25 of 4,012 texts); [TRANSFORMERS_LSTRIP] keys it by the
 *    tokenizer.json sha256 (the compact file has no options). Besides
 *    `<unused0..98>`, `<bos>` etc. they include runs of 1-31 "\n", 2-31 "▁" (literal U+2581 only), 2-31 "\t", and HTML tags
 *    such as `<b>`, `</s>`, `<td>`, so a newline always cuts the text into separately pre-tokenized segments.
 * 2. Normalizer `Replace(" ", "▁")` on every other (non-empty) segment: only U+0020; tabs, NBSP etc. stay.
 * 3. Pre-tokenizer `Metaspace(replacement "▁", prepend_scheme always, split true)`: a segment that does not start with "▁"
 *    gets one prepended, then it is split before every "▁" (MergedWithNext): " a  b " -> "▁a" "▁" "▁b" "▁".
 * 4. Model BPE (byte_fallback, fuse_unk, no dropout, ignore_merges false) on each piece: one symbol per code point (its
 *    single-character token, else its UTF-8 bytes as `<0xXX>` tokens; byte 0x09 has no `<0x09>` token but "\t" itself is
 *    one, so the fallback never fails for this vocabulary), then merges by rank with tokenizers' priority queue (lowest rank,
 *    then leftmost; a queued entry is stale unless the pair now at its position still yields the same result id), so a
 *    2,000-character Chinese piece costs O(n log n), not O(n^2).
 * No post-processor runs (add_special_tokens=False). Not reproduced: input with unpaired UTF-16 surrogates, which Python
 * cannot even pass to tokenizers; here each one is treated as U+FFFD.
 *
 * The data come from the compact file written by the tokenizer build script (format documented there; the
 * script refuses any tokenizer.json whose pipeline differs from the one above). Memory: ~11.5 MB of int arrays (580,604
 * merges as three id arrays + a 2^20-slot open-addressing table of ranks, a 64k BMP table of single-character ids); no token
 * strings are kept. Instances are immutable and thread-safe; each call allocates its own work arrays.
 */
class MmBertTokenizer private constructor(
    /** sha256 (hex) of the tokenizer.json the compact file was built from. */
    val sourceSha256: String,
    val vocabSize: Int,
    private val unkId: Int,
    private val fuseUnk: Boolean,
    private val byteFallback: Boolean,
    private val byteIds: IntArray,
    private val bmpIds: IntArray,
    private val astralCps: IntArray,
    private val astralIds: IntArray,
    private val mergeLeft: IntArray,
    private val mergeRight: IntArray,
    private val mergeResult: IntArray,
    private val slots: IntArray,
    private val slotShift: Int,
    private val addedFirst: CharArray,
    private val addedByFirst: Array<Array<String>>,
    private val addedIdsByFirst: Array<IntArray>,
    private val addedIds: Map<String, Int>,
    /** Added tokens that swallow the whitespace before them (see [TRANSFORMERS_LSTRIP]). */
    private val lstrip: Set<String> = emptySet(),
) {
    /** Id of an added token (e.g. "<unused0>" -> 7, "<bos>" -> 2, "<eos>" -> 1), or null. */
    fun addedTokenId(content: String): Int? = addedIds[content]

    /** `tok(text, add_special_tokens=False)['input_ids']`. */
    fun encode(text: String): IntArray {
        val out = IntList(text.length / 2 + 8)
        encodeInto(text, out)
        return out.toArray()
    }

    internal fun encodeInto(text: String, out: IntList) {
        var segStart = 0
        var i = 0
        val n = text.length
        while (i < n) {
            val k = addedFirst.binarySearch(text[i])
            if (k >= 0) {
                val cands = addedByFirst[k]
                var hit = -1
                for (c in cands.indices) if (text.regionMatches(i, cands[c], 0, cands[c].length)) { hit = c; break }
                if (hit >= 0) {
                    var start = i
                    if (lstrip.isNotEmpty() && cands[hit] in lstrip) {
                        while (start > segStart && Qwen3Tokenizer.isWs(text.codePointBefore(start))) start -= Character.charCount(text.codePointBefore(start))
                    }
                    if (segStart < start) encodeSegment(text, segStart, start, out)
                    out.add(addedIdsByFirst[k][hit])
                    i += cands[hit].length
                    segStart = i
                    continue
                }
            }
            i++
        }
        if (segStart < n) encodeSegment(text, segStart, n, out)
    }

    /** Normalizer + Metaspace + BPE of one segment between added tokens (non-empty). */
    private fun encodeSegment(text: String, start: Int, end: Int, out: IntList) {
        val cps = IntArray(end - start + 1)
        var n = 0
        var i = start
        while (i < end) {
            val ch = text[i]
            var cp: Int
            if (Character.isHighSurrogate(ch) && i + 1 < end && Character.isLowSurrogate(text[i + 1])) {
                cp = Character.toCodePoint(ch, text[i + 1])
                i += 2
            } else {
                cp = if (Character.isSurrogate(ch)) 0xFFFD else ch.code
                i++
            }
            if (cp == 0x20) cp = META
            if (n == 0 && cp != META) cps[n++] = META // prepend_scheme always (the segment does not start with "▁")
            cps[n++] = cp
        }
        // split before every "▁" (MergedWithNext); cps[0] is always "▁"
        var a = 0
        for (k in 1..n) {
            if (k == n || cps[k] == META) {
                bpe(cps, a, k, out)
                a = k
            }
        }
    }

    private fun singleId(cp: Int): Int {
        if (cp < 0x10000) return bmpIds[cp]
        val k = astralCps.binarySearch(cp)
        return if (k >= 0) astralIds[k] else -1
    }

    private fun mergeRank(left: Int, right: Int): Int {
        val key = (left.toLong() shl 18) or right.toLong()
        var s = ((key * HASH_MUL) ushr slotShift).toInt()
        val m = slots.size - 1
        while (true) {
            val r = slots[s] - 1
            if (r < 0) return -1
            if (mergeLeft[r] == left && mergeRight[r] == right) return r
            s = (s + 1) and m
        }
    }

    /** tokenizers BPE `merge_word` + `Word::merge_all` (no dropout) for cps[from, to). */
    private fun bpe(cps: IntArray, from: Int, to: Int, out: IntList) {
        val cap = (to - from) * 4
        val c = IntArray(cap)
        val prev = IntArray(cap)
        val next = IntArray(cap)
        val len = IntArray(cap)
        var size = 0
        fun add(id: Int, byteLen: Int) {
            if (size > 0) next[size - 1] = size
            c[size] = id; prev[size] = size - 1; next[size] = -1; len[size] = byteLen
            size++
        }
        var unkPending = -1 // pending unk byte length (-1 none)
        val bytes = ByteArray(4)
        for (k in from until to) {
            val cp = cps[k]
            val byteLen = utf8(cp, bytes)
            val id = singleId(cp)
            if (id >= 0) {
                if (unkPending >= 0) { add(unkId, unkPending); unkPending = -1 }
                add(id, byteLen)
                continue
            }
            if (byteFallback) {
                var ok = true
                for (b in 0 until byteLen) if (byteIds[bytes[b].toInt() and 0xFF] < 0) { ok = false; break }
                if (ok) {
                    // as in tokenizers: a pending unk is NOT flushed here (it is emitted later)
                    for (b in 0 until byteLen) add(byteIds[bytes[b].toInt() and 0xFF], 1)
                    continue
                }
            }
            if (unkId >= 0) {
                if (unkPending >= 0) {
                    if (fuseUnk) unkPending += byteLen else { add(unkId, unkPending); unkPending = byteLen }
                } else unkPending = byteLen
            }
        }
        if (unkPending >= 0) add(unkId, unkPending)
        if (size == 0) return

        // merge_all: min-heap of (rank << 32 | pos)
        var heap = LongArray(maxOf(4, size))
        var hn = 0
        fun push(v: Long) {
            if (hn == heap.size) heap = heap.copyOf(hn * 2)
            var j = hn++
            while (j > 0) {
                val p = (j - 1) ushr 1
                if (heap[p] <= v) break
                heap[j] = heap[p]; j = p
            }
            heap[j] = v
        }
        fun pop(): Long {
            val top = heap[0]
            val last = heap[--hn]
            var j = 0
            while (true) {
                var ch = 2 * j + 1
                if (ch >= hn) break
                if (ch + 1 < hn && heap[ch + 1] < heap[ch]) ch++
                if (heap[ch] >= last) break
                heap[j] = heap[ch]; j = ch
            }
            if (hn > 0) heap[j] = last
            return top
        }
        for (p in 0 until size - 1) {
            val r = mergeRank(c[p], c[p + 1])
            if (r >= 0) push((r.toLong() shl 32) or p.toLong())
        }
        while (hn > 0) {
            val top = pop()
            val rank = (top ushr 32).toInt()
            val pos = (top and 0xFFFFFFFFL).toInt()
            if (len[pos] == 0) continue
            val nx = next[pos]
            if (nx == -1) continue
            val cur = mergeRank(c[pos], c[nx])
            val newId = mergeResult[rank]
            if (cur < 0 || mergeResult[cur] != newId) continue
            // merge pos with nx
            c[pos] = newId
            len[pos] += len[nx]
            next[pos] = next[nx]
            len[nx] = 0
            val nn = next[nx]
            if (nn > -1 && nn < size) prev[nn] = pos
            val pv = prev[pos]
            if (pv >= 0) {
                val r = mergeRank(c[pv], c[pos])
                if (r >= 0) push((r.toLong() shl 32) or pv.toLong())
            }
            val nxt = next[pos]
            if (nxt in 0 until size) {
                val r = mergeRank(c[pos], c[nxt])
                if (r >= 0) push((r.toLong() shl 32) or pos.toLong())
            }
        }
        for (p in 0 until size) if (len[p] != 0) out.add(c[p])
    }

    companion object {
        private const val META = 0x2581
        private const val HASH_MUL = -7046029254386353131L // 0x9E3779B97F4A7C15
        private const val MAGIC = 0x4B544643 // "CFTK" little-endian

        /**
         * Added tokens transformers loads with lstrip = true from tokenizer_config.json's added_tokens_decoder although the
         * tokenizer.json entry says false, by tokenizer.json sha256. mmBERT-small and mmBERT-base ship the same tokenizer.json
         * (197d4cc5...) and both configs set `<mask>` lstrip.
         */
        val TRANSFORMERS_LSTRIP: Map<String, Set<String>> = mapOf(
            "197d4cc5406ee12cc50c8b5511f2393cc32d9db321545979ce041c1199178356" to setOf("<mask>"),
        )

        /** Loads the compact file written by the tokenizer build script (the stream is read to the end, not closed). */
        fun load(input: InputStream): MmBertTokenizer {
            val bb = ByteBuffer.wrap(input.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            require(bb.int == MAGIC) { "not a CFTK tokenizer file" }
            val version = bb.int
            require(version == 1) { "unsupported CFTK version $version" }
            val sha = ByteArray(32).also { bb.get(it) }.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            val vocabSize = bb.int
            val unkId = bb.int
            val fuseUnk = bb.int != 0
            val byteFallback = bb.int != 0
            val byteIds = IntArray(256).also { bb.asIntBuffer().get(it); bb.position(bb.position() + 256 * 4) }
            val nSingle = bb.int
            val bmp = IntArray(0x10000) { -1 }
            val astralCp = IntList(64)
            val astralId = IntList(64)
            repeat(nSingle) {
                val cp = bb.int
                val id = bb.int
                if (cp < 0x10000) bmp[cp] = id else { astralCp.add(cp); astralId.add(id) }
            }
            val nMerges = bb.int
            fun ints(n: Int) = IntArray(n).also { bb.asIntBuffer().get(it); bb.position(bb.position() + n * 4) }
            val left = ints(nMerges)
            val right = ints(nMerges)
            val result = ints(nMerges)
            var bits = 4
            while ((1 shl bits) < nMerges + nMerges / 2L) bits++ // load factor <= 2/3 (2^20 slots for 580,604 merges)
            val slots = IntArray(1 shl bits)
            val shift = 64 - bits
            val mask = slots.size - 1
            for (r in 0 until nMerges) {
                val key = (left[r].toLong() shl 18) or right[r].toLong()
                var s = ((key * HASH_MUL) ushr shift).toInt()
                while (true) {
                    val e = slots[s] - 1
                    if (e < 0) { slots[s] = r + 1; break }
                    if (left[e] == left[r] && right[e] == right[r]) { slots[s] = r + 1; break } // later duplicate overrides
                    s = (s + 1) and mask
                }
            }
            val nAdded = bb.int
            val added = LinkedHashMap<String, Int>()
            repeat(nAdded) {
                val id = bb.int
                val bl = bb.int
                val b = ByteArray(bl).also { bb.get(it) }
                added[String(b, Charsets.UTF_8)] = id
            }
            require(!bb.hasRemaining()) { "trailing bytes in tokenizer file" }
            val groups = added.keys.filter { it.isNotEmpty() }.groupBy { it[0] }.toSortedMap()
            val first = groups.keys.toCharArray()
            val byFirst = groups.values.map { g -> g.sortedByDescending { it.length }.toTypedArray() }.toTypedArray()
            val idsByFirst = byFirst.map { g -> IntArray(g.size) { added.getValue(g[it]) } }.toTypedArray()
            return MmBertTokenizer(
                sha, vocabSize, unkId, fuseUnk, byteFallback, byteIds, bmp, astralCp.toArray(), astralId.toArray(),
                left, right, result, slots, shift, first, byFirst, idsByFirst, added,
                TRANSFORMERS_LSTRIP[sha].orEmpty().filterTo(HashSet()) { it in added },
            )
        }

        private fun utf8(cp: Int, b: ByteArray): Int = when {
            cp < 0x80 -> { b[0] = cp.toByte(); 1 }
            cp < 0x800 -> { b[0] = (0xC0 or (cp shr 6)).toByte(); b[1] = (0x80 or (cp and 0x3F)).toByte(); 2 }
            cp < 0x10000 -> {
                b[0] = (0xE0 or (cp shr 12)).toByte(); b[1] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                b[2] = (0x80 or (cp and 0x3F)).toByte(); 3
            }
            else -> {
                b[0] = (0xF0 or (cp shr 18)).toByte(); b[1] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                b[2] = (0x80 or ((cp shr 6) and 0x3F)).toByte(); b[3] = (0x80 or (cp and 0x3F)).toByte(); 4
            }
        }
    }
}

/** Growable int list without boxing. */
internal class IntList(capacity: Int = 16) {
    private var a = IntArray(maxOf(1, capacity))
    var size = 0
        private set

    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }

    operator fun get(i: Int): Int = a[i]

    fun toArray(): IntArray = a.copyOf(size)
}

/** Output of [MmBertEncoder.encode]: exactly `encode_items` of train_student.py for one item. */
class EncodedPost(
    /** [cls] + per sentence ([marker] + its tokens) + [sep], at most maxLen ids. */
    val ids: IntArray,
    /** Position of each sentence marker in [ids] (one per sentence that fits; sentence j of the input -> starts[j]). */
    val starts: IntArray,
    val truncated: Boolean,
    /** Length without truncation: 2 + sum(1 + tokens of each sentence). */
    val fullLen: Int,
    /** Number of input sentences. */
    val nSent: Int,
)

/**
 * Port of `sentence_token` + `encode_items` of the student training script: cls = `<bos>` (2), sep = `<eos>` (1), the sentence
 * marker `<unused0>` (7), max_len 2048 (STUDENT-01/02/03 preregs). Each sentence is tokenized on its own.
 */
class MmBertEncoder(val tokenizer: MmBertTokenizer, val maxLen: Int = 2048) {
    val clsId: Int = requireNotNull(tokenizer.addedTokenId("<bos>")) { "no <bos>" }
    val sepId: Int = requireNotNull(tokenizer.addedTokenId("<eos>")) { "no <eos>" }
    val sentId: Int = requireNotNull(tokenizer.addedTokenId("<unused0>")) { "no <unused0>" }

    fun encode(sentences: List<String>): EncodedPost {
        val toks = sentences.map { tokenizer.encode(it) }
        val ids = IntList(minOf(maxLen, 2 + toks.sumOf { 1 + it.size }))
        val starts = IntList(sentences.size)
        var trunc = false
        ids.add(clsId)
        val fullLen = 2 + toks.sumOf { 1 + it.size }
        for (t in toks) {
            if (ids.size + 1 + t.size + 1 > maxLen) {
                val room = maxLen - 1 - ids.size
                if (room >= 2) {
                    starts.add(ids.size)
                    ids.add(sentId)
                    for (k in 0 until room - 1) ids.add(t[k])
                }
                trunc = true
                break
            }
            starts.add(ids.size)
            ids.add(sentId)
            for (v in t) ids.add(v)
        }
        ids.add(sepId)
        return EncodedPost(ids.toArray(), starts.toArray(), trunc, fullLen, sentences.size)
    }
}
