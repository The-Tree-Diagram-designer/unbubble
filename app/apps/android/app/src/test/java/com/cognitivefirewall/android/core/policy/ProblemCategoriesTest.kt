package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.wireName
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The ONE table from the v3 signal codes the device receives to the seven user-facing problem categories, and the
 * "up to 3, strongest first" selection the notification and the History card use.
 */
class ProblemCategoriesTest {
    @Test
    fun everySignalHasExactlyOneCategoryAndTheTableIsA15s() {
        assertEquals(EpistemicSignal.entries.toSet(), PROBLEM_CATEGORY_OF_SIGNAL.keys)
        val expected = mapOf(
            EpistemicSignal.UNSOURCED_CLAIM to ProblemCategory.SOURCE,
            EpistemicSignal.UNVERIFIABLE_SOURCE to ProblemCategory.SOURCE,
            EpistemicSignal.RUMOR_OR_HEARSAY to ProblemCategory.SOURCE,
            EpistemicSignal.NUMBERS_WITHOUT_CONTEXT to ProblemCategory.NUMBERS,
            EpistemicSignal.CAUSAL_LEAP to ProblemCategory.REASONING,
            EpistemicSignal.OVERGENERALIZATION to ProblemCategory.REASONING,
            EpistemicSignal.EMOTIONAL_OVER_EVIDENCE to ProblemCategory.EMOTION,
            EpistemicSignal.ABSOLUTE_CERTAINTY to ProblemCategory.CERTAINTY,
            EpistemicSignal.EXTRAORDINARY_CLAIM to ProblemCategory.EXTRAORDINARY,
            EpistemicSignal.MISSING_CONTEXT to ProblemCategory.CONTEXT,
            // There is no category of its own for one-sided framing: context (the evaluation harness reading).
            EpistemicSignal.ONE_SIDED_FRAMING to ProblemCategory.CONTEXT,
        )
        assertEquals(expected, PROBLEM_CATEGORY_OF_SIGNAL)
        // Every category is reachable, and the codes are the seven, in display order.
        assertEquals(ProblemCategory.entries.toSet(), PROBLEM_CATEGORY_OF_SIGNAL.values.toSet())
        assertEquals(listOf("source", "numbers", "reasoning", "emotion", "certainty", "extraordinary", "context"), ProblemCategory.entries.map { it.code })
    }

    /** Same table as the evaluation harness (scripts/eval/lib/v5/problems.ts), when the repository checkout is there. */
    @Test
    fun matchesTheEvaluationHarnessTable() {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var ts: File? = null
        while (dir != null && ts == null) {
            File(dir, "scripts/eval/lib/v5/problems.ts").takeIf { it.isFile }?.let { ts = it }
            dir = dir.parentFile
        }
        assumeTrue("scripts/eval/lib/v5/problems.ts not found (Android project built in isolation)", ts != null)
        val source = ts!!.readText().replace("\r\n", "\n")
        val block = source.substringAfter("export const PROBLEM_CATEGORY_OF_SIGNAL").substringBefore("});")
        val pairs = Regex("""(\w+):\s*'(\w+)'""").findAll(block).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(PROBLEM_CATEGORY_OF_SIGNAL.map { (s, c) -> s.wireName() to c.code }.toMap(), pairs)
        val order = Regex("""PROBLEM_CATEGORIES = Object\.freeze\(\[([^\]]*)\]""").find(source)!!.groupValues[1]
        assertEquals(ProblemCategory.entries.map { it.code }, Regex("""'(\w+)'""").findAll(order).map { it.groupValues[1] }.toList())
    }

    @Test
    fun upToThreeDistinctCategoriesStrongestSignalFirst() {
        assertEquals(emptyList<ProblemCategory>(), shownProblemCategories(emptyList()))
        // Two source signals count once; the order follows the signals (the relay lists the strongest first).
        assertEquals(
            listOf(ProblemCategory.REASONING, ProblemCategory.SOURCE),
            shownProblemCategories(listOf(EpistemicSignal.CAUSAL_LEAP, EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.RUMOR_OR_HEARSAY, EpistemicSignal.OVERGENERALIZATION)),
        )
        val five = listOf(
            EpistemicSignal.UNVERIFIABLE_SOURCE,
            EpistemicSignal.NUMBERS_WITHOUT_CONTEXT,
            EpistemicSignal.UNSOURCED_CLAIM,
            EpistemicSignal.ABSOLUTE_CERTAINTY,
            EpistemicSignal.EMOTIONAL_OVER_EVIDENCE,
            EpistemicSignal.MISSING_CONTEXT,
        )
        assertEquals(listOf(ProblemCategory.SOURCE, ProblemCategory.NUMBERS, ProblemCategory.CERTAINTY), shownProblemCategories(five))
        assertEquals(MAX_SHOWN_PROBLEM_CATEGORIES, shownProblemCategories(five).size)
        assertEquals(5, shownProblemCategories(five, max = 7).size)
        // Codes only: the same signals give the same categories, whatever the text or side (nothing else is an input).
        assertTrue(shownProblemCategories(listOf(EpistemicSignal.ONE_SIDED_FRAMING, EpistemicSignal.MISSING_CONTEXT)) == listOf(ProblemCategory.CONTEXT))
    }

    /** "At least N different categories" (N = 1–4, with the rubric port) counts uncapped, never the 3 shown. */
    @Test
    fun countingIsUncappedSoFourCategoriesCountAsFour() {
        val four = listOf(
            EpistemicSignal.UNSOURCED_CLAIM,
            EpistemicSignal.NUMBERS_WITHOUT_CONTEXT,
            EpistemicSignal.CAUSAL_LEAP,
            EpistemicSignal.ABSOLUTE_CERTAINTY,
            EpistemicSignal.RUMOR_OR_HEARSAY,
        )
        assertEquals(4, distinctProblemCategories(four).size)
        assertEquals(listOf(ProblemCategory.SOURCE, ProblemCategory.NUMBERS, ProblemCategory.REASONING, ProblemCategory.CERTAINTY), distinctProblemCategories(four))
        assertEquals(3, shownProblemCategories(four).size)
        assertEquals(distinctProblemCategories(four).take(3), shownProblemCategories(four))
        // All seven categories at once: seven, and the same set as the harness's uncapped problemCategoriesOf.
        val all = PROBLEM_CATEGORY_OF_SIGNAL.keys.toList()
        assertEquals(ProblemCategory.entries.toSet(), distinctProblemCategories(all).toSet())
        assertEquals(ProblemCategory.entries.size, distinctProblemCategories(all).size)
        assertEquals(emptyList<ProblemCategory>(), shownProblemCategories(four, max = 0))
    }
}
