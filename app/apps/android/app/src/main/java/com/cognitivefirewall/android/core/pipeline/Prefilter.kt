package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.core.text.isJsWhitespace
import com.cognitivefirewall.android.core.text.jsTrim

/*
 * Port of the TypeScript reference prefilter wiring: the claim prefilter (a cost guard; a deny-list). Runs on already-redacted
 * text, before dedupe and the envelope, so a text that is clearly
 * not a claim (chrome, handles, stamps, greetings, pure questions, symbols, tiny fragments) is never sent. A selected sentence must occur in the redacted input (whitespace-insensitive), so the prefilter
 * can never put text on the wire that did not come out of redaction.
 */

/** Result shape of [ClaimPrefilter.claimLikeness] (no text). */
data class ClaimLikenessVerdict(val score: Double, val likelyClaim: Boolean)

interface ClaimPrefilter {
    fun claimLikeness(text: String, lang: TextLanguage): ClaimLikenessVerdict

    /** At most [max] sendable (not denied) sentences, each a substring of [text]. */
    fun selectClaimSentences(text: String, lang: TextLanguage, max: Int): List<String>
}

/** core/text's prefilter (the coordinator default). */
object TextClaimPrefilter : ClaimPrefilter {
    // Fully qualified: inside this object the bare names would resolve to these members (infinite recursion).
    override fun claimLikeness(text: String, lang: TextLanguage): ClaimLikenessVerdict =
        com.cognitivefirewall.android.core.text.claimLikeness(text, lang).let { ClaimLikenessVerdict(it.score, it.likelyClaim) }

    override fun selectClaimSentences(text: String, lang: TextLanguage, max: Int): List<String> =
        com.cognitivefirewall.android.core.text.selectClaimSentences(text, lang, max)
}

sealed interface ClaimSelection {
    class Selected(val text: String) : ClaimSelection {
        override fun toString(): String = "Selected(length=${text.length})"
    }

    class Passthrough(val text: String) : ClaimSelection {
        override fun toString(): String = "Passthrough(length=${text.length})"
    }

    data object NoClaim : ClaimSelection

    /** Literature (novels, serials, fan fiction, poetry, marked prose: core/text LiteratureText): never analysed (law
     *  v3.33 has no fiction class). Kotlin-only addition to the TS port. */
    data object Literature : ClaimSelection

    /** The prefilter threw or returned something unusable: nothing is sent (fail closed). */
    data object Failed : ClaimSelection
}

/** JS `/\s+/gu` removal (JS whitespace + line terminators). */
private fun squash(text: String): String = text.filterNot { isJsWhitespace(it.code) }

fun selectClaims(prefilter: ClaimPrefilter?, redactedText: String, lang: TextLanguage, maxSentences: Int): ClaimSelection {
    // Literature is dropped before anything else, also without a claim prefilter (the literature block is not a cost guard).
    val literature = try { com.cognitivefirewall.android.core.text.literatureLikeness(redactedText).literature } catch (_: RuntimeException) { false }
    if (literature) return ClaimSelection.Literature
    if (prefilter == null) return ClaimSelection.Passthrough(redactedText)
    val picked: List<String> = try {
        if (!prefilter.claimLikeness(redactedText, lang).likelyClaim) return ClaimSelection.NoClaim
        prefilter.selectClaimSentences(redactedText, lang, maxSentences)
    } catch (_: StackOverflowError) {
        return ClaimSelection.Failed
    } catch (_: RuntimeException) {
        return ClaimSelection.Failed
    }
    val haystack = squash(redactedText)
    var text = ""
    var count = 0
    for (candidate in picked) {
        if (count >= maxSentences) break
        val sentence = candidate.jsTrim()
        if (sentence.isEmpty() || !haystack.contains(squash(sentence))) continue
        val next = if (text.isNotEmpty()) "$text\n$sentence" else sentence
        if (next.length > MAX_ENVELOPE_TEXT_CHARS) break
        text = next
        count++
    }
    return if (text.isNotEmpty()) ClaimSelection.Selected(text) else ClaimSelection.NoClaim
}
