# Model card: Unbubble layer-1 phone model (student05-l1-base, int8)

**Status: early experimental version.** On the second sealed exam it did **not** reach the project's own acceptance
line in either language (see "Results" below and `../eval/`). Use it to study the approach, not as a fact-checker.

## What it is

- **Task.** The model does not decide whether a post is true. It reads a post sentence by sentence and answers the
  *fact questions* of the Unbubble rulebook (`../law/`): is the text complete (F1), are there scam signals (F5), and for up
  to three main claims: the author's stance (F2), claim type (F3), stakes for a reader who believes it (F6a), the
  evidence shown (F7), whether a checkable lead is named (F8), personal experience (F9) and an incidental level-5
  sentence (F10), plus pointers to the sentences concerned. The verdict (nudge / no nudge / not judged / needs tracing /
  scam warning) is then computed by the deterministic law program (`../law-program/`, law-program-1.18, mode v3.33),
  not by the model.
- **Base model.** `jhu-clsp/mmBERT-base` (multilingual ModernBERT encoder, MIT License), with new output heads.
- **Size and format.** ONNX, int8 block-wise weights (ONNX Runtime MatMulNBits, 8 bits, block 32, accuracy level 4 =
  int8 activations) and int8 embedding rows; 327,614,497 bytes; max input 2,048 tokens; runs on the phone with ONNX
  Runtime, offline.
- **Languages.** Chinese and English.

## Files

| File | Where | sha256 |
|---|---|---|
| `student05-l1-base.int8b32a4.onnx` (327.6 MB) | **Not in git** (over GitHub's 100 MB file limit): a file of the GitHub Release. | `506b7574a5c4c6eaca53717412bb099570fe3c92997f9034b8e5fae1b3e47777` |
| `tokenizer.l1-base.json` | `kit/` | `197d4cc5…9178356` |
| `student-manifest-2.l1-base.json` (heads, calibration temperatures, frozen thresholds, input layout) | `kit/` | `fc93725b…fa5f2e9` |
| `text-golden-…jsonl`, `decoder-golden-…jsonl` (synthetic inputs and the expected model outputs, for checking a port) | `kit/` | see `SHA256SUMS` |

To build the app with this model: `../app/tools/dev/android/drop-in-model.sh --l1-only <folder holding the kit files and the .onnx>`
(see `../app/BUILDING.md`).

## How it was trained (plain words)

1. **Teacher labels.** Large language models acting as "teacher" readers (mainly DeepSeek) read public posts and
   answered the rulebook's fact questions for each post, following the written answering guide (`facts-schema.v2.9.4`
   in `../law-program/`).
2. **Distillation.** The small model was fine-tuned to reproduce the teachers' answers (one head per fact question,
   plus pointer heads for the claim sentences). It learns the *facts*; the verdict is left to the rule program.
3. **Data.** Public posts in Chinese and English (forums, social media, news), and the **Cofacts** community
   fact-check database (see attribution below). The training texts themselves are not published.
4. **Calibration.** Per-head temperatures and the decision thresholds below were fixed on development data **before**
   the sealed exam, and frozen.

### Cofacts attribution

Part of the Chinese training data comes from **Cofacts 真的假的** (https://cofacts.tw), the g0v community fact-check
database, used under the Cofacts Data User Agreement, with attribution as that agreement requires. Only the text body
of messages was used. Linked web pages and blocked entries were left out, and phone numbers, account numbers and
addresses were removed. The Cofacts data is not redistributed here. Cofacts' own fact-check conclusions were not used
as labels.

## Frozen decision thresholds (from the manifest)

| Rule | zh | en |
|---|---|---|
| F6a stakes: probability mass on level ≥ 4 needed to read level ≥ 4 (`t4`) | 0.75 | 0.50 |
| F6a stakes: share of level 5 within level ≥ 4 needed to read level 5 (`t5`) | 0.45 | 0.30 |
| F6a per-class level-4 floors (`f6a-class-1`) | none | health_habits 0.95, med_drugs 0.55, drop_precautions 0.70, hostility 0.95 |
| Trace threshold (`trace-1`, tau) | off | 0.55 |
| "Unsure" cutoff (`doubt-cut-1`, top probability ≤) | 0.65 | 0.65 |

F5 (scam signal) is never marked unsure. Heads are temperature-scaled (1.3 to 1.6, listed per head in the manifest).

## Results on the second sealed exam (counts only)

2,000 sealed posts → 2,364 units, never seen in training or tuning. Full method in `../eval/SEALED_EXAM_REPORT.md`.

| | zh | en | all |
|---|---|---|---|
| Gold nudges (L4 / L5) | 40 (28 / 12) | 116 (55 / 61) | 156 |
| App nudges | 26 | 105 | 131 |
| Correct nudges | 14 | 50 | 64 |
| Precision (correct / all nudges) | 53.8% [35.5–71.2] | 47.6% [38.3–57.1] | 48.9% [40.3–57.3] |
| Evidence-call precision | 61.5% [42.5–77.6] | 53.3% [43.8–62.6] | 55.0% [46.4–63.2] |
| Recall | 35.0% [22.1–50.5] | 43.1% [34.5–52.2] | 41.0% [33.6–49.3] |
| Level-5 recall | 7 / 12 | 35 / 61 | 42 / 73 |
| Verdict agreement | 83.4% | 73.4% | |

The project's acceptance line (precision ≥ 80%, recall ≥ 50%, level-5 recall ≥ 60%) is **not yet reached** in either language.
(The scorer's precision variant that leaves out units whose gold is "needs tracing" gives 63.6% / 50.5% / 52.9%.) Post-hoc, with the consequence level set aside on both sides, the system's "not to be taken at face
value" judgment reaches precision 84.6% and recall 74.9%. Results on every other test set: `../eval/ALL_RESULTS.md`.

### Note: layer 2 and the two-layer cascade

The app's code can run an optional second layer (the full edition): a second model of the same kind, trained separately, with a
provisional decision. The 0.1 preview APK does not include it, and its model file is **not part of this release**. On the same sealed exam, layer 2 alone gave 116 nudges, 57 correct (precision 49.1%,
recall 36.5%, level-5 recall 35/73, evidence-call precision 56.0%); the cascade (units where layer 1 is not quiet, 19.2%, are passed
to layer 2, whose verdict replaces layer 1's) gave 85 nudges, 46 correct (precision 54.1%, recall 29.5%, level-5 recall 31/73,
evidence-call precision 62.4%). Neither meets the acceptance line in either language. Per-language numbers and the other test sets
are in `../eval/ALL_RESULTS.md`.

## Known limitations and areas to improve

- **Reading the consequence level (F6a).** This is the main error source. Most English false nudges rate content below
  level 4 as level 5; most misses rate real level-4/5 consequences below level 4.
- **Long English posts.** English precision falls with length: under 500 characters, 10 of 12 nudges were right;
  500–2,000, 18 of 39; over 2,000, 22 of 54.
- Chinese recall is low (14 of 40 gold nudges found).
- Like any reader of text, it can be wrong about stance, satire and context that is not on the screen.

## Intended use and limits

- For research, and for the open-source Unbubble app as an early experimental build. A nudge is a prompt to ask
  "is this worth checking?", never a judgment that a post is true or false.
- Not for moderation, ranking, or deciding anything about a person.

## License

Apache License 2.0 (`LICENSE` in this folder). The base model mmBERT is under the MIT License (notice in `../NOTICE`).
