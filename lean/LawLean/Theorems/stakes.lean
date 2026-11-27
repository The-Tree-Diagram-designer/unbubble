import LawLean.Model

/-!
# Stakes: raising the consequence never removes a nudge

Over the whole offline single-claim space (all 12,640,320 `Facts`), about the model
`decideClaim` of law-program-1.18 mode v3.33 (`LawLean/Model.lean`). "Raising the
consequence" = replacing the F6a impact (后果, G1.2, G2.10) by one whose stakes level
(`F6a.level`, column `level_v324`) is at least as high, **every other fact unchanged**.
"以上都不贴切" (F6a = `none_fits`, level JS `null`) counts as the lowest level (`levelLe`):
the law program treats it like a level below 4 (③ fails, JS 292; constitution.5 第三款).

1. **后果升级不会撤掉提醒** — `nudge_monotone_in_stakes` (and `nudge_monotone_in_stakes_of_le`
   with the levels written out): if the verdict is `nudge` with impact `a` and
   `level a ≤ level b`, the verdict is `nudge` with impact `b`. **TRUE** on the whole space.
   The same holds for the main-claim verdict alone (`main_nudge_monotone_in_stakes`).

2. **The known corner: the stronger "the rank never drops" is FALSE.**
   Rank `sev`: `nudge` 2 > `needs_trace` 1 > everything else 0.
   - `severity_not_monotone` proves the negation with the concrete input `cornerFacts`
     (F1 yes, F2 `reports_named_report`, F3 fact, F5 none, F7 S, F8 `named_primary_source`,
     F9 `own_event`, F10 not asked): `own_money` (level 4) gives `needs_trace`,
     `med_drugs` (level 5) gives `no_nudge` (`corner_example`).
   - `severity_monotone_in_stakes`: that is the **only** way the rank can drop. For
     `level a ≤ level b`, either `sev a ≤ sev b`, or `level a = 4`, `level b = 5` and the
     verdict goes `needs_trace` → `no_nudge`.
   - `main_trace_drop_iff` and `trace_drop_iff` say exactly when. For any level-4 impact `a`
     and level-5 impact `b`, the **main-claim** verdict drops `needs_trace` → `no_nudge`
     **iff** F1 = yes, F2 = `reports_named_report`, F3 = fact, F9 = `own_event` (F5, F7, F8,
     F10 free: 3 · 11 · 6 · 7 = 1,386 combinations of the other facts).
     The **post's** verdict drops iff, in addition, F5 = none and F10 is neither
     `yes_unsupported` nor `yes_relayed_named` (11 · 6 · 5 = 330 combinations). With
     `yes_unsupported` the incidental sentence nudges at both levels; with
     `yes_relayed_named` the post stays `needs_trace`; F5 = check gives `scam_verify` and
     F5 = strong `scam_warning` at both levels.
   - The 66 rows with F5 = none and F10 not asked do not all have F7 = S or P: **every**
     F7 value is in the set (66 = 11 F7 values × 6 F8 values). F9 = `own_event` makes F7
     irrelevant (JS 304 sets the grade to S and fails ④ whatever F7 is).
   - Why (the model's branches): at level 4, F2 = `reports_named_report` takes the REPSRC-1
     branch (JS 264: ① satisfied, `repsrc`), which marks ④ satisfied (JS 310) and sends the
     claim to tracing (JS 324) → `needs_trace`. At level 5 the same F2 counts as the author
     relaying (RELAY-1, JS 263: ① satisfied, no `repsrc`), so ④ is read from F7/F9;
     F9 = `own_event` is first-hand testimony (JS 304: ④ failed), so the claim is not
     nudged (JS 392) → `no_nudge`. A relayed news report (F2) that is also the author's own
     experience (F9) is a contradictory pair of facts; no nudge is ever lost. Under the
     v3.33 launch freeze this is a `LAW_KNOWN_ISSUES` note, not a rule change.

## Proof method (kernel-checked; no `native_decide`, no `sorry`)

- **Bridge lemmas by `rfl`**: `mainFact_eq_core` writes the main-claim verdict
  (`main_fact_verdict`, JS 248-396) as `mainCore` of six facts, the level and the
  exception mark; `verdict_eq_tail` writes the verdict as `tailVerdict f1 f5 f10 mainFact`
  (JS 397-423: the scam channel and the incidental sentence). Both are copies of the
  model's code tied to `decideClaim` by `rfl`: the kernel unfolds `decideClaim` itself, so
  a copy that differed from the model would not compile. With
  `F6a.exceptionL5_iff_level5` (Model.lean) the main-claim verdict is `mainAt … level`:
  **it reads F6a only through its level**, and it does not read F5 or F10.
- **Structural lemmas** (`simp only`, `split`): `mainCore` only returns one of four
  verdicts (`mainCore_vOk`); below the nudge line (③ failed) it returns rank 0
  (`mainCore_low`).
- **Kernel `decide`** (`decide +kernel`: the `Decidable` instance goes straight to the
  kernel, skipping the elaborator's slower pre-evaluation; the trust base is the kernel,
  as for plain `decide`; no `Lean.ofReduceBool` axiom) on the spaces those lemmas leave:
  `row45_*`, the main-claim verdict at levels 4 and 5 over F1 × F3 × F7 × F8 × F9, one
  theorem per F2 value (8 × 3,960 = 31,680 rows); the tail lemmas over
  F1 × F5 × (Option F10) × the four main-claim verdicts (≤ 1,344 cases); the level list
  over the 19 impacts. Plain `decide` would also work but is slower; a kernel `decide` over
  all 12,640,320 `Facts` would be far too slow (see `Facts.lean`).
- **Glue**: `rcases` over the 7 × 7 level pairs, `rw`, `decide` on closed facts.
-/

namespace LawLean
namespace Stakes

/-! ## Order of the levels and the rank of a verdict -/

/-- `level a ≤ level b`, with `none` (JS `null`, "以上都不贴切") below every level. -/
def levelLe : Option Nat → Option Nat → Bool
  | none, _ => true
  | some _, none => false
  | some m, some n => decide (m ≤ n)

/-- The seven levels an F6a impact can have on this space (`F6a.levelTable`). -/
abbrev LevelIn (l : Option Nat) : Prop :=
  l = none ∨ l = some 0 ∨ l = some 1 ∨ l = some 2 ∨ l = some 3 ∨ l = some 4 ∨ l = some 5

theorem level_in : ∀ a : F6a, LevelIn a.level := by decide

/-- Rank of a verdict:
提醒 `nudge` 2 > 待溯源 `needs_trace` 1 > the rest 0. -/
def sev : Verdict → Nat
  | .nudge => 2
  | .needsTrace => 1
  | _ => 0

theorem nudge_of_two_le_sev : ∀ v : Verdict, 2 ≤ sev v → v = .nudge := by
  intro v; cases v <;> decide

/-- The four verdicts the main claim can get (JS 390-395). -/
def vOk : Verdict → Bool
  | .nudge | .needsTrace | .noNudge | .notJudged => true
  | _ => false

/-! ## Bridge lemmas (by `rfl`) -/

/-- The main-claim verdict `main_fact_verdict` (JS 248-396), copied from `decideClaim`
(the fields it does not need left out) and tied to it by `mainFact_eq_core`. -/
def mainCore (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9) (level : Option Nat)
    (excL5 : Bool) : Verdict :=
  let src := f8.read level
  let c5 := cond5 f1
  let pos := position f1 f2 f3 level
  let c2 := cond2 f3
  let c3 := cond3 level
  let ev := evidence f7 f9 pos.repsrc
  let c1 := pos.status
  let c4 := ev.status
  let others := c1 == .satisfied && c2 == .satisfied && c3 == .satisfied && c5 == .satisfied
  let tr := tracing others ev pos src level excL5
  let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied
  if c5 == .failed || pos.unclear then .notJudged
  else if tr.shownOriginal then .needsTrace
  else if unmet then .noNudge
  else if tr.exempt || tr.unseenDoubt then .noNudge
  else if tr.needed then .needsTrace
  else .nudge

theorem mainFact_eq_core (f : Facts) :
    (decideClaim f).mainFact =
      mainCore f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 f.f6a.level f.f6a.exceptionL5 := rfl

/-- The main-claim verdict at a stakes level (exception mark = level 5,
`F6a.exceptionL5_iff_level5`). -/
def mainAt (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9) (l : Option Nat) :
    Verdict :=
  mainCore f1 f2 f3 f7 f8 f9 l (l == some 5)

/-- The main-claim verdict reads F6a only through its level, and reads neither F5 nor F10. -/
theorem mainFact_eq_mainAt (f : Facts) :
    (decideClaim f).mainFact = mainAt f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 f.f6a.level := by
  rw [mainFact_eq_core, F6a.exceptionL5_iff_level5]
  rfl

/-- JS 397-423 (the scam channel and the incidental level-5 sentence) as a function of
F1, F5, F10 and the main-claim verdict; copied from `decideClaim` and tied to it by
`verdict_eq_tail`. -/
def tailVerdict (f1 : F1) (f5 : F5) (f10 : Option F10) (mainFact : Verdict) : Verdict :=
  let v1 : Verdict :=
    match f5 with
    | .strong => .scamWarning
    | .check => if mainFact == .nudge then .nudge else .scamVerify
    | .none => mainFact
  let mainScope : Option Scope := if v1 == .nudge then some .mainClaim else none
  let (verdict, _nudgeScope, _inc) : Verdict × Option Scope × IncStatus :=
    match f10 with
    | none => (v1, mainScope, .notApplicable)
    | some .yesUnsupported =>
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)
      else if f1 != .yes then (v1, mainScope, .notApplicable)
      else if v1 == .nudge then (v1, mainScope, .satisfied)
      else (.nudge, some .incidentalSentence, .satisfied)
    | some .yesRelayedNamed =>
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)
      else if f1 != .yes then (v1, mainScope, .notApplicable)
      else if v1 == .noNudge || v1 == .notJudged then (.needsTrace, mainScope, .needsTrace)
      else (v1, mainScope, .needsTrace)
    | some .yesReported | some .none | some .yesSupported | some .yesOpinion =>
      (v1, mainScope, .notApplicable)
  verdict

theorem verdict_eq_tail (f : Facts) :
    (decideClaim f).verdict = tailVerdict f.f1 f.f5 f.f10 (decideClaim f).mainFact := rfl

/-- Both bridges for an impact swap `{ f with f6a := a }`. -/
theorem mainFact_upd (f : Facts) (a : F6a) :
    (decideClaim { f with f6a := a }).mainFact = mainAt f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level :=
  mainFact_eq_mainAt _

theorem verdict_upd (f : Facts) (a : F6a) :
    (decideClaim { f with f6a := a }).verdict =
      tailVerdict f.f1 f.f5 f.f10 (mainAt f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level) :=
  (verdict_eq_tail _).trans (congrArg (tailVerdict f.f1 f.f5 f.f10) (mainFact_upd f a))

/-! ## Structural lemmas on the main-claim verdict -/

/-- The main claim only gets `nudge`, `needs_trace`, `no_nudge` or `not_judged`. -/
theorem mainCore_vOk (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9)
    (l : Option Nat) (e : Bool) : vOk (mainCore f1 f2 f3 f7 f8 f9 l e) = true := by
  simp only [mainCore]
  repeat' split
  all_goals rfl

/-- With one of ①②③⑤ unmet, tracing never marks "shown original" (JS 341). -/
theorem tracing_not_shown (ev : Evidence) (pos : Position) (src : Source) (level : Option Nat)
    (e : Bool) : (tracing false ev pos src level e).shownOriginal = false := by
  unfold tracing
  simp only [Bool.false_and, Bool.false_eq_true, ↓reduceIte]
  split <;> rfl

/-- ③ failed ⇒ the main claim gets rank 0 (`not_judged` or `no_nudge`). -/
theorem mainCore_low (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9)
    (l : Option Nat) (e : Bool) (h : cond3 l = .failed) :
    sev (mainCore f1 f2 f3 f7 f8 f9 l e) = 0 := by
  have hb : (Status.failed == Status.satisfied) = false := rfl
  have hb' : (Status.failed != Status.satisfied) = true := rfl
  simp only [mainCore, h, hb, hb', Bool.and_false, Bool.false_and, tracing_not_shown,
    Bool.or_true, Bool.true_or, Bool.false_eq_true, ↓reduceIte]
  split <;> rfl

/-- Below the nudge line (levels 0-3 and `none`: ③ failed, JS 292/933) the main claim's
rank is 0, so it is below any rank. -/
theorem mainAt_low (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9)
    (l : Option Nat) (hl : cond3 l = .failed) (x : Nat) :
    sev (mainAt f1 f2 f3 f7 f8 f9 l) ≤ x := by
  unfold mainAt
  rw [mainCore_low _ _ _ _ _ _ _ _ hl]
  exact Nat.zero_le x

/-! ## Levels 4 and 5 of the main claim (kernel `decide`) -/

/-- The corner, on the facts the main-claim verdict reads. -/
abbrev Corner (f1 : F1) (f2 : F2) (f3 : F3) (f9 : F9) : Prop :=
  f1 = .yes ∧ f2 = .reportsNamedReport ∧ f3 = .fact ∧ f9 = .ownEvent

/-- One row (F1 F2 F3 F7 F8 F9) of the main-claim table at levels 4 and 5: the rank does not
drop unless `needs_trace` → `no_nudge`, and that drop happens exactly in the corner. -/
abbrev Row45 (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9) : Prop :=
  (sev (mainAt f1 f2 f3 f7 f8 f9 (some 4)) ≤ sev (mainAt f1 f2 f3 f7 f8 f9 (some 5)) ∨
    (mainAt f1 f2 f3 f7 f8 f9 (some 4) = .needsTrace ∧
     mainAt f1 f2 f3 f7 f8 f9 (some 5) = .noNudge)) ∧
  ((mainAt f1 f2 f3 f7 f8 f9 (some 4) = .needsTrace ∧
    mainAt f1 f2 f3 f7 f8 f9 (some 5) = .noNudge) ↔ Corner f1 f2 f3 f9)

-- One theorem per F2 value (3,960 rows each), to keep each kernel check small.
theorem row45_assertsOwn : ∀ f1 f3 f7 f8 f9, Row45 f1 .assertsOwn f3 f7 f8 f9 := by
  decide +kernel
theorem row45_stanceBySelection : ∀ f1 f3 f7 f8 f9, Row45 f1 .stanceBySelection f3 f7 f8 f9 := by
  decide +kernel
theorem row45_reportsNoStance : ∀ f1 f3 f7 f8 f9, Row45 f1 .reportsNoStance f3 f7 f8 f9 := by
  decide +kernel
theorem row45_reportsNamedReport :
    ∀ f1 f3 f7 f8 f9, Row45 f1 .reportsNamedReport f3 f7 f8 f9 := by
  decide +kernel
theorem row45_bothSides : ∀ f1 f3 f7 f8 f9, Row45 f1 .bothSides f3 f7 f8 f9 := by
  decide +kernel
theorem row45_unsourcedNews : ∀ f1 f3 f7 f8 f9, Row45 f1 .unsourcedNews f3 f7 f8 f9 := by
  decide +kernel
theorem row45_doubtingForward : ∀ f1 f3 f7 f8 f9, Row45 f1 .doubtingForward f3 f7 f8 f9 := by
  decide +kernel
theorem row45_unclear : ∀ f1 f3 f7 f8 f9, Row45 f1 .unclear f3 f7 f8 f9 := by
  decide +kernel

theorem row45 (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9) :
    Row45 f1 f2 f3 f7 f8 f9 := by
  cases f2
  · exact row45_assertsOwn f1 f3 f7 f8 f9
  · exact row45_stanceBySelection f1 f3 f7 f8 f9
  · exact row45_reportsNoStance f1 f3 f7 f8 f9
  · exact row45_reportsNamedReport f1 f3 f7 f8 f9
  · exact row45_bothSides f1 f3 f7 f8 f9
  · exact row45_unsourcedNews f1 f3 f7 f8 f9
  · exact row45_doubtingForward f1 f3 f7 f8 f9
  · exact row45_unclear f1 f3 f7 f8 f9

/-! ## The tail (kernel `decide`, ≤ 1,344 cases each) -/

/-- The four main-claim verdicts as a list (for `∀ m ∈ mainVals`). -/
def mainVals : List Verdict := [.nudge, .needsTrace, .noNudge, .notJudged]

theorem mem_mainVals : ∀ v : Verdict, vOk v = true → v ∈ mainVals := by
  intro v; cases v <;> decide

theorem mainAt_mem (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9)
    (l : Option Nat) : mainAt f1 f2 f3 f7 f8 f9 l ∈ mainVals :=
  mem_mainVals _ (mainCore_vOk f1 f2 f3 f7 f8 f9 l (l == some 5))

/-- The tail keeps the rank order of the main-claim verdict. -/
theorem tail_sev_mono : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10),
    ∀ m ∈ mainVals, ∀ m' ∈ mainVals, sev m ≤ sev m' →
      sev (tailVerdict f1 f5 f10 m) ≤ sev (tailVerdict f1 f5 f10 m') := by
  decide +kernel

/-- If the main claim drops `needs_trace` → `no_nudge`, the post keeps its rank or drops
the same way. -/
theorem tail_corner : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10),
    sev (tailVerdict f1 f5 f10 .needsTrace) ≤ sev (tailVerdict f1 f5 f10 .noNudge) ∨
    (tailVerdict f1 f5 f10 .needsTrace = .needsTrace ∧
     tailVerdict f1 f5 f10 .noNudge = .noNudge) := by
  decide +kernel

/-- The post goes `needs_trace` at one main-claim verdict and `no_nudge` at another exactly
when the main claim does, F5 = none, and the incidental sentence does not act (F1 ≠ yes,
or F10 neither `yes_unsupported` nor `yes_relayed_named`). -/
theorem tail_drop_iff : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10),
    ∀ m ∈ mainVals, ∀ m' ∈ mainVals,
      (tailVerdict f1 f5 f10 m = .needsTrace ∧ tailVerdict f1 f5 f10 m' = .noNudge) ↔
      (f5 = .none ∧
        (f1 ≠ .yes ∨ (f10 ≠ some .yesUnsupported ∧ f10 ≠ some .yesRelayedNamed)) ∧
        m = .needsTrace ∧ m' = .noNudge) := by
  decide +kernel

/-! ## The main claim over all pairs of levels -/

/-- Rank order of the main-claim verdict under `levelLe`: it never drops, except
level 4 → 5 with `needs_trace` → `no_nudge`. -/
theorem main_sev_mono (f1 : F1) (f2 : F2) (f3 : F3) (f7 : F7) (f8 : F8) (f9 : F9)
    (la lb : Option Nat) (hla : LevelIn la) (hlb : LevelIn lb)
    (hle : levelLe la lb = true) :
    sev (mainAt f1 f2 f3 f7 f8 f9 la) ≤ sev (mainAt f1 f2 f3 f7 f8 f9 lb) ∨
    (la = some 4 ∧ lb = some 5 ∧ mainAt f1 f2 f3 f7 f8 f9 la = .needsTrace ∧
      mainAt f1 f2 f3 f7 f8 f9 lb = .noNudge) := by
  have h45 := (row45 f1 f2 f3 f7 f8 f9).1
  rcases hla with rfl | rfl | rfl | rfl | rfl | rfl | rfl <;>
  rcases hlb with rfl | rfl | rfl | rfl | rfl | rfl | rfl <;>
  first
  | exact absurd hle (by decide)
  | exact Or.inl (Nat.le_refl _)
  | exact Or.inl (mainAt_low _ _ _ _ _ _ _ (by decide) _)
  | (rcases h45 with h | ⟨h4, h5⟩
     · exact Or.inl h
     · exact Or.inr ⟨rfl, rfl, h4, h5⟩)

/-! ## The theorems -/

/-- **后果升级不会降低结论的“严重程度”，唯一的例外是 4 级 → 5 级时“待溯源”变“不提醒”。**

Rank (`sev`: nudge 2 > needs_trace 1 > the rest 0) under a higher consequence, other facts
fixed: it never drops, **except** from level 4 to level 5 with `needs_trace` →
`no_nudge` (exactly when: `trace_drop_iff`). -/
theorem severity_monotone_in_stakes (f : Facts) (a b : F6a)
    (hle : levelLe a.level b.level = true) :
    sev (decideClaim { f with f6a := a }).verdict ≤
      sev (decideClaim { f with f6a := b }).verdict ∨
    (a.level = some 4 ∧ b.level = some 5 ∧
      (decideClaim { f with f6a := a }).verdict = .needsTrace ∧
      (decideClaim { f with f6a := b }).verdict = .noNudge) := by
  rw [verdict_upd f a, verdict_upd f b]
  have hva := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level
  have hvb := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 b.level
  rcases main_sev_mono f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level b.level (level_in a) (level_in b)
      hle with h | ⟨ha, hb, h4, h5⟩
  · exact Or.inl (tail_sev_mono _ _ _ _ hva _ hvb h)
  · rw [h4, h5]
    rcases tail_corner f.f1 f.f5 f.f10 with h | ⟨t4, t5⟩
    · exact Or.inl h
    · exact Or.inr ⟨ha, hb, t4, t5⟩

/-- **后果升级不会撤掉提醒：其他事实不变，把后果换成级别不低于原来的选项，原来“提醒”的仍然“提醒”。**

Raising the consequence never removes a nudge. For every input `f` and F6a impacts `a`, `b`
with `level a ≤ level b` ("以上都不贴切", no level, counts as the lowest): if the verdict with
impact `a` is `nudge`, the verdict with impact `b`, every other fact unchanged, is `nudge`
too. Equivalently: lowering the consequence never creates a nudge. -/
theorem nudge_monotone_in_stakes (f : Facts) (a b : F6a)
    (hle : levelLe a.level b.level = true)
    (hn : (decideClaim { f with f6a := a }).verdict = .nudge) :
    (decideClaim { f with f6a := b }).verdict = .nudge := by
  rcases severity_monotone_in_stakes f a b hle with h | ⟨_, _, h, _⟩
  · rw [hn] at h
    exact nudge_of_two_le_sev _ h
  · rw [hn] at h
    cases h

/-- The same with the levels written out: `level a = m`, `level b = n`, `m ≤ n`. -/
theorem nudge_monotone_in_stakes_of_le (f : Facts) (a b : F6a) (m n : Nat)
    (ha : a.level = some m) (hb : b.level = some n) (hmn : m ≤ n)
    (hn : (decideClaim { f with f6a := a }).verdict = .nudge) :
    (decideClaim { f with f6a := b }).verdict = .nudge :=
  nudge_monotone_in_stakes f a b (by rw [ha, hb]; exact decide_eq_true hmn) hn

/-- **主要说法的提醒也不会因后果升级而撤掉。**

The same for the main-claim verdict (`main_fact_verdict`, before the scam channel and the
incidental sentence). -/
theorem main_nudge_monotone_in_stakes (f : Facts) (a b : F6a)
    (hle : levelLe a.level b.level = true)
    (hn : (decideClaim { f with f6a := a }).mainFact = .nudge) :
    (decideClaim { f with f6a := b }).mainFact = .nudge := by
  rw [mainFact_upd] at hn ⊢
  rcases main_sev_mono f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level b.level (level_in a) (level_in b)
      hle with h | ⟨_, _, h, _⟩
  · rw [hn] at h
    exact nudge_of_two_le_sev _ h
  · rw [hn] at h
    cases h

/-! ## The corner -/

/-- The concrete input of the corner, with the level-4 impact `own_money`. -/
def cornerFacts : Facts :=
  ⟨.yes, .reportsNamedReport, .fact, .none, .ownMoney, .S, .namedPrimarySource, .ownEvent, none⟩

/-- **反例：4 级（own_money）时是“待溯源”，换成 5 级（med_drugs）就变成“不提醒”。**

F1 yes, F2 `reports_named_report`, F3 fact, F5 none, F7 S, F8 `named_primary_source`,
F9 `own_event`, F10 not asked: `needs_trace` with `own_money` (level 4), `no_nudge` with
`med_drugs` (level 5). -/
theorem corner_example :
    (decideClaim cornerFacts).verdict = .needsTrace ∧
    (decideClaim { cornerFacts with f6a := .medDrugs }).verdict = .noNudge ∧
    F6a.ownMoney.level = some 4 ∧ F6a.medDrugs.level = some 5 := by
  decide

/-- **“后果升级不会降低结论的严重程度”不成立。**

The stronger property (the rank nudge > needs_trace > the rest never
drops when the consequence rises) is false; `corner_example` refutes it. -/
theorem severity_not_monotone :
    ¬ ∀ (f : Facts) (a b : F6a), levelLe a.level b.level = true →
      sev (decideClaim { f with f6a := a }).verdict ≤
        sev (decideClaim { f with f6a := b }).verdict := by
  intro h
  have := h cornerFacts .ownMoney .medDrugs (by decide)
  revert this
  decide

/-- **主要说法：4 级 → 5 级时“待溯源”变“不提醒”，当且仅当 F1=yes、F2=reports_named_report、F3=fact、F9=own_event。**

For every level-4 impact `a` and level-5 impact `b`, the main-claim verdict drops from
`needs_trace` to `no_nudge` exactly when F1 = yes, F2 = `reports_named_report`,
F3 = fact and F9 = `own_event`; F5, F7, F8 and F10 are free (1,386 combinations of the
other facts). -/
theorem main_trace_drop_iff (f : Facts) (a b : F6a)
    (ha : a.level = some 4) (hb : b.level = some 5) :
    ((decideClaim { f with f6a := a }).mainFact = .needsTrace ∧
     (decideClaim { f with f6a := b }).mainFact = .noNudge) ↔
    (f.f1 = .yes ∧ f.f2 = .reportsNamedReport ∧ f.f3 = .fact ∧ f.f9 = .ownEvent) := by
  rw [mainFact_upd, mainFact_upd, ha, hb]
  exact (row45 f.f1 f.f2 f.f3 f.f7 f.f8 f.f9).2

/-- **整篇结论：4 级 → 5 级时“待溯源”变“不提醒”，当且仅当 F1=yes、F2=reports_named_report、F3=fact、F5=none、F9=own_event，且 F10 既不是 yes_unsupported 也不是 yes_relayed_named。**

For every level-4 impact `a` and level-5 impact `b`, the post's verdict drops from
`needs_trace` to `no_nudge` exactly when F1 = yes, F2 = `reports_named_report`, F3 = fact,
F5 = none, F9 = `own_event` and F10 is neither `yes_unsupported` nor `yes_relayed_named`;
F7 and F8 are free (11 · 6 · 5 = 330 combinations of the other facts). -/
theorem trace_drop_iff (f : Facts) (a b : F6a)
    (ha : a.level = some 4) (hb : b.level = some 5) :
    ((decideClaim { f with f6a := a }).verdict = .needsTrace ∧
     (decideClaim { f with f6a := b }).verdict = .noNudge) ↔
    (f.f1 = .yes ∧ f.f2 = .reportsNamedReport ∧ f.f3 = .fact ∧ f.f5 = .none ∧
     f.f9 = .ownEvent ∧ f.f10 ≠ some .yesUnsupported ∧ f.f10 ≠ some .yesRelayedNamed) := by
  rw [verdict_upd, verdict_upd, ha, hb]
  rw [tail_drop_iff f.f1 f.f5 f.f10 _ (mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 (some 4)) _
      (mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 (some 5)),
    (row45 f.f1 f.f2 f.f3 f.f7 f.f8 f.f9).2]
  constructor
  · rintro ⟨h5, h10, h1, h2, h3, h9⟩
    rcases h10 with h | ⟨hu, hr⟩
    · exact absurd h1 h
    · exact ⟨h1, h2, h3, h5, h9, hu, hr⟩
  · rintro ⟨h1, h2, h3, h5, h9, hu, hr⟩
    exact ⟨h5, Or.inr ⟨hu, hr⟩, h1, h2, h3, h9⟩

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a
new axiom)

Only Lean's standard axioms appear: `propext` (derived `DecidableEq` instances, `simp`) and
`Quot.sound` (through the `Enum (Option F10)` instance of `Facts.lean`, used by the tail
lemmas). A `sorry` (`sorryAx`) or a `native_decide` auxiliary axiom would change these
messages and fail the build. -/

/-- info: 'LawLean.Stakes.nudge_monotone_in_stakes' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nudge_monotone_in_stakes

/-- info: 'LawLean.Stakes.nudge_monotone_in_stakes_of_le' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nudge_monotone_in_stakes_of_le

/-- info: 'LawLean.Stakes.main_nudge_monotone_in_stakes' depends on axioms: [propext] -/
#guard_msgs in
#print axioms main_nudge_monotone_in_stakes

/-- info: 'LawLean.Stakes.severity_monotone_in_stakes' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms severity_monotone_in_stakes

/-- info: 'LawLean.Stakes.severity_not_monotone' depends on axioms: [propext] -/
#guard_msgs in
#print axioms severity_not_monotone

/-- info: 'LawLean.Stakes.corner_example' depends on axioms: [propext] -/
#guard_msgs in
#print axioms corner_example

/-- info: 'LawLean.Stakes.main_trace_drop_iff' depends on axioms: [propext] -/
#guard_msgs in
#print axioms main_trace_drop_iff

/-- info: 'LawLean.Stakes.trace_drop_iff' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms trace_drop_iff

/-- info: 'LawLean.Stakes.row45' depends on axioms: [propext] -/
#guard_msgs in
#print axioms row45

/-- info: 'LawLean.Stakes.mainFact_eq_core' depends on axioms: [propext] -/
#guard_msgs in
#print axioms mainFact_eq_core

/-- info: 'LawLean.Stakes.verdict_eq_tail' depends on axioms: [propext] -/
#guard_msgs in
#print axioms verdict_eq_tail

end Stakes
end LawLean
