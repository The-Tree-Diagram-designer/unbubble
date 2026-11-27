# Unbubble — all evaluation results (aggregate counts only)

Date: November 2026. **0.1 preview.** This page lists every evaluation we ran on the released phone system, all of them,
on every test set we have, so that no single number has to be taken on trust. Only aggregate counts are published; the test posts,
gold answers and per-post results stay private.

**The primary result is the second sealed exam ("Exam 2").** It is the only clean, frozen final exam: the model and every threshold
were frozen first, and the exam was opened and scored once. All other sets were seen during development in some way (see the notes
per set), are small, or compare against the model's own teacher, so they are shown for context and must not be read as equal to Exam 2.

## Headline (Exam 2)

The project splits "should this claim be flagged for checking?" into two parts, evaluated separately, then combined:

- **1. Evidence-sufficiency assessment** (does a factual claim lack sufficient support and need checking; post-hoc, consequence
  level excluded, see section 3): precision **85%** (84.6%), recall **75%** (74.9%).
- **2. Verification-necessity assessment (consequences)** (if wrong, would the consequences be serious enough to warrant checking,
  i.e. at least one main claim at level 4+; post-hoc): precision **63%** (62.5%, CI 58.1–66.9), recall **51%** (50.6%, 46.7–54.8);
  Chinese 65% / 61%, English 59% / 40%; level 5 only: precision 38%, recall 46%. On units both sides read as factual claims: 70% / 54%.
- **Combined: the reminders the app actually shows** (both parts must be right; the pre-registered metric): precision **49%** (64 of 131 reminders correct), recall
  **41%** (64 of 156 gold reminders found).
- Our own release bar (precision ≥ 80%, recall ≥ 50%, level-5 recall ≥ 60% in each language) is **not yet reached in either language.**
  The main area to improve is judging how serious a claim's consequences would be (stakes level), above all in long English posts.

## 1. Systems and metrics

- **Layer 1**: the released phone model (`../model/`, student05-l1-base int8) at its frozen decision thresholds (decision v2), read
  the way the phone reads it (thresholds → per-class floors → trace rule → the "unsure" rule doubt-cut-1 → law program
  law-program-1.18, rulebook v3.33). This is what the app runs by default.
- **Layer 2**: a second model of the same kind, trained separately; its decision is provisional and its model file is **not part
  of this release** (the app can load a second layer on demand). Shown alone for comparison.
- **Cascade** (FWD-1): layer 1 reads every unit; units where layer 1 is not quiet (reminder, needs tracing, scam) are passed to
  layer 2, whose verdict replaces layer 1's. It can remove or change layer-1 reminders but never add one where layer 1 was quiet.
- **Units**: a post with several unrelated items is split into units (rulebook G2.1). Counts are unweighted, one per unit.
- **Gold nudges (L4/L5)**: units where the gold verdict is a reminder, split by stakes level 4 / level 5.
- **Precision** = correct reminders / **all** reminders shown (a reminder is correct when the gold is a reminder too).
  Earlier reports used a scorer variant that leaves out units whose gold is "needs tracing"; that variant is listed in the Exam 2
  report only.
- **Recall** = correct reminders / gold reminders. **Level-5 recall**: the same for gold reminders at stakes level 5.
- **Evidence-call precision**: of all reminders, the share where "this sentence lacks the evidence it needs" is
  right. A false reminder counts as a correct evidence call (a *severity overcall*) only if **every** gold reader's own facts, with
  the consequence level replaced by the system's, also give a reminder under the rule program. Always shown next to precision.
- **Verdict agreement**: share of units whose verdict (all six kinds) equals the gold.
- **95% intervals**: Wilson score intervals from the counts, except † = the exam scorer's bootstrap over posts. Small samples give
  wide intervals; with 2–10 reminders a percentage means little.

## 2. Master table

| Set | Lang | System | Units | Gold nudges (L4/L5) | System nudges | Correct | Precision (correct / all reminders) [95%] | Recall [95%] | Level-5 recall | Evidence-call precision [95%] | Verdict agreement |
|---|---|---|---|---|---|---|---|---|---|---|---|
| **Exam 2 (primary)** | zh | Layer 1 | – | 40 (28/12) | 26 | 14 | 53.8% (14/26) [35.5–71.2] | 35.0% (14/40) [22.1–50.5] | 7/12 | 61.5% (16/26) [42.5–77.6] | 83.4 |
| **Exam 2 (primary)** | en | Layer 1 | – | 116 (55/61) | 105 | 50 | 47.6% (50/105) [38.3–57.1] | 43.1% (50/116) [34.5–52.2] | 35/61 | 53.3% (56/105) [43.8–62.6] | 73.4 |
| **Exam 2 (primary)** | all | Layer 1 | 2,364 | 156 (83/73) | 131 | 64 | 48.9% (64/131) [40.3–57.3]† | 41.0% (64/156) [33.6–49.3]† | 42/73 | 55.0% (72/131) [46.4–63.2] | – |
| **Exam 2 (primary)** | zh | Layer 2 | – | 40 (28/12) | 14 | 10 | 71.4% (10/14) [45.4–88.3] | 25.0% (10/40) [14.2–40.2] | 4/12 | 78.6% (11/14) [52.4–92.4] | – |
| **Exam 2 (primary)** | en | Layer 2 | – | 116 (55/61) | 102 | 47 | 46.1% (47/102) [36.7–55.7] | 40.5% (47/116) [32.0–49.6] | 31/61 | 52.9% (54/102) [43.3–62.3] | – |
| **Exam 2 (primary)** | all | Layer 2 | 2,364 | 156 (83/73) | 116 | 57 | 49.1% (57/116) [40.2–58.1] | 36.5% (57/156) [29.4–44.3] | 35/73 | 56.0% (65/116) [46.9–64.7] | – |
| **Exam 2 (primary)** | zh | Cascade | – | 40 (28/12) | 12 | 8 | 66.7% (8/12) [39.1–86.2] | 20.0% (8/40) [10.5–34.8] | 3/12 | 75.0% (9/12) [46.8–91.1] | – |
| **Exam 2 (primary)** | en | Cascade | – | 116 (55/61) | 73 | 38 | 52.1% (38/73) [40.8–63.1] | 32.8% (38/116) [24.9–41.7] | 28/61 | 60.3% (44/73) [48.8–70.7] | – |
| **Exam 2 (primary)** | all | Cascade | 2,364 | 156 (83/73) | 85 | 46 | 54.1% (46/85) [43.6–64.3] | 29.5% (46/156) [22.9–37.1] | 31/73 | 62.4% (53/85) [51.7–71.9] | – |
| GOLD-01 B | zh | Layer 1 | 191 | 18 (12/6) | 11 | 9 | 81.8% (9/11) [52.3–94.9] | 50.0% (9/18) [29.0–71.0] | 5/6 | 81.8% (9/11) [52.3–94.9] | 81.2 |
| GOLD-01 B | en | Layer 1 | 145 | 16 (7/9) | 8 | 6 | 75.0% (6/8) [40.9–92.8] | 37.5% (6/16) [18.5–61.4] | 6/9 | 75.0% (6/8) [40.9–92.8] | 68.3 |
| GOLD-01 B | all | Layer 1 | 336 | 34 (19/15) | 19 | 15 | 78.9% (15/19) [56.7–91.5] | 44.1% (15/34) [28.9–60.6] | 11/15 | 78.9% (15/19) [56.7–91.5] | 75.6 |
| GOLD-01 B | zh | Layer 2 | 191 | 18 (12/6) | 2 | 2 | 100.0% (2/2) [34.2–100.0] | 11.1% (2/18) [3.1–32.8] | 1/6 | 100.0% (2/2) [34.2–100.0] | 77.0 |
| GOLD-01 B | en | Layer 2 | 145 | 16 (7/9) | 6 | 6 | 100.0% (6/6) [61.0–100.0] | 37.5% (6/16) [18.5–61.4] | 5/9 | 100.0% (6/6) [61.0–100.0] | 67.6 |
| GOLD-01 B | all | Layer 2 | 336 | 34 (19/15) | 8 | 8 | 100.0% (8/8) [67.6–100.0] | 23.5% (8/34) [12.4–40.0] | 6/15 | 100.0% (8/8) [67.6–100.0] | 72.9 |
| GOLD-01 B | zh | Cascade | 191 | 18 (12/6) | 2 | 2 | 100.0% (2/2) [34.2–100.0] | 11.1% (2/18) [3.1–32.8] | 1/6 | 100.0% (2/2) [34.2–100.0] | 78.5 |
| GOLD-01 B | en | Cascade | 145 | 16 (7/9) | 5 | 5 | 100.0% (5/5) [56.5–100.0] | 31.3% (5/16) [14.2–55.6] | 5/9 | 100.0% (5/5) [56.5–100.0] | 69.0 |
| GOLD-01 B | all | Cascade | 336 | 34 (19/15) | 7 | 7 | 100.0% (7/7) [64.6–100.0] | 20.6% (7/34) [10.3–36.8] | 6/15 | 100.0% (7/7) [64.6–100.0] | 74.4 |
| GOLD-02b | en | Layer 1 | 300 | 23 (19/4) | 13 | 9 | 69.2% (9/13) [42.4–87.3] | 39.1% (9/23) [22.2–59.2] | 3/4 | 92.3% (12/13) [66.7–98.6] | 88.0 |
| GOLD-02b | en | Layer 2 | 300 | 23 (19/4) | 11 | 7 | 63.6% (7/11) [35.4–84.8] | 30.4% (7/23) [15.6–50.9] | 2/4 | 81.8% (9/11) [52.3–94.9] | 87.7 |
| GOLD-02b | en | Cascade | 300 | 23 (19/4) | 8 | 6 | 75.0% (6/8) [40.9–92.8] | 26.1% (6/23) [12.6–46.5] | 2/4 | 100.0% (8/8) [67.6–100.0] | 88.0 |
| GOLD-02 v1 | zh | Layer 1 | 160 | 9 (8/1) | 4 | 4 | 100.0% (4/4) [51.0–100.0] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (4/4) [51.0–100.0] | 86.9 |
| GOLD-02 v1 | en | Layer 1 | 235 | 0 (0/0) | 0 | 0 | – | – | – | – | 87.7 |
| GOLD-02 v1 | all | Layer 1 | 395 | 9 (8/1) | 4 | 4 | 100.0% (4/4) [51.0–100.0] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (4/4) [51.0–100.0] | 87.3 |
| GOLD-02 v1 | zh | Layer 2 | 160 | 9 (8/1) | 5 | 4 | 80.0% (4/5) [37.5–96.4] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (5/5) [56.5–100.0] | 86.9 |
| GOLD-02 v1 | en | Layer 2 | 235 | 0 (0/0) | 0 | 0 | – | – | – | – | 88.9 |
| GOLD-02 v1 | all | Layer 2 | 395 | 9 (8/1) | 5 | 4 | 80.0% (4/5) [37.5–96.4] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (5/5) [56.5–100.0] | 88.1 |
| GOLD-02 v1 | zh | Cascade | 160 | 9 (8/1) | 4 | 4 | 100.0% (4/4) [51.0–100.0] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (4/4) [51.0–100.0] | 87.5 |
| GOLD-02 v1 | en | Cascade | 235 | 0 (0/0) | 0 | 0 | – | – | – | – | 88.5 |
| GOLD-02 v1 | all | Cascade | 395 | 9 (8/1) | 4 | 4 | 100.0% (4/4) [51.0–100.0] | 44.4% (4/9) [18.9–73.3] | 0/1 | 100.0% (4/4) [51.0–100.0] | 88.1 |
| GOLD-01 A | zh | Layer 1 | 194 | 21 (12/9) | 16 | 13 | 81.3% (13/16) [57.0–93.4] | 61.9% (13/21) [40.9–79.3] | 8/9 | 100.0% (16/16) [80.6–100.0] | 80.9 |
| GOLD-01 A | en | Layer 1 | 150 | 17 (9/8) | 7 | 5 | 71.4% (5/7) [35.9–91.8] | 29.4% (5/17) [13.3–53.1] | 4/8 | 71.4% (5/7) [35.9–91.8] | 68.7 |
| GOLD-01 A | all | Layer 1 | 344 | 38 (21/17) | 23 | 18 | 78.3% (18/23) [58.1–90.3] | 47.4% (18/38) [32.5–62.7] | 12/17 | 91.3% (21/23) [73.2–97.6] | 75.6 |
| GOLD-01 A | zh | Layer 2 | 194 | 21 (12/9) | 10 | 9 | 90.0% (9/10) [59.6–98.2] | 42.9% (9/21) [24.5–63.4] | 4/9 | 100.0% (10/10) [72.3–100.0] | 79.9 |
| GOLD-01 A | en | Layer 2 | 150 | 17 (9/8) | 6 | 5 | 83.3% (5/6) [43.6–97.0] | 29.4% (5/17) [13.3–53.1] | 3/8 | 83.3% (5/6) [43.6–97.0] | 66.7 |
| GOLD-01 A | all | Layer 2 | 344 | 38 (21/17) | 16 | 14 | 87.5% (14/16) [64.0–96.5] | 36.8% (14/38) [23.4–52.7] | 7/17 | 93.8% (15/16) [71.7–98.9] | 74.1 |
| GOLD-01 A | zh | Cascade | 194 | 21 (12/9) | 10 | 9 | 90.0% (9/10) [59.6–98.2] | 42.9% (9/21) [24.5–63.4] | 4/9 | 100.0% (10/10) [72.3–100.0] | 80.4 |
| GOLD-01 A | en | Cascade | 150 | 17 (9/8) | 5 | 4 | 80.0% (4/5) [37.5–96.4] | 23.5% (4/17) [9.6–47.3] | 3/8 | 80.0% (4/5) [37.5–96.4] | 68.7 |
| GOLD-01 A | all | Cascade | 344 | 38 (21/17) | 15 | 13 | 86.7% (13/15) [62.1–96.3] | 34.2% (13/38) [21.2–50.1] | 7/17 | 93.3% (14/15) [70.2–98.8] | 75.3 |
| GOLD-01 A+B | zh | Layer 1 | 385 | 39 (24/15) | 27 | 22 | 81.5% (22/27) [63.3–91.8] | 56.4% (22/39) [41.0–70.7] | 13/15 | 92.6% (25/27) [76.6–97.9] | 81.0 |
| GOLD-01 A+B | en | Layer 1 | 295 | 33 (16/17) | 15 | 11 | 73.3% (11/15) [48.0–89.1] | 33.3% (11/33) [19.8–50.4] | 10/17 | 73.3% (11/15) [48.0–89.1] | 68.5 |
| GOLD-01 A+B | all | Layer 1 | 680 | 72 (40/32) | 42 | 33 | 78.6% (33/42) [64.1–88.3] | 45.8% (33/72) [34.8–57.3] | 23/32 | 85.7% (36/42) [72.2–93.3] | 75.6 |
| GOLD-01 A+B | zh | Layer 2 | 385 | 39 (24/15) | 12 | 11 | 91.7% (11/12) [64.6–98.5] | 28.2% (11/39) [16.5–43.8] | 5/15 | 100.0% (12/12) [75.8–100.0] | 78.4 |
| GOLD-01 A+B | en | Layer 2 | 295 | 33 (16/17) | 12 | 11 | 91.7% (11/12) [64.6–98.5] | 33.3% (11/33) [19.8–50.4] | 8/17 | 91.7% (11/12) [64.6–98.5] | 67.1 |
| GOLD-01 A+B | all | Layer 2 | 680 | 72 (40/32) | 24 | 22 | 91.7% (22/24) [74.2–97.7] | 30.6% (22/72) [21.1–41.9] | 13/32 | 95.8% (23/24) [79.8–99.3] | 73.5 |
| GOLD-01 A+B | zh | Cascade | 385 | 39 (24/15) | 12 | 11 | 91.7% (11/12) [64.6–98.5] | 28.2% (11/39) [16.5–43.8] | 5/15 | 100.0% (12/12) [75.8–100.0] | 79.5 |
| GOLD-01 A+B | en | Cascade | 295 | 33 (16/17) | 10 | 9 | 90.0% (9/10) [59.6–98.2] | 27.3% (9/33) [15.1–44.2] | 8/17 | 90.0% (9/10) [59.6–98.2] | 68.8 |
| GOLD-01 A+B | all | Cascade | 680 | 72 (40/32) | 22 | 20 | 90.9% (20/22) [72.2–97.5] | 27.8% (20/72) [18.8–39.1] | 13/32 | 95.5% (21/22) [78.2–99.2] | 74.9 |
| Dev set vs teacher\* | zh | Layer 1 | 1,225 | 215 (101/114) | 128 | 100 | 78.1% (100/128) [70.2–84.4] | 46.5% (100/215) [40.0–53.2] | 73/114 | not computed | 76.9 |
| Dev set vs teacher\* | en | Layer 1 | 902 | 88 (64/24) | 37 | 28 | 75.7% (28/37) [59.9–86.6] | 31.8% (28/88) [23.0–42.1] | 15/24 | not computed | 80.4 |
| Dev set vs teacher\* | all | Layer 1 | 2,127 | 303 (165/138) | 165 | 128 | 77.6% (128/165) [70.6–83.3] | 42.2% (128/303) [36.8–47.9] | 88/138 | not computed | – |
| Dev set vs teacher\* | zh | Layer 2 | 1,225 | 215 (101/114) | 109 | 91 | 83.5% (91/109) [75.4–89.3] | 42.3% (91/215) [35.9–49.0] | 62/114 | not computed | 76.4 |
| Dev set vs teacher\* | en | Layer 2 | 902 | 88 (64/24) | 43 | 35 | 81.4% (35/43) [67.4–90.3] | 39.8% (35/88) [30.2–50.2] | 16/24 | not computed | 84.2 |
| Dev set vs teacher\* | all | Layer 2 | 2,127 | 303 (165/138) | 152 | 126 | 82.9% (126/152) [76.1–88.0] | 41.6% (126/303) [36.2–47.2] | 78/138 | not computed | – |
| Dev set vs teacher\* | zh | Cascade | 1,225 | 215 (101/114) | 92 | 79 | 85.9% (79/92) [77.3–91.5] | 36.7% (79/215) [30.6–43.4] | 60/114 | not computed | 75.7 |
| Dev set vs teacher\* | en | Cascade | 902 | 88 (64/24) | 27 | 26 | 96.3% (26/27) [81.7–99.3] | 29.5% (26/88) [21.0–39.8] | 14/24 | not computed | 82.7 |
| Dev set vs teacher\* | all | Cascade | 2,127 | 303 (165/138) | 119 | 105 | 88.2% (105/119) [81.2–92.9] | 34.7% (105/303) [29.5–40.2] | 74/138 | not computed | – |

"–": not defined (no reminders or no gold reminders) or not published (Exam 2 per-language unit counts; verdict agreement for layer 2
and the cascade on Exam 2). \* Dev set: **agreement with the teacher (DeepSeek), not correctness** — see section 5.

## 3. Exam 2: post-hoc consequence-neutral analysis

**Post-hoc**: this analysis was defined after the exam was opened, to separate two skills. Every claim's consequence level was set
to one fixed level-4 class **on both sides** (the system's facts and every gold reader's facts), and the rule program decided again.
What is left measures whether the system reads the evidence, stance and claim type the way the gold does.

| Question | Precision | Recall | zh precision / recall | en precision / recall |
|---|---|---|---|---|
| Requires verification (reminder or source tracing) | **84.6%** [82.6–86.4] | **74.9%** [72.5–77.1] | 84.6% / 77.3% | 84.5% / 71.4% |
| "Needs checking" (reminder only) | 77.7% [71.6–83.3] | 34.3% [30.0–38.7] | 92.4% / 35.1% | 69.5% / 33.7% |

Read together with the master table: once the consequence level is set aside, most of the system's judgments about evidence agree
with the gold; most of the drop to 49% / 41% comes from reading the consequence level.

## 4. Exam 2: more detail

- **Cascade**: 19.2% of units were passed to layer 2.
- **By unit length (layer 1, reminders / correct)**: English: under 500 characters 12 / 10, 500–2,000 39 / 18, over 2,000 54 / 22.
  Chinese: under 500 12 / 4, 500–2,000 14 / 10, over 2,000 0 / 0. English precision falls steeply with length.
- **Acceptance line** (precision ≥ 80%, recall ≥ 50%, level-5 recall ≥ 60%, each language): not yet reached in either language, by
  layer 1, layer 2 or the cascade.
- Full method and diagnosis: [`SEALED_EXAM_REPORT.md`](SEALED_EXAM_REPORT.md).

## 5. How each gold set was made, and its caveats

None of the gold answers are human labels. Every set uses AI readers that answer the rulebook's fact questions; the rule program turns
their answers into verdicts; disagreements are settled by an adjudicating model citing the rulebook.

- **Exam 2 (primary)** — 2,000 public posts → 2,364 units, sealed during development and used for nothing else. Readers: Claude
  Sonnet for all units, plus Gemini 3.8 Flash (1,203 units) or Claude Opus (1,161); Claude Opus adjudicated disagreements. Model and
  thresholds frozen before opening; scored once. Caveat: model readers, not humans; per-language unit counts are not published.
- **GOLD-01** — 687 units (680 decided and scored: zh 385, en 295) drawn as a stratified sample (posts flagged by earlier systems
  oversampled, so reminders are more common than in a normal feed; counts here are unweighted). Readers: Claude Opus, Claude Sonnet
  and an open Qwen model, on an older answering guide (facts prompt 2.8); Claude Opus adjudicated. Split in two halves:
  - **A half**: used during design (thresholds and design choices were looked at against it) → optimistic.
  - **B half**: the held-out half (units seen during design removed), but it has been scored in earlier preview runs, so it is not a
    clean exam either.
  - Labels come from the training runs (GPU), not from the phone's int8 file; an earlier check found that the phone file changes at most
    one English layer-1 reminder on this set and no layer-2 verdict (checked with the earlier layer-1 decision). Evidence-call checks use the facts of all three readers.
- **GOLD-02 v1** — 395 units (zh 160, en 235). Readers: DeepSeek and Gemini (gemini-4-neon) on answering guide v2.9.4; 39
  disagreements adjudicated by Claude Sonnet 5.5, blind to every model's predictions (it sided with DeepSeek 27 times, Gemini 11).
  Only **9 gold reminders, all Chinese (1 at level 5)**; English has none, so English precision and recall are undefined.
  **DeepSeek is also layer 1's teacher**, so this gold may favour the model. Marked evaluation-only (never used for training, thresholds
  or calibration), but previewed during development.
- **GOLD-02b** — 300 English units, 23 gold reminders (4 at level 5); same readers and adjudicator (28 adjudicated: Gemini 17,
  DeepSeek 10, neither 1). Same teacher caveat; small.
- **Dev set vs teacher** — the development data (dev + supplementary dev: zh 1,225 units, en 902) scored against **DeepSeek, the
  teacher whose answers the model was trained to imitate**. This is **agreement with the teacher, not correctness**, and it is
  in-sample for tuning: the decision thresholds were chosen on it (the Chinese t4 = 0.75 of decision v2 was picked on this set). The
  cascade's Chinese dev numbers were computed with the earlier Chinese layer-1 threshold (t4 0.85) and not recomputed for v2 (English
  is unchanged). Evidence-call precision is not computed here: there are no independent reader facts.

## 6. Reproducing

Exam 2 aggregates come from the frozen scorers (the same metrics for layer 1, layer 2 and the cascade). GOLD-01 / GOLD-02 were
rescored with the same per-unit logic (phone reading with the "unsure" rule, ceiling metrics, the evidence-call check with every stored
reader fact set). The scorers, gold sets and posts are not published.

License of this page: CC BY 4.0 (`LICENSE` in this folder).
