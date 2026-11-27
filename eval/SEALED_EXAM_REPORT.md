# Unbubble — second sealed exam: report (aggregate results only)

Date: November 2026. Model: layer-1 phone model `student05-l1-base` int8 (`../model/`), law program law-program-1.18,
rulebook v3.33. **0.1 preview.** Only aggregate counts are published here. The exam posts, the
gold-standard answers and the per-post results stay private, because the exam may be reused and the posts belong to
their authors.

**In short.** Two parts plus the combined result: **1. evidence-sufficiency assessment** (post-hoc, section 2.2) precision **85%**, recall **75%**;
**2. verification-necessity assessment (consequences)** (post-hoc) precision **63%**, recall **51%**; **combined: reminders the app
shows** (pre-registered) precision **49%**, recall **41%**. The combined result is not yet at our own release bar in either language. All results on every test set, all listed in full, are in
[`ALL_RESULTS.md`](ALL_RESULTS.md).

## 1. Method

- **Sealed exam.** 2,000 public posts (Chinese and English) were set aside and kept sealed during development. No post
  was used for training, tuning or threshold setting. The model and all thresholds were frozen first; then the exam was
  opened and run **once**.
- **Units.** A post with several separate items (for example a news digest) is split by the rulebook's rule (G2.1) into
  units judged separately: 2,000 posts → **2,364 units**.
- **Gold standard (model readers, not humans).** Each unit was read independently by two AI readers that answered the
  rulebook's fact questions:
  - first reader: Claude Sonnet, for all units;
  - second reader: Gemini 3.8 Flash for 1,203 units, and Claude Opus for the other 1,161.
  
  The rule program turned each reader's answers into a verdict. Where the two readers' verdicts differed, Claude Opus
  adjudicated, citing the articles of the rulebook. The resulting verdict per unit is the gold standard.
- **Scoring: counts only.** The scorer compares the app's verdict with the gold verdict and prints only counts and
  rates; no post text is shown. Ranges in square brackets are 95% confidence intervals.

### Metrics

- **Precision**: of **all** the app's nudges, the share where the gold is a nudge too (correct / all nudges shown).
  The scorer also reports a variant that leaves out units whose gold verdict is "needs tracing"; it is listed below as
  "scorer variant" and is no longer the headline number.
- **Evidence-call precision**: of all the app's nudges, the share where the call "this claim lacks the evidence it
  needs" is right. A *severity overcall* counts as right: the claim really lacks the evidence it needs, and the rulebook
  would also nudge if the gold reader's own facts were taken with the system's consequence level; the system only rated
  the consequence higher than the gold. It is always reported **side by side** with precision, never alone.
- **Recall**: of the gold nudges, the share the app also nudged. **Level-5 recall**: the same, for gold nudges at stakes
  level 5 (danger to life, health or safety).
- **Verdict agreement**: the share of units where the app's verdict equals the gold verdict (all verdict types).

## 2. Results

| | Chinese | English | All |
|---|---|---|---|
| Gold nudges (level 4 / level 5) | 40 (28 / 12) | 116 (55 / 61) | 156 (83 / 73) |
| App nudges | 26 | 105 | 131 |
| Correct nudges | 14 | 50 | 64 |
| **Precision** (correct / all nudges) | 53.8% [35.5–71.2] (14/26) | 47.6% [38.3–57.1] (50/105) | **48.9%** [40.3–57.3] (64/131) |
| **Evidence-call precision** | 61.5% [42.5–77.6] (16/26) | 53.3% [43.8–62.6] (56/105) | **55.0%** [46.4–63.2] (72/131) |
| **Recall** | 35.0% [22.1–50.5] (14/40) | 43.1% [34.5–52.2] (50/116) | **41.0%** [33.6–49.3] (64/156) |
| Level-5 recall | 7/12 | 35/61 | 42/73 |
| Verdict agreement | 83.4% | 73.4% | |
| Precision, scorer variant (units whose gold is "needs tracing" left out) | 63.6% (14/22) | 50.5% (50/99) | 52.9% (64/121) |

Per-language intervals are Wilson intervals from the counts; the "All" precision and recall intervals are the scorer's
bootstrap over posts.

**Acceptance line: precision ≥ 80%, recall ≥ 50% and level-5 recall ≥ 60%, in each language. Not yet reached
in either language.**

### By post length (characters)

| Length | English: app nudges / correct | Chinese: app nudges / correct |
|---|---|---|
| under 500 | 12 / 10 | 12 / 4 |
| 500–2,000 | 39 / 18 | 14 / 10 |
| over 2,000 | 54 / 22 | 0 / 0 |

English precision falls steeply with length.

### 2.1 Layer 2 alone and the two-layer cascade (same exam, same scorer metrics)

Layer 2 is a second model of the same kind, trained separately, with a provisional decision; its model file is not part of
this release. The cascade passes every unit where layer 1 is not quiet to layer 2 (19.2% of units here) and takes layer 2's
verdict there.

| | Chinese | English | All |
|---|---|---|---|
| Layer 2: nudges / correct | 14 / 10 | 102 / 47 | 116 / 57 |
| Layer 2: precision | 71.4% | 46.1% | 49.1% |
| Layer 2: recall | 25.0% (10/40) | 40.5% (47/116) | 36.5% (57/156) |
| Layer 2: level-5 recall | 4/12 | 31/61 | 35/73 |
| Layer 2: evidence-call precision | 78.6% | 52.9% | 56.0% |
| Cascade: nudges / correct | 12 / 8 | 73 / 38 | 85 / 46 |
| Cascade: precision | 66.7% | 52.1% | 54.1% |
| Cascade: recall | 20.0% (8/40) | 32.8% (38/116) | 29.5% (46/156) |
| Cascade: level-5 recall | 3/12 | 28/61 | 31/73 |
| Cascade: evidence-call precision | 75.0% | 60.3% | 62.4% |

Neither reaches the acceptance line in either language. The cascade is a little more precise than layer 1 and finds fewer.

### 2.2 Post-hoc: consequence level set aside

**Post-hoc** (defined after the exam was opened). Every claim's consequence level was set to one fixed level-4 class on both
sides (the system's facts and every gold reader's facts), and the rule program decided again.

| Question | Precision | Recall | zh precision / recall | en precision / recall |
|---|---|---|---|---|
| Requires verification (nudge or source tracing) | **84.6%** [82.6–86.4] | **74.9%** [72.5–77.1] | 84.6% / 77.3% | 84.5% / 71.4% |
| "Needs checking" (nudge only) | 77.7% [71.6–83.3] | 34.3% [30.0–38.7] | 92.4% / 35.1% | 69.5% / 33.7% |

So when the consequence level is taken out, the system's reading of evidence, stance and claim type mostly agrees with the
gold; the consequence level is the main area to improve.

## 3. Diagnosis

- **The drop is not a shift in the gold standard.** Claude Sonnet re-reading the earlier gold set (GOLD-02) agrees 93%
  with that earlier gold, so the readers apply the rulebook the way they did when the earlier, better-looking numbers
  were measured.
- **False nudges are mostly severity overcalls.** Most English false nudges rate content below stakes level 4 as level 5.
- **Misses are mostly consequence underreads.** Most missed nudges rate the consequence below level 4.
- **So the main area to improve is judging the consequence level (F6a), above all in long English posts.** The rule program is not
  the problem (see section 4); the model's reading of the text is.

## 4. The rule program checked in Lean 4

The deciding part of the rule program (`../law-program/`, law-program-1.18, mode v3.33; single claim, offline) was
modelled in Lean 4 (`../lean/`). In brief:

- **Proved for all inputs** (every theorem checked by the Lean kernel; no `sorry`, no `native_decide`; only the standard
  axioms `propext` and `Quot.sound`):
  1. every input gets exactly one of the six conclusions, and the program's internal consistency check never fails;
  2. a strong scam signal always gives the scam warning and nothing else, and the scam warning only comes from a strong
     signal;
  3. stakes below level 4 never nudge, except the one sentence the rulebook itself names (an unsupported incidental
     level-5 sentence);
  4. opinion, satire, a question or no claim never nudges the main claim (exact conditions stated);
  5. adding evidence, a more checkable lead, or the author's own experience never turns "no nudge" into "nudge";
  6. raising the stakes never withdraws a nudge (offline).
- **Differential test.** The Lean model compiled to a native program and the real JS law program give byte-identical
  results on **all 12,640,320** single-claim fact combinations, and agree on 1,000,000 random posts of 1–3 claims.
- **Findings.** One real corner of the rules: moving from stakes level 4 to level 5 can make the outcome *lighter* for
  one rare, self-contradictory combination of facts (a report of someone else's report that is also the author's own
  experience). Two earlier informal claims ("opinion posts never nudge", "more evidence never causes a nudge") needed
  the preconditions the articles already state. None of this affects the offline app.

Full write-up (Chinese): `../lean/RESULTS_zh.md`.

## 5. What this means

This is the 0.1 preview. Its evidence-sufficiency assessment performs well once the
consequence level is set aside (85% / 75%, post-hoc). But of the reminders it actually shows, only about half are right
(precision 49%), a little more than half are right that the claim lacks the evidence it needs (55%), and it misses most
claims that deserve a reminder (recall 41%). Results on all other test sets: [`ALL_RESULTS.md`](ALL_RESULTS.md). We publish these numbers so that anyone can see where the approach stands. Improving the reading of the
consequence level is the main work ahead.

License of this report: CC BY 4.0 (`LICENSE` in this folder).
