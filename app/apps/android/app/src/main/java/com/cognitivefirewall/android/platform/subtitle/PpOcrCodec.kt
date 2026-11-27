package com.cognitivefirewall.android.platform.subtitle

/** The downloaded Paddle inference.yml scalar list, not a general YAML interpreter (no tags, aliases or code). */
internal object PaddleDictionary {
    fun parse(yaml: String): List<String> {
        val lines = yaml.lineSequence().toList()
        val start = lines.indexOfFirst { it.trim() == "character_dict:" }
        require(start >= 0) { "missing character_dict" }
        val indent = lines[start].takeWhile { it == ' ' }.length
        val result = mutableListOf<String>()
        for (line in lines.drop(start + 1)) {
            if (line.isBlank() && !line.trimStart(' ').startsWith("- ")) continue
            val prefix = " ".repeat(indent) + "- "
            if (!line.startsWith(prefix)) break
            result += scalar(line.substring(prefix.length))
        }
        require(result.isNotEmpty() && result.none { it.isEmpty() }) { "empty dictionary" }
        return result
    }

    private fun scalar(value: String): String {
        val s = value.trimEnd(' ', '\r')
        if (s.startsWith("'")) {
            require(s.length >= 2 && s.endsWith("'")) { "unterminated YAML scalar" }
            return s.substring(1, s.length - 1).replace("''", "'")
        }
        if (s.startsWith('"')) {
            require(s.length >= 2 && s.endsWith('"')) { "unterminated YAML scalar" }
            val out = StringBuilder()
            var i = 1
            while (i < s.length - 1) {
                val c = s[i++]
                if (c != '\\') { out.append(c); continue }
                require(i < s.length - 1)
                when (val escape = s[i++]) {
                    '\\', '"', '/' -> out.append(escape)
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'x', 'u', 'U' -> {
                        val n = when (escape) { 'x' -> 2; 'u' -> 4; else -> 8 }
                        require(i + n <= s.length - 1)
                        out.appendCodePoint(s.substring(i, i + n).toInt(16)); i += n
                    }
                    else -> error("unsupported YAML escape")
                }
            }
            return out.toString()
        }
        require(!s.startsWith('&') && !s.startsWith('*') && !s.startsWith('!')) { "unsupported YAML scalar" }
        return s.substringBefore(" #").trimEnd(' ')
    }

    /** Index 0 is CTC blank. Paddle may append an ASCII space to the embedded list; verify against the actual head. */
    fun alphabet(dictionary: List<String>, classes: Int): List<String> = when (classes) {
        dictionary.size + 1 -> listOf("") + dictionary
        dictionary.size + 2 -> listOf("") + dictionary + " "
        else -> error("CTC dictionary / output dimension mismatch")
    }
}

internal data class CtcText(val text: String, val confidence: Float)

internal object CtcDecoder {
    /** Greedy [time, class] probabilities; remove adjacent repeats BEFORE blanks, and average emitted probabilities. */
    fun decode(probabilities: FloatArray, steps: Int, alphabet: List<String>): CtcText {
        require(steps >= 0 && alphabet.size > 1 && alphabet[0].isEmpty())
        require(probabilities.size.toLong() == steps.toLong() * alphabet.size)
        val text = StringBuilder()
        var previous = -1
        var confidence = 0.0
        var count = 0
        for (t in 0 until steps) {
            val offset = t * alphabet.size
            var best = 0
            for (c in alphabet.indices) {
                val p = probabilities[offset + c]
                require(p.isFinite() && p >= 0f && p <= 1.001f) { "CTC output is not probabilities" }
                if (p > probabilities[offset + best]) best = c
            }
            if (best != 0 && best != previous) {
                text.append(alphabet[best]); confidence += probabilities[offset + best]; count++
            }
            previous = best
        }
        return CtcText(text.toString(), if (count == 0) 0f else (confidence / count).toFloat())
    }
}
