package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.EpistemicSignal

/*
 * The user-facing problem categories a nudge names ("the problems found"), mapped from the epistemic
 * signal CODES the device already receives (rubric v3; no contract or relay change). This file is the ONE place the
 * mapping lives: the notification, the History card and (later, with the rubric port) the per-category switches and the
 * "at least N different categories" setting all read it. Mirror of the evaluation harness's
 * PROBLEM_CATEGORY_OF_SIGNAL; `one_sided_framing` has no category of its own and counts as
 * context there too (as in the harness). Codes only: it never reads text, a topic or a stance, so
 * two texts with the same signals get the same categories whichever side they take.
 *
 * Not built here (they come with the rubric port): the category switches and "at least N categories".
 */

/** The seven categories, in display order (= TS PROBLEM_CATEGORIES). */
enum class ProblemCategory(val code: String) {
    /** Unsourced claim, unverifiable source, hearsay. */
    SOURCE("source"),
    NUMBERS("numbers"),
    /** Causal leap, overgeneralization. */
    REASONING("reasoning"),
    EMOTION("emotion"),
    CERTAINTY("certainty"),
    EXTRAORDINARY("extraordinary"),
    /** Missing context (and one-sided framing, see the file note). */
    CONTEXT("context"),
}

/** Every epistemic signal's category; total over [EpistemicSignal] (ProblemCategoriesTest). */
val PROBLEM_CATEGORY_OF_SIGNAL: Map<EpistemicSignal, ProblemCategory> = linkedMapOf(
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
    EpistemicSignal.ONE_SIDED_FRAMING to ProblemCategory.CONTEXT,
)

/** A notification names at most this many categories. */
const val MAX_SHOWN_PROBLEM_CATEGORIES: Int = 3

/**
 * Every distinct category of [signals], uncapped, in the order the signals come (the result lists the strongest first).
 * Unknown or repeated signals add nothing. This is what "at least N different problem categories" (1–4, with the
 * rubric port) must count: never [shownProblemCategories], which stops at 3. (The eval harness's TS
 * `problemCategoriesOf` is also uncapped; it returns PROBLEM_CATEGORIES order, the same set.)
 */
fun distinctProblemCategories(signals: List<EpistemicSignal>): List<ProblemCategory> {
    val out = ArrayList<ProblemCategory>()
    for (s in signals) {
        val c = PROBLEM_CATEGORY_OF_SIGNAL[s] ?: continue
        if (c !in out) out += c
    }
    return out
}

/** The categories a notification or History card names: [distinctProblemCategories], strongest first, at most [max]. */
fun shownProblemCategories(signals: List<EpistemicSignal>, max: Int = MAX_SHOWN_PROBLEM_CATEGORIES): List<ProblemCategory> =
    distinctProblemCategories(signals).take(max.coerceAtLeast(0))
