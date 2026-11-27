package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import org.junit.Assert.*
import org.junit.Test

class PpOcrCodecTest {
    @Test fun yamlPreservesPunctuationQuotesSpaceAndUnicodeWithoutReordering() {
        val yaml = """
Global:
  model_name: test
PostProcess:
  name: CTCLabelDecode
  character_dict:
  - '!'
  - ''''
  - '"'
  - '#'
  - '\'
  - ' '
  - 　
  - 中
  - "\u6587"
  - "\U0001F600"
Other: ignored
""".trimIndent()
        assertEquals(listOf("!", "'", "\"", "#", "\\", " ", "　", "中", "文", "😀"), PaddleDictionary.parse(yaml))
        assertEquals(listOf("", "中", "文", " "), PaddleDictionary.alphabet(listOf("中", "文"), 4))
        assertEquals(listOf("", "中", "文"), PaddleDictionary.alphabet(listOf("中", "文"), 3))
    }

    @Test fun ctcCollapsesAdjacentRepeatsButKeepsRepeatsSeparatedByBlank() {
        val ids = intArrayOf(0, 1, 1, 0, 1, 2, 2, 3, 0)
        val probabilities = FloatArray(ids.size * 4) { 0.01f }
        ids.forEachIndexed { t, c -> probabilities[t * 4 + c] = 0.97f }
        val result = CtcDecoder.decode(probabilities, ids.size, listOf("", "灯", "笼", " "))
        assertEquals("灯灯笼 ", result.text)
        assertEquals(0.97f, result.confidence, 0.0001f)
        assertEquals(CtcText("", 0f), CtcDecoder.decode(floatArrayOf(0.9f, 0.1f), 1, listOf("", "a")))
    }

    @Test(expected = IllegalStateException::class) fun dictionaryMismatchIsAnError() {
        PaddleDictionary.alphabet(listOf("a"), 4)
    }
    @Test(expected = IllegalArgumentException::class) fun missingDictionaryIsAnError() {
        PaddleDictionary.parse("Global: {}")
    }
    @Test(expected = IllegalArgumentException::class) fun shapeMismatchIsAnError() {
        CtcDecoder.decode(floatArrayOf(1f), 1, listOf("", "a"))
    }
    @Test(expected = IllegalArgumentException::class) fun logitsAreNotSilentlyTreatedAsProbabilities() {
        CtcDecoder.decode(floatArrayOf(-2f, 3f), 1, listOf("", "a"))
    }
}
