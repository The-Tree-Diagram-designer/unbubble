# law-lean — Lean 4 pilot for the law program

> **Public edition.** This folder is a copy of the Lean pilot. Changes for publication only: the
> differential-test scripts in `diff/` load the JS law program from `../law-program/` of this repository (override with
> `LAW_PROGRAM_DIR`), and comments and docs were edited (local paths replaced by repository-relative ones, internal
> notes removed). No Lean definition, theorem or proof was changed. Licence: Apache-2.0 (see `LICENSE`).

A standalone pilot: a Lean 4 model of the
**decision part only** of law-program v3.33 (facts in, conclusion out; no reason texts,
no article citations), kept beside the real programs, used to

1. prove properties over all inputs (see "Theorems" below), and
2. be compiled to native executables and compared, input by input, with the JS law
   program: the whole offline single-claim space (12,640,320 inputs), every single claim
   × trace results (164,324,160 inputs), multi-claim posts and the app's doubt rule.

It does **not** model the natural-language law text (`../law/CODE_zh.md`, v3.33), and it
does not replace the JS reference program or the Kotlin port. The model only describes the
existing rules; a corner it finds is reported as a known issue, not turned into a rule
change.

Status: **the whole decision procedure of mode v3.33 is modelled**
— one claim (`decideClaim`), trace results (`decideClaimT`), several claims (MULTI-1,
`decidePost` / `mergePost`) and the doubt layer as the app uses it (doubt-cut-1 +
`decideUnsure`, `decideApp`) — every part compared with the JS program (all identical, see
below), and 9 theorem files kernel-checked by a plain `lake build`
(no `sorry`, no `native_decide`; axioms only `propext`, `Quot.sound`). Plain-Chinese
summary of the results: `RESULTS_zh.md`. Not modelled: `decideRuns` (the 3-run labelling
doubt layer), context-only replies (CTX-1), F6 step-two items, rule switches, other modes,
claim splitting, reason texts.

## Theorems (`LawLean/Theorems/`, all imported by `LawLean.lean`)

| File | Main theorems |
|---|---|
| `total.lean` | `total`, `guard_holds` (the JS 432 guard holds for every input), `all_length`, `all_count` |
| `opinion.lean` | opinions never nudge the main claim; the only opinion-post nudge is the incidental level-5 sentence |
| `scam.lean` | `strong_scam_warning`, `scamWarning_iff_strong`, `levels_0_3_never_nudge`, `nudge_is_at_least_level_4` |
| `evidence.lean` | `evidence_never_creates_nudge` (G1.3 grade, lead checkability), counterexamples inside grade L |
| `stakes.lean` | `nudge_monotone_in_stakes`, `severity_not_monotone`, `trace_drop_iff` (the 4 → 5 corner, offline) |
| `readable.lean` | `not_yes_never_nudges`: F1 ≠ yes ⇒ no nudge (incidental sentence included) |
| `multi.lean` | `post_verdict_perm` (order independence), `post_nudge_iff`, `post_nudge_mono` (adding claims keeps a nudge), `post_single`, `record_order_matters` |
| `trace.lean` | `mainFact_trace` (G2.14 resolution), `trace_keeps_nudge`, `support_never_creates_nudge`, `nudge_monotone_in_stakes_trace`, `trace_corner_iff` (exactly 792 per pair), `trace_corner_example` |
| `doubt.lean` | `strong_never_weakened`, `unsure_nudge_reading` (a doubt-rule nudge is a nudge of the given answer, or — level-5 exception only — of a reading changing only doubted facts), `unsure_nudge_below_exception`, `f5_doubt_would_weaken` |

## Toolchain

- elan 4.4.0 (installed with the official `elan-init.sh`, `--no-modify-path`) in `~/.elan`.
- Lean 4.36.0 (`leanprover/lean4:v4.36.0`, pinned in `lean-toolchain`), Lake 5.0.0.
- No dependencies: no Mathlib, no Batteries. Core Lean only.

elan did not edit any shell profile, so put it on `PATH` in each shell first:

```bash
export PATH="$HOME/.elan/bin:$PATH"
```

## Build and run

```bash
cd lean
export PATH="$HOME/.elan/bin:$PATH"
export LEAN_NUM_THREADS=6        # optional: limit the number of threads
lake build                       # library LawLean + executables lawlean, enumerate (default targets)
lake exe lawlean                 # or ./.lake/build/bin/lawlean
```

Expected output: `law-lean pilot: hello, world! (Lean 4.36.0)`.

## The model (`LawLean/Facts.lean`, `LawLean/Model.lean`)

- **Input** `Facts`: F1 F2 F3 F5 F6a F7 F8 F9 (inductive types, constructors in the order
  of facts-schema.v2.9.4) and `f10 : Option F10` (`none` = not asked). Option counts
  4 · 8 · 5 · 3 · 19 · 11 · 6 · 3 · 7 = 12,640,320. Each type has an `Enum` instance (the
  list of all values in schema order, with kernel-checked completeness and no-duplicate
  proofs), so `∀ x : T, …` over a fact type is decidable. `Facts.all` is the fixed
  enumeration order, with theorems `Facts.mem_all` (every input is listed) and
  `Facts.nodup_all` (exactly once).
- **Stakes** `F6a.level`: the levels of each impact's F6 items (column `level_v324`) and
  the JS resolution rule (one shared level, else the lowest: `extra_care` → 1, `nothing`
  → 0; `none_fits` → `none` = JS null). `F6a.level_table` writes the table out and checks
  it. `F6a.exceptionL5` = level 5 and an exception impact; `exceptionL5_iff_level5`: on
  this space that is exactly level 5.
- **Decision** `decideClaim : Facts → Decision`: total, structurally simple, mirroring
  `decide(facts, { law: 'v3.33' })` → `decideOne` of law-program-1.18 branch by branch,
  with the JS line and the cited article on every branch. It returns `verdict`,
  `main_fact_verdict`, `fact_verdict`, `scam_verdict`, `nudge_scope`, `trace_scope`,
  `incidental.status`, `stakes.level`, `stakes.exception_l5`, the six `trace` flags that
  decide or record the conclusion, and the statuses of conditions ①–⑤. Reason texts,
  citations and flags are not modelled.

## Comparing with the JS law program (`lake exe enumerate`, `diff/enum-js.mjs`)

Both print the same bytes: one line per (F1, F2, F3, F5, F7, F8, F9, F10) combination
(665,280 lines), each the codes of its 19 F6a values, then `\n`. **Fixed order**: nested
loops F1 › F2 › F3 › F5 › F7 › F8 › F9 › F10 › F6a (F6a innermost), each fact in schema
order, F10 "not asked" first. Input index
`i = ((((((((F1·8 + F2)·5 + F3)·3 + F5)·11 + F7)·6 + F8)·3 + F9)·7 + F10)·19 + F6a)`
(positions in the order).

```bash
export PATH="$HOME/.elan/bin:$PATH" LEAN_NUM_THREADS=6
lake build
./.lake/build/bin/enumerate > lean.txt          # or: lake exe enumerate > lean.txt   (~3 s)
node diff/enum-js.mjs        > js.txt           # real JS law program, read-only        (~21 s)
cmp lean.txt js.txt && shasum -a 256 lean.txt js.txt
```

Options (both programs): `--fields full|verdict` (10 characters per input, the default,
127,068,480 bytes; or the verdict letter only, 13,305,600 bytes), `--rows N` (first N
lines), `--at I,J,…` (one line per input index: `I <facts JSON> <code>`, for locating a
difference). stderr: a `summary inputs=… rows=… nudge=… …` line that is the same on both
sides, plus `lean: guard_failures=…` (inputs where the JS guard of JS 432 would throw)
and `js: throws=… unexpected=…`. `enum-js.mjs` loads the program as
`../law-program/law-program.mjs` of this repository (override with `$LAW_PROGRAM_DIR`), refuses any
version but law-program-1.18, prints the sha256 of the program and option file, and
refuses to run if the option order differs from the Lean order.

The code of one input (`LawLean/Code.lean`, same table in `enum-js.mjs`):

| pos | field | characters |
|---|---|---|
| 1 | `verdict` | `n` nudge, `x` no_nudge, `j` not_judged, `t` needs_trace, `w` scam_warning, `v` scam_verify |
| 2 | `main_fact_verdict` | same |
| 3 | `fact_verdict` | same, `-` null |
| 4 | `nudge_scope` | `m` main_claim, `i` incidental_sentence, `-` null |
| 5 | `trace_scope` | same as 4 |
| 6 | `incidental.status` | `a` not_applicable, `s` satisfied, `t` needs_trace |
| 7 | `stakes.level` | `0`–`5`, `u` null |
| 8 | `stakes.exception_l5` | `e` / `-` |
| 9 | `trace` flags | B64[needed 1 + skipped_by_g213 2 + exempt 4 + unseen_doubt 8 + shown_original 16 + repsrc 32] |
| 10 | `failed` | B64[scam 1 + ⑤ 2 + ① 4 + ② 8 + ③ 16 + ④ 32] |

B64 = `0-9a-zA-Z+/`. Gate = level ≥ 4; the nudge level of a nudge = 5 for the incidental
sentence, else the level.

**Self-check (law-program.mjs sha256 `f2e64ef4…6930`)**: the two full
outputs are byte-identical: sha256 `b4461dd4e015b892f50849f51a769897f013d26ba2e76016f9613d50cfec8783`
(full), `812b28cc48a3ade6d1d466a4610b30eacb13ef382fbdb24d73efcac2d856c5e6` (verdict);
summary `inputs=12640320 rows=665280 nudge=341016 no_nudge=640920 not_judged=3235320
needs_trace=166692 scam_warning=4213440 scam_verify=4042932`; JS throws 0, Lean guard
failures 0. Sensitivity: dropping the JS 330 branch (level-5 exception with unseen
evidence) in a scratch copy changed 4,920 bytes; dropping the JS 434 strong-scam trace
reset changed 27,370 bytes **but not the verdict-only output**, so compare `--fields full`.

Build outputs go to `.lake/` (git-ignored). `lake clean` removes them.

## The other comparisons (`diff/run-post-diff.sh multi|trace|doubt|all [--record]`)

- `lake exe post` / `node diff/post-js.mjs eval`: one post per line
  `<F1><F5>:<claim>[,<claim>…]`, a claim = 9 base-36 digits `F2 F3 F6a F7 F8 F9 F10 T IT`
  (T / IT = `trace` / `incidental_trace`, 0 = none); output = the 10-character code of the
  returned object + `multi.deciding_claim` + B64 masks of `nudge_claims` / `trace_claims`;
  `--flat` = one-claim lines in the flat form (10 characters). `post-js.mjs gen N SEED
  [--trace]` (random posts of 1–3 claims), `pairs` (every ordered pair of per-claim
  classes: claims grouped by their single-claim code, 2,065 classes, 666,547 pairs),
  `singles-trace` (every claim × trace × incidental trace, 164,324,160 lines, streamed).
- `lake exe doubt` / `node diff/doubt-js.mjs eval`: one answer per line
  `<F1 F2 F3 F5 F6a F7 F8 F9 F10>:<runner-ups R1 R2 R3 R6a R7 R8 R9 R10>` (`-` = head not
  near the edge); doubt-cut-1 marks, then `decideUnsure`; the JS side also audits that every
  doubt-rule nudge comes from the given answer or some top / runner-up reading.
- Results (all identical, JS throws 0): random posts of 1–3 claims, 1,000,000; every ordered
  pair of per-claim classes, 666,547; every single claim × trace × incidental trace,
  164,324,160 (exhaustive); random posts with trace results, 1,000,000; doubt layer, random
  answers with runner-ups, 1,000,000, and level-5-exception answers only, 1,051,835. The JS
  audit found no doubt-rule nudge without a top / runner-up reading that nudges.
- `--record` writes the log to `diff/runs/` (UTC time stamp in the file name).

## Layout

| Path | What |
|---|---|
| `lakefile.lean` | package `LawLean`: library `LawLean`, executables `lawlean`, `enumerate`, `post`, `doubt`; `autoImplicit` off |
| `lean-toolchain` | pinned Lean version |
| `LawLean.lean` | library root; imports every module of the model and every theorem file |
| `LawLean/Basic.lean` | toolchain smoke test; the `Verdict` type (six conclusions) |
| `LawLean/Facts.lean` | the nine fact types, `Enum` (finite enumeration), `Facts`, the fixed order `Facts.all` |
| `LawLean/Model.lean` | stakes levels and `decideClaim` (the v3.33 single-claim decision) |
| `LawLean/Code.lean` | the 10-character output code of a decision |
| `LawLean/Enumerate.lean` | root of the `enumerate` executable (not part of the library) |
| `LawLean/TraceIn.lean` | `decideClaimT`: one claim with `trace` / `incidental_trace` (= `decideClaim` without, by `rfl`); `decidePostT` |
| `LawLean/Post.lean` | MULTI-1: `Claim`, `combineClaims`, `decidingIdx`, `mergePost`, `decidePost` |
| `LawLean/Doubt.lean` | `decideUnsure` (flat), doubt-cut-1 `marks`, `decideApp` |
| `LawLean/PostMain.lean`, `LawLean/DoubtMain.lean` | roots of the `post` and `doubt` executables |
| `LawLean/Theorems/*.lean` | the nine theorem files (table above) |
| `diff/post-js.mjs`, `diff/doubt-js.mjs`, `diff/run-post-diff.sh` | JS sides and driver of the multi-claim / trace / doubt comparisons |
| `diff/enum-js.mjs` | the JS side: the real law program over the same order, same code |
| `Main.lean` | `lawlean` executable (hello world) |

## What the model does not reproduce (precisely)

On the enumerated space none of these changes a compared field (the byte-for-byte match
covers all of them); they are the places where the Lean code is not a line-by-line copy.

1. **`unset` conditions.** JS starts ①–⑤ as `unset` (JS 169) and counts `unset` as
   unmet. The model only has `satisfied` / `failed`: on this space every JS `if` chain
   sets each condition (shown by the match; no `unset` can reach the verdict).
2. **Throws.** JS `validateFacts` (JS 156) and `unhandled()` (JS 234, 246, 274, 286, 300,
   941, 983, 1069) throw on values without a rule. The Lean types contain only valid
   values, so there is nothing to throw; the F8 fall-through of JS 340 has no Lean branch
   because `Source` (F8 after the JS 253 rewrite) has no other value. The JS guard of
   JS 432 is proved for every input (`Total.guard_holds`) and also counted by the
   enumerator (`guard_failures=0`).
3. **`Math.min()` of nothing.** For an impact whose items have different levels JS takes
   the lowest non-null level (JS 114); were they all `null` JS would give `Infinity`.
   That cannot happen (all-`null` items share one level) and no impact has it; the model
   returns `none` there.
4. **Fields left out**: `reason_zh`, every `why_zh`, `cited`, `articles`, `flags`,
   `trace.why_zh` / `result` / `scam_check*` / `weak_source` / `incidental_result`,
   `evidence`, `stakes.item` / `impact` / `source`, `main_verdict`, `first_failed`,
   `decidable_without_trace`, `scam_trace` and the version stamps. `main_verdict`,
   `first_failed` and `decidable_without_trace` follow from the compared fields.
5. **Inputs outside `decideClaim`**: trace results (JS 365) and `incidental_trace`
   (JS 420) are in `decideClaimT` (`LawLean/TraceIn.lean`); several claims in
   `LawLean/Post.lean`; `decideUnsure` with doubt-cut-1 in `LawLean/Doubt.lean` (one flat
   claim; unsure F4 / F6 left out). Still outside: `scam_trace` (only recorded,
   changes no compared field), the `rules` switch, an F6 item,
   `context_only` and `decideRuns`. The scam channel is hard-wired
   (no scam check pending).

## Proof rules

- Proofs are checked by the Lean kernel: use `decide`, `cases`, `simp`, `omega` and plain
  term proofs. **No `native_decide`** (it trusts the compiler), **no `sorry`**.
- Every exported theorem gets an axiom guard so the build fails if that rule is broken:

  ```lean
  /-- info: 'LawLean.two_plus_two' does not depend on any axioms -/
  #guard_msgs in
  #print axioms two_plus_two
  ```

  Proofs that use `simp` usually depend on `propext` (and sometimes `Quot.sound` or
  `Classical.choice`); those three standard axioms are fine, so write the guard with the
  exact list Lean prints. A `sorryAx` or a `…native_decide.ax_…` entry is never fine.
- Core Lean has no `Fintype`, so `decide` cannot prove `∀ x : T, …` for an enum `T`
  directly; split with `cases x <;> decide`, or give the fact types an explicit
  finite-enumeration instance.

## Read-only inputs (never edit)

- Law text v3.33: `../law/CODE_zh.md` (+ `CODE_en.md`; the public copy, whose typical cases are fictionalised — article texts unchanged).
- JS law program: `../law-program/law-program.mjs` (law-program-1.18, sha256 f2e64ef4…).

## Repository

Published as the `lean/` folder of the public repository (see the note at the top).
