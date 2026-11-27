package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.testsupport.Mismatches
import com.cognitivefirewall.android.core.testsupport.Vectors
import com.cognitivefirewall.android.core.text.TextLanguage.EN
import com.cognitivefirewall.android.core.text.TextLanguage.ZH
import java.util.regex.Pattern
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity of the claim prefilter where JS (non-`u`) regexes, java.util.regex / Android ICU and the platforms' Unicode
 * tables can read the same input differently, beyond what the vector files exercise: Latin keyword boundaries next to Han,
 * kana, Hangul, accented letters, digits, `_`, combining marks and emoji (the patterns use explicit `[^A-Za-z]` classes,
 * never `\b`); case folding (ASCII mixed case; ß, ẞ, İ, ı, ſ, the Kelvin sign, ligatures, math and full-width letters);
 * surrogates in counted classes (a 40-code-unit hashtag that splits an emoji pair, astral Han in the BMP Han ranges, lone
 * surrogates, 吗 before an emoji); full-width and other question marks and clause separators; line terminators; letters
 * and digits newer than the JDK's / device's Unicode tables (CJK ext H/J, U+9FFD-9FFF, Unicode 16 letters and digits).
 *
 * Every expected value was computed by running the TypeScript reference (Node 24.19, ICU 78.3, Unicode 17.0) on the same
 * input: claimLikeness(text, lang) and selectClaimSentences(text, lang), the positive cues whose CLAIM_CUE_PATTERNS match
 * normalizeText(text), and whether a RHETORICAL_QUESTION_PATTERNS pattern matches it. Texts are synthetic.
 */
class ClaimLikenessRegexParityTest {
    private class Case(
        val id: String,
        val lang: TextLanguage,
        val text: String,
        val likelyClaim: Boolean,
        val score: Double,
        val cues: List<String>,
        val sentences: List<String>,
        val patternCues: List<String>,
        val rhetorical: Boolean,
    )

    private val cases = listOf(
        // Han on both sides of a Latin keyword is a boundary
        Case("boundary-han-both", ZH, "疫苗always有效", true, 0.45, listOf("absolute_wording", "health_or_finance_assertion"), listOf("疫苗always有效"), listOf("absolute_wording", "health_or_finance_assertion"), false),
        // zh and en causal cue glued
        Case("boundary-han-left", ZH, "因为because疫苗有效", true, 0.45, listOf("causal_connective", "health_or_finance_assertion"), listOf("因为because疫苗有效"), listOf("causal_connective", "health_or_finance_assertion"), false),
        // kana before a Latin keyword
        Case("boundary-kana", EN, "こんにちはalways safe", true, 0.25, listOf("absolute_wording"), listOf("こんにちはalways safe"), listOf("absolute_wording"), false),
        // Hangul before a Latin keyword
        Case("boundary-hangul", EN, "안녕always safe", true, 0.25, listOf("absolute_wording"), listOf("안녕always safe"), listOf("absolute_wording"), false),
        // an accented letter is not [A-Za-z]
        Case("boundary-accent-left", EN, "\u00E9always the bridge is open", true, 0.25, listOf("absolute_wording"), listOf("\u00E9always the bridge is open"), listOf("absolute_wording"), false),
        // an accented letter after the keyword
        Case("boundary-accent-right", EN, "always\u00E9 the bridge is open", true, 0.25, listOf("absolute_wording"), listOf("always\u00E9 the bridge is open"), listOf("absolute_wording"), false),
        // NFKC composes s + U+0301 into U+015B: no keyword left
        Case("boundary-combining", EN, "always\u0301 the bridge is open", true, 0.0, emptyList(), listOf("alway\u015B the bridge is open"), emptyList(), false),
        // digits are boundaries
        Case("boundary-digit", EN, "1always the bridge is open2", true, 0.5, listOf("number_or_percent", "absolute_wording"), listOf("1always the bridge is open2"), listOf("number_or_percent", "absolute_wording"), false),
        // underscore is a boundary
        Case("boundary-underscore", EN, "_always_ the bridge is open", true, 0.25, listOf("absolute_wording"), listOf("_always_ the bridge is open"), listOf("absolute_wording"), false),
        // emoji (surrogate pairs) are boundaries
        Case("boundary-emoji", EN, "\uD83D\uDE02always\uD83D\uDE02 the bridge is open", true, 0.25, listOf("absolute_wording"), listOf("\uD83D\uDE02always\uD83D\uDE02 the bridge is open"), listOf("absolute_wording"), false),
        // normalizeText removes U+200D first
        Case("boundary-zwj", EN, "al\u200Dways the bridge is open", true, 0.25, listOf("absolute_wording"), listOf("always the bridge is open"), listOf("absolute_wording"), false),
        // ASCII upper case
        Case("case-upper", EN, "STUDIES SHOW THE BRIDGE IS SAFE", true, 0.4, listOf("attribution_or_citation"), listOf("STUDIES SHOW THE BRIDGE IS SAFE"), listOf("attribution_or_citation"), false),
        // ASCII mixed case
        Case("case-mixed", EN, "StUdIeS sHoW the bridge is safe", true, 0.4, listOf("attribution_or_citation"), listOf("StUdIeS sHoW the bridge is safe"), listOf("attribution_or_citation"), false),
        // ß never matches ss (JS i without u; ICU full case folding would)
        Case("case-sharp-s", EN, "Pre\u00DF release: the bridge reopens Friday", true, 0.0, emptyList(), listOf("Pre\u00DF release: the bridge reopens Friday"), emptyList(), false),
        // mirror of case-sharp-s with ss
        Case("case-ss", EN, "Press release: the bridge reopens Friday", true, 0.4, listOf("attribution_or_citation"), listOf("Press release: the bridge reopens Friday"), listOf("attribution_or_citation"), false),
        // U+1E9E never matches SS
        Case("case-capital-sharp-s", EN, "PRE\u1E9E RELEASE: the bridge reopens Friday", true, 0.0, emptyList(), listOf("PRE\u1E9E RELEASE: the bridge reopens Friday"), emptyList(), false),
        // ß in a finance keyword
        Case("case-sharp-s-loss", EN, "The lo\u00DF of savings is real", true, 0.2, listOf("health_or_finance_assertion"), listOf("The lo\u00DF of savings is real"), listOf("health_or_finance_assertion"), false),
        // U+0130 is not an ASCII I
        Case("case-dotted-capital-i", EN, "\u0130S IT TRUE THAT the bridge reopens?", false, 0.0, listOf("question_only"), emptyList(), emptyList(), false),
        // U+0131 is not an ASCII i
        Case("case-dotless-i", EN, "\u0131s it true that the bridge reopens?", false, 0.0, listOf("question_only"), emptyList(), emptyList(), false),
        // mirror of the two above
        Case("case-ascii-i", EN, "IS IT TRUE THAT the bridge reopens?", true, 0.0, emptyList(), listOf("IS IT TRUE THAT the bridge reopens?"), emptyList(), true),
        // NFKC folds U+017F to s
        Case("case-long-s", EN, "\u017Ftudies \u017Fhow the bridge is safe", true, 0.4, listOf("attribution_or_citation"), listOf("studies show the bridge is safe"), listOf("attribution_or_citation"), false),
        // NFKC folds the Kelvin sign to K
        Case("case-kelvin", EN, "\u212Aills 99% of germs", true, 0.5, listOf("number_or_percent", "causal_connective"), listOf("Kills 99% of germs"), listOf("number_or_percent", "causal_connective"), false),
        // NFKC unfolds the fi ligature
        Case("case-ligature", EN, "\uFB01nally the \uFB01gures show a rise", true, 0.4, listOf("attribution_or_citation"), listOf("finally the figures show a rise"), listOf("attribution_or_citation"), false),
        // NFKC folds math bold letters to ASCII
        Case("case-math-bold", EN, "\uD835\uDC1A\uD835\uDC25\uD835\uDC30\uD835\uDC1A\uD835\uDC32\uD835\uDC2C safe for kids", true, 0.25, listOf("absolute_wording"), listOf("always safe for kids"), listOf("absolute_wording"), false),
        // NFKC folds full-width letters to ASCII
        Case("case-fullwidth", EN, "ＡＬＷＡＹＳ ｓａｆｅ ｆｏｒ ｋｉｄｓ", true, 0.25, listOf("absolute_wording"), listOf("ALWAYS safe for kids"), listOf("absolute_wording"), false),
        // Greek letters next to a keyword
        Case("case-greek-sigma", EN, "\u03A3\u039F\u03A6\u0399\u0391 always wins", true, 0.25, listOf("absolute_wording"), listOf("\u03A3\u039F\u03A6\u0399\u0391 always wins"), listOf("absolute_wording"), false),
        // a 40-code-unit hashtag splits the emoji pair
        Case("surrogate-hashtag-split", EN, "#aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\uD83D\uDE02", false, 0.0, listOf("ui_chrome"), emptyList(), emptyList(), false),
        // the split hashtag travels with its claim
        Case("surrogate-hashtag-context", ZH, "塌了！#aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\uD83D\uDE02", true, 0.0, emptyList(), listOf("塌了! #aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\uD83D\uDE02"), emptyList(), false),
        // emoji inside a Weibo topic
        Case("surrogate-hashtag-weibo", ZH, "#疫苗\uD83D\uDE02安全#", false, 0.0, listOf("ui_chrome"), emptyList(), listOf("health_or_finance_assertion"), false),
        // emoji right after a handle
        Case("surrogate-handle-emoji", EN, "@lina\uD83D\uDE02 the bridge reopens Friday", true, 0.0, emptyList(), listOf("@lina\uD83D\uDE02 the bridge reopens Friday"), emptyList(), false),
        // astral Han is not in the zh handle range
        Case("surrogate-handle-ext-b", ZH, "@\uD840\uDC00\uD840\uDC01 大桥周五重新开放", true, 0.0, emptyList(), listOf("@\uD840\uDC00\uD840\uDC01 大桥周五重新开放"), emptyList(), false),
        // astral Han is not a province
        Case("surrogate-ip-ext-b", ZH, "IP属地：\uD840\uDC00\uD840\uDC01", true, 0.0, emptyList(), listOf("IP属地:\uD840\uDC00\uD840\uDC01"), emptyList(), false),
        // a lone high surrogate
        Case("surrogate-lone-high", EN, "\uD83D the bridge reopens Friday", true, 0.0, emptyList(), listOf("\uD83D the bridge reopens Friday"), emptyList(), false),
        // a lone low surrogate
        Case("surrogate-lone-low", EN, "Masks work\uDE00", true, 0.0, emptyList(), listOf("Masks work\uDE00"), emptyList(), false),
        // 吗 before an emoji ends a question
        Case("surrogate-ma-emoji", ZH, "疫苗安全是真的吗\uD83D\uDE02", true, 0.45, listOf("absolute_wording", "health_or_finance_assertion"), listOf("疫苗安全是真的吗\uD83D\uDE02"), listOf("absolute_wording", "health_or_finance_assertion"), true),
        // astral Han after 吗 is a word
        Case("surrogate-ma-ext-b", ZH, "这是真的吗\uD840\uDC00", true, 0.0, emptyList(), listOf("这是真的吗\uD840\uDC00"), emptyList(), false),
        // emoji after the question mark
        Case("surrogate-question-emoji", EN, "Is the bridge open?\uD83D\uDE02\uD83D\uDE02", false, 0.0, listOf("question_only", "symbols_only"), emptyList(), emptyList(), false),
        // NFKC folds the full-width question mark
        Case("fullwidth-question", ZH, "大桥周五重新开放？", false, 0.0, listOf("question_only"), emptyList(), emptyList(), false),
        // NFKC folds U+FE56
        Case("small-question", EN, "Is the bridge open\uFE56", false, 0.0, listOf("question_only"), emptyList(), emptyList(), false),
        // NFKC unfolds U+2047 to ??
        Case("double-question", EN, "Is the bridge open\u2047", false, 0.0, listOf("question_only"), emptyList(), emptyList(), false),
        // U+061F is not a question mark here
        Case("arabic-question", EN, "Is the bridge open\u061F", true, 0.0, emptyList(), listOf("Is the bridge open\u061F"), emptyList(), false),
        // U+203D is not a question mark here
        Case("interrobang", EN, "Is the bridge open\u203D", true, 0.0, emptyList(), listOf("Is the bridge open\u203D"), emptyList(), false),
        // full-width commas split clauses
        Case("fullwidth-clause", ZH, "说大桥都是乱传，去年冬天冷成那样，哪里暖了？", true, 0.0, listOf("question_only"), listOf("说大桥都是乱传,去年冬天冷成那样,哪里暖了?"), emptyList(), false),
        // U+3001 splits clauses
        Case("ideographic-comma-clause", ZH, "疫苗不好、对吧？", false, 0.0, listOf("question_only"), emptyList(), listOf("health_or_finance_assertion"), false),
        // NFKC folds the full-width @ and colon
        Case("fullwidth-handle", EN, "＠lina_w：the bridge reopens Friday", true, 0.0, emptyList(), listOf("@lina_w:the bridge reopens Friday"), emptyList(), false),
        // NFKC folds the full-width #
        Case("fullwidth-hashtag", ZH, "＃疫苗安全＃", false, 0.0, listOf("ui_chrome"), emptyList(), listOf("health_or_finance_assertion"), false),
        // U+2028 is a line break
        Case("line-separator", EN, "Masks work.\u2028Thanks so much!", true, 0.0, emptyList(), listOf("Masks work. Thanks so much!"), emptyList(), false),
        // U+0085 is a line break
        Case("next-line", EN, "Thanks so much\u0085Masks work", true, 0.0, emptyList(), listOf("Thanks so much Masks work"), emptyList(), false),
        // CRLF
        Case("crlf", EN, "hi\u000D\u000Athe bridge reopens Friday", true, 0.0, emptyList(), listOf("hi the bridge reopens Friday"), emptyList(), false),
        // CJK ext H (Unicode 15.0) letters
        Case("unicode-ext-h", ZH, "\uD884\uDF50\uD884\uDF51\uD884\uDF52", true, 0.0, emptyList(), listOf("\uD884\uDF50\uD884\uDF51\uD884\uDF52"), emptyList(), false),
        // U+9FFD-9FFF (Unicode 14.0) letters
        Case("unicode-9ffd", ZH, "\u9FFD\u9FFE\u9FFF", true, 0.0, emptyList(), listOf("\u9FFD\u9FFE\u9FFF"), emptyList(), false),
        // CJK ext J (Unicode 17.0) letters
        Case("unicode-ext-j", ZH, "\uD888\uDFB0\uD888\uDFB1\uD888\uDFB2", true, 0.0, emptyList(), listOf("\uD888\uDFB0\uD888\uDFB1\uD888\uDFB2"), emptyList(), false),
        // ext I letters with digits are not numbers only
        Case("unicode-ext-i-digits", ZH, "2026 \uD87A\uDFF0\uD87A\uDFF1", true, 0.25, listOf("number_or_percent"), listOf("2026 \uD87A\uDFF0\uD87A\uDFF1"), listOf("number_or_percent"), false),
        // a Unicode 16.0 letter is not a greeting token
        Case("unicode-new-letter-greeting", EN, "thanks so much \uD839\uDDD0", true, 0.0, emptyList(), listOf("thanks so much \uD839\uDDD0"), emptyList(), false),
        // Unicode 16.0 digits are numbers
        Case("unicode-new-digits", EN, "\uD803\uDD40\uD803\uDD41", false, 0.0, listOf("numbers_only"), emptyList(), emptyList(), false),
        // Arabic-Indic digits are not [0-9]
        Case("unicode-arabic-digits", EN, "\u0663\u0660\u066A of people agree", true, 0.0, emptyList(), listOf("\u0663\u0660\u066A of people agree"), emptyList(), false),
        // NFKC folds U+216B to XII
        Case("unicode-roman", EN, "\u216B people agree", true, 0.0, emptyList(), listOf("XII people agree"), emptyList(), false),
    )

    private fun patternCues(nt: String): List<String> {
        val subject = Subject(nt)
        val latinText = nt.any { isAsciiLetterCode(it.code) }
        return POSITIVE_CLAIM_CUES.filter { cue -> CLAIM_CUE_PATTERNS.getValue(cue).any { it.matches(subject, latinText) } }.map { it.wire }
    }

    private fun rhetorical(nt: String): Boolean {
        val subject = Subject(nt)
        val latinText = nt.any { isAsciiLetterCode(it.code) }
        return RHETORICAL_QUESTION_PATTERNS.any { it.matches(subject, latinText) }
    }

    @Test
    fun matchesTheTypeScriptReference() {
        val m = Mismatches()
        for (c in cases) {
            val r = claimLikeness(c.text, c.lang)
            m.expectEqual(c.id, "likelyClaim", c.likelyClaim, r.likelyClaim)
            m.expectEqual(c.id, "score", c.score, r.score)
            m.expectEqual(c.id, "cues", c.cues, r.cues.map { it.wire })
            m.expectEqual(c.id, "sentences", c.sentences, selectClaimSentences(c.text, c.lang))
            val nt = normalizeText(c.text)
            m.expectEqual(c.id, "pattern cues", c.patternCues, patternCues(nt))
            m.expectEqual(c.id, "rhetorical", c.rhetorical, rhetorical(nt))
        }
        m.assertNone("regex-flavour parity cases")
        assertEquals("case ids are unique", cases.size, cases.map { it.id }.toSet().size)
    }

    /** Mirrors that only differ in a case-folding trap: the ASCII form carries the cue, the trap form never does (as in JS). */
    @Test
    fun caseFoldingTrapsNeverMatchAsciiKeywords() {
        val byId = cases.associateBy { it.id }
        assertEquals(listOf("attribution_or_citation"), byId.getValue("case-ss").patternCues)
        assertEquals(emptyList<String>(), byId.getValue("case-sharp-s").patternCues)
        assertEquals(emptyList<String>(), byId.getValue("case-capital-sharp-s").patternCues)
        assertTrue(byId.getValue("case-ascii-i").rhetorical)
        assertFalse(byId.getValue("case-dotted-capital-i").rhetorical)
        assertFalse(byId.getValue("case-dotless-i").rhetorical)
        // Direct calls that skip normalizeText: the `i` patterns fold ASCII case only, like JS.
        val kills = CLAIM_CUE_PATTERNS.getValue(ClaimCue.CAUSAL_CONNECTIVE).first { it.ignoreCase }
        assertTrue(kills.matches(Subject("KILLS germs"), true))
        assertFalse(kills.matches(Subject("\u212AILLS germs"), true))
        val attribution = CLAIM_CUE_PATTERNS.getValue(ClaimCue.ATTRIBUTION_OR_CITATION).first { it.ignoreCase }
        assertTrue(attribution.matches(Subject("STUDIES SHOW it"), true))
        assertFalse(attribution.matches(Subject("\u017FTUDIES \u017FHOW it"), true))
        assertFalse(attribution.matches(Subject("pre\u00DF release"), true))
    }

    /**
     * Why an `i` source is lowercased and matched on an ASCII-lowered subject instead of with CASE_INSENSITIVE: a
     * Unicode-aware case-insensitive engine (the JVM's CASE_INSENSITIVE | UNICODE_CASE here; Android's ICU-backed
     * java.util.regex always folds Unicode case, and fully: sharp s matches "ss" there) reads the published patterns
     * differently from JS `i` without `u`.
     */
    @Test
    fun unicodeAwareCaseInsensitivityWouldDiverge() {
        val source = CLAIM_CUE_PATTERNS.getValue(ClaimCue.CAUSAL_CONNECTIVE).first { it.ignoreCase }.source
        val unicodeCase = Pattern.compile(javaRegexSource(source), Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        assertTrue("Unicode case folding matches the Kelvin sign", unicodeCase.matcher("\u212Aills germs").find())
        val port = CLAIM_CUE_PATTERNS.getValue(ClaimCue.CAUSAL_CONNECTIVE).first { it.ignoreCase }
        assertFalse("the port does not (JS: no match)", port.matches(Subject("\u212Aills germs"), true))
    }

    /**
     * On the JVM, CASE_INSENSITIVE without UNICODE_CASE folds ASCII only, which is the JS semantics: there the lowercased
     * form, matched on the ASCII-lowered subject, must find exactly the same matches (start and end) as the flag form, on every vector and probe input, their
     * normalized form, and upper-case / case-trap variants.
     */
    @Test
    fun lowercasedFormFindsTheSameMatchesAsAsciiCaseInsensitivity() {
        val inputs = LinkedHashSet<String>()
        fun collect(e: JsonElement, key: String?) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) -> collect(v, k) }
                is JsonArray -> e.forEach { collect(it, key) }
                is JsonPrimitive -> if (e.isString && (key == "input" || key == "text")) inputs += e.content
            }
        }
        collect(Vectors.tree("claim-likeness.v1.json"), null)
        collect(Vectors.tree("claim-likeness-probes.v1.json"), null)
        for (c in cases) inputs += c.text
        val traps = listOf("\u00DF" to "ss", "\u0130" to "i", "\u0131" to "i", "\u017F" to "s", "\u212A" to "k")
        val subjects = LinkedHashSet<String>()
        for (s in inputs) {
            val nt = normalizeText(s)
            subjects += s
            subjects += nt
            subjects += nt.uppercase()
            for ((trap, ascii) in traps) subjects += nt.replace(ascii, trap)
        }
        val patterns = (CLAIM_CUE_PATTERNS.values.flatten() + RHETORICAL_QUESTION_PATTERNS).filter { it.ignoreCase }.map { it.source } +
            (CLAIM_METADATA_PATTERNS.map { it.regex } + CLAIM_WEIGHT_IGNORED_PATTERNS).filter { it.ignoreCase }.map { it.source }
        assertTrue(patterns.size > 10)
        var compared = 0
        for (source in patterns) {
            val flag = Pattern.compile(javaRegexSource(source), Pattern.CASE_INSENSITIVE)
            val lowered = Pattern.compile(javaRegexSource(source, foldAsciiCase = true))
            for (s in subjects) {
                val masked = maskSurrogates(s)
                val a = flag.matcher(masked)
                val b = lowered.matcher(asciiLower(masked))
                while (true) {
                    val fa = a.find()
                    val fb = b.find()
                    assertEquals("same find() for one pattern", fa, fb)
                    if (!fa) break
                    assertEquals("same match start", a.start(), b.start())
                    assertEquals("same match end", a.end(), b.end())
                    compared++
                }
            }
        }
        assertTrue("the comparison found matches", compared > 1000)
    }
}
