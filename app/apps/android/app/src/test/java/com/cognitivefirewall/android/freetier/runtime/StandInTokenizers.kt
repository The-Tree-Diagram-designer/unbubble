package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.text.Qwen3Tokenizer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * STAND-IN tokenizer files for the end-to-end tests (the real mmBERT / Qwen3 tokenizer files are not in the repository): tiny
 * vocabularies in the REAL file formats, with the special ids the STUDENT-05 manifests name, so the runtime's loaders, checks
 * and encoders run for real. Token ids mean nothing; they are FAKE like the students behind them.
 */
object StandInTokenizers {
    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /**
     * A "CFTK" file (scripts/ondevice/build-tokenizer-bin.mjs format) for MmBertTokenizer: <pad> 0, <eos> 1, <bos> 2, <unused0> 7,
     * "▁" 10, ASCII letters / digits / a few CJK characters as single tokens, byte fallback <0xXX> = 300 + b, two merges.
     */
    fun mmbertBin(): ByteArray {
        val singles = LinkedHashMap<Int, Int>()
        singles[0x2581] = 10
        var id = 20
        for (c in ('a'..'z') + ('A'..'Z') + ('0'..'9')) singles[c.code] = id++
        for (c in "虚构的公告说镇上水车从下个月起每天只转六小时停因为河道里淤泥让位降了百分之四十标题第一二三句话") singles.putIfAbsent(c.code, id++)
        val merges = listOf(Triple(singles['t'.code]!!, singles['h'.code]!!, 200), Triple(200, singles['e'.code]!!, 201))
        val added = linkedMapOf("<pad>" to 0, "<eos>" to 1, "<bos>" to 2, "<unused0>" to 7)
        val src = "stand-in mmbert tokenizer (FAKE)".toByteArray()
        val buf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("CFTK".toByteArray()); buf.putInt(1); buf.put(MessageDigest.getInstance("SHA-256").digest(src))
        buf.putInt(600); buf.putInt(-1); buf.putInt(0); buf.putInt(1)
        for (b in 0 until 256) buf.putInt(300 + b)
        val sorted = singles.entries.sortedBy { it.key }
        buf.putInt(sorted.size); for ((cp, i) in sorted) { buf.putInt(cp); buf.putInt(i) }
        buf.putInt(merges.size); for (m in merges) buf.putInt(m.first); for (m in merges) buf.putInt(m.second); for (m in merges) buf.putInt(m.third)
        buf.putInt(added.size); for ((k, v) in added) { val b = k.toByteArray(); buf.putInt(v); buf.putInt(b.size); buf.put(b) }
        return buf.array().copyOf(buf.position())
    }

    /**
     * A Qwen3-layout tokenizer.json: the 256 byte tokens in GPT-2 order (so "\n" is 198, as in the real vocabulary), a few merges,
     * <|endoftext|> 151643, <|im_start|> 151644, <|im_end|> 151645 (the manifest's ids).
     */
    fun qwen3Json(): String {
        val chars = (0 until 256).map { Qwen3Tokenizer.BYTE_CHARS[it] }.sorted().map { String(Character.toChars(it)) }
        val vocab = LinkedHashMap<String, Int>()
        for (c in chars) vocab[c] = vocab.size
        val sp = String(Character.toChars(Qwen3Tokenizer.BYTE_CHARS[0x20]))
        val merges = listOf("t" to "h", "th" to "e", sp to "the", "i" to "n", "o" to "n")
        for ((a, b) in merges) vocab.putIfAbsent(a + b, vocab.size)
        val added = listOf("<|endoftext|>" to 151643, "<|im_start|>" to 151644, "<|im_end|>" to 151645)
        return JsonObject(mapOf(
            "added_tokens" to JsonArray(added.map { (c, i) -> JsonObject(mapOf("id" to JsonPrimitive(i), "content" to JsonPrimitive(c), "single_word" to JsonPrimitive(false), "lstrip" to JsonPrimitive(false),
                "rstrip" to JsonPrimitive(false), "normalized" to JsonPrimitive(false), "special" to JsonPrimitive(true))) }),
            "normalizer" to JsonObject(mapOf("type" to JsonPrimitive("NFC"))),
            "pre_tokenizer" to JsonObject(mapOf("type" to JsonPrimitive("Sequence"), "pretokenizers" to JsonArray(listOf(
                JsonObject(mapOf("type" to JsonPrimitive("Split"), "pattern" to JsonObject(mapOf("Regex" to JsonPrimitive(Qwen3Tokenizer.SPLIT_PATTERN))), "behavior" to JsonPrimitive("Isolated"), "invert" to JsonPrimitive(false))),
                JsonObject(mapOf("type" to JsonPrimitive("ByteLevel"), "add_prefix_space" to JsonPrimitive(false), "trim_offsets" to JsonPrimitive(false), "use_regex" to JsonPrimitive(false))))))),
            "model" to JsonObject(mapOf("type" to JsonPrimitive("BPE"), "dropout" to JsonNull, "unk_token" to JsonNull, "continuing_subword_prefix" to JsonPrimitive(""),
                "end_of_word_suffix" to JsonPrimitive(""), "fuse_unk" to JsonPrimitive(false), "byte_fallback" to JsonPrimitive(false), "ignore_merges" to JsonPrimitive(false),
                "vocab" to JsonObject(vocab.mapValues { JsonPrimitive(it.value) }), "merges" to JsonArray(merges.map { (a, b) -> JsonPrimitive("$a $b") }))),
        )).toString()
    }

    /** The compact CFQ3 file of [qwen3Json]. */
    fun qwen3Bin(): ByteArray {
        val j = qwen3Json()
        val t = Qwen3Tokenizer.fromTokenizerJson(j, sha256(j.toByteArray()))
        return ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()
    }
}
