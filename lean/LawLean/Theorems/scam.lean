import LawLean.Model

/-!
# Two properties of the decision: the scam channel and the nudge line

Over the whole offline single-claim space (all 12,640,320 `Facts`), about the model
`decideClaim` of law-program-1.18 mode v3.33 (`LawLean/Model.lean`):

1. **强诈骗信号一律给诈骗警示** — `strong_scam_warning`, `scamWarning_iff_strong`.
   F5 = `strong` (强诈骗信号, G2.12) ⇒ `verdict = scam_warning`, whatever the other eight
   facts say (the stakes level included: “不看后果等级”). The warning is the only thing
   the post gets: no nudge scope, no trace, `fact_verdict` null, `scam_verdict`
   `scam_alert`. Conversely `scam_warning` comes from F5 = `strong` and nothing else.
   JS 397 (verdict), 1053/1059 (the incidental sentence does not override it, G2.12
   追加款第一项), 1075 (`fact_verdict` null), 1078 (`scam_alert`), 1081 (no trace,
   G2.13（一）（四）).

2. **后果 0–3 级的说法从不提醒（附带五级句除外）** — `levels_0_3_never_nudge` and its
   companions. G1.5: “后果低于 4 一律不提醒”. The model has exactly one written exception:
   the **incidental level-5 sentence** (附带五级句: F10 = `yes_unsupported`; 宪法5 第四款,
   G2.8 第十一项, G1.5 追加款“附带位置的五级说法，事实断言、后果和依据等条件按该
   句判断”). That sentence is judged at its own level, 5, so the resulting nudge is a
   level-5 nudge (`nudge_scope = incidental_sentence`), not a nudge of the level-0–3 main
   claim. The exception is stated as an explicit hypothesis (`f.f10 ≠ some .yesUnsupported`);
   `incidental_exception_is_real` shows it cannot be dropped. The other two places where
   the law relaxes a condition do not reach below level 4: the 五级例外
   (`F6a.exceptionL5`, JS 330) needs level 5, and the scam verification prompt
   (F5 = `check`, JS 398) is not a nudge (`scam_verify`) and keeps a nudge only when the
   main claim already has one. “以上都不贴切” (F6a = `none_fits`, level null) is treated
   like levels 0–3 (`below_line_*`): ③ fails (JS 292).
   The positive form: every nudge is at level ≥ 4 (`nudge_is_at_least_level_4`).

## Proof method (all kernel-checked; no `native_decide`, no `sorry`)

- **Bridge lemmas by `rfl`**: `mainFact_eq` writes `(decideClaim f).mainFact` out as the
  JS 396 `if` chain; `afterMain_eq` says the verdict, nudge scope and incidental
  status are `afterMain f.f1 f.f5 f.f10 mainFact`, where `afterMain` restates JS
  1042-1069 (the scam channel and the incidental sentence) as a function of four small
  arguments. `rfl` makes the kernel unfold `decideClaim` itself, so a restatement that
  differed from the model would not compile: nothing here is trusted beyond the model.
- **Kernel `decide`** over the small spaces those lemmas leave:
  `afterMain` over F1 × F5 × (Option F10) × Verdict = 4 · 3 · 7 · 6 = 504 cases; the
  level table over the 19 F6a values. A kernel `decide` over all 12,640,320 `Facts` would
  be far too slow (see `Facts.lean`), which is why the bridge lemmas cut the space first.
- **Structural steps** (`cases`, `split`, `simp`) for the `if` chain of the main-claim
  verdict and the strong-scam trace reset.
-/

namespace LawLean
namespace Scam

/-! ## A finite enumeration of `Verdict` (local to this file, for `decide`) -/

/-- All six verdicts (Basic.lean order). Named instance in namespace `Scam`, so it
cannot clash with an instance another theorem file declares. -/
instance scamEnumVerdict : Enum Verdict where
  all := [.nudge, .noNudge, .notJudged, .needsTrace, .scamWarning, .scamVerify]
  complete := by intro a; cases a <;> decide
  nodup := by decide

/-! ## Bridge lemmas (`rfl`: the kernel unfolds `decideClaim`) -/

/-- `main_fact_verdict` is the JS 396 `if` chain over the five conditions and the
trace record (written exactly as `decideClaim` computes it). -/
theorem mainFact_eq (f : Facts) : (decideClaim f).mainFact =
    (let level := f.f6a.level
     let excL5 := f.f6a.exceptionL5
     let src := f.f8.read level
     let c5 := cond5 f.f1
     let pos := position f.f1 f.f2 f.f3 level
     let c2 := cond2 f.f3
     let c3 := cond3 level
     let ev := evidence f.f7 f.f9 pos.repsrc
     let c1 := pos.status
     let c4 := ev.status
     let others := c1 == .satisfied && c2 == .satisfied && c3 == .satisfied && c5 == .satisfied
     let tr := tracing others ev pos src level excL5
     let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
                  c4 != .satisfied || c5 != .satisfied
     if c5 == .failed || pos.unclear then Verdict.notJudged
     else if tr.shownOriginal then .needsTrace
     else if unmet then .noNudge
     else if tr.exempt || tr.unseenDoubt then .noNudge
     else if tr.needed then .needsTrace
     else .nudge) := rfl

/-- The record of ③ is `cond3` of the stakes level. -/
theorem c3_eq (f : Facts) : (decideClaim f).c3 = cond3 f.f6a.level := rfl

/-- The recorded stakes level is the F6a level. -/
theorem level_eq (f : Facts) : (decideClaim f).level = f.f6a.level := rfl

/-- JS 397-423 as a function of four arguments: the scam channel (JS 397-398;
no scam check is pending) and the incidental level-5 sentence
(JS 423). Returns (`verdict`, `nudge_scope`, `incidental.status`). Same code as the
second half of `decideClaim`; `afterMain_eq` checks that by `rfl`. -/
def afterMain (f1 : F1) (f5 : F5) (f10 : Option F10) (mainFact : Verdict) :
    Verdict × Option Scope × IncStatus :=
  let v1 : Verdict :=
    match f5 with
    | .strong => .scamWarning                                       -- JS 397
    | .check => if mainFact == .nudge then .nudge else .scamVerify  -- JS 398
    | .none => mainFact
  let mainScope : Option Scope := if v1 == .nudge then some .mainClaim else none   -- JS 404
  match f10 with
  | none => (v1, mainScope, .notApplicable)                         -- JS 405
  | some .yesUnsupported =>                                         -- JS 406-410
    if v1 == .scamWarning then (v1, mainScope, .notApplicable)
    else if f1 != .yes then (v1, mainScope, .notApplicable)
    else if v1 == .nudge then (v1, mainScope, .satisfied)
    else (.nudge, some .incidentalSentence, .satisfied)
  | some .yesRelayedNamed =>                                        -- JS 411
    if v1 == .scamWarning then (v1, mainScope, .notApplicable)
    else if f1 != .yes then (v1, mainScope, .notApplicable)
    else if v1 == .noNudge || v1 == .notJudged then (.needsTrace, mainScope, .needsTrace)
    else (v1, mainScope, .needsTrace)
  | some .yesReported | some .none | some .yesSupported | some .yesOpinion =>
    (v1, mainScope, .notApplicable)                                 -- JS 422-423

/-- The verdict, nudge scope and incidental status of `decideClaim` are `afterMain` of
F1, F5, F10 and the main-claim verdict. -/
theorem afterMain_eq (f : Facts) :
    ((decideClaim f).verdict, (decideClaim f).nudgeScope, (decideClaim f).incidental) =
      afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact := rfl

theorem verdict_eq (f : Facts) :
    (decideClaim f).verdict = (afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact).1 :=
  congrArg Prod.fst (afterMain_eq f)

theorem nudgeScope_eq (f : Facts) :
    (decideClaim f).nudgeScope = (afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact).2.1 :=
  congrArg (fun p => p.2.1) (afterMain_eq f)

theorem incidental_eq (f : Facts) :
    (decideClaim f).incidental = (afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact).2.2 :=
  congrArg (fun p => p.2.2) (afterMain_eq f)

/-- `trace_scope` (JS 430, 474) from the recorded channels. -/
theorem traceScope_eq (f : Facts) : (decideClaim f).traceScope =
    (if ((decideClaim f).incidental == .needsTrace &&
          (decideClaim f).factVerdict == some .needsTrace &&
          (decideClaim f).mainFact != .needsTrace) then some Scope.incidentalSentence
     else if (decideClaim f).factVerdict == some .needsTrace then some .mainClaim
     else none) := rfl

/-! ## The main-claim verdict (JS 396) -/

/-- 主要说法的结论只有四种：不该判断、待溯源、不提醒、提醒（never a scam verdict:
the scam channel comes after, JS 397). -/
theorem mainFact_not_scam (f : Facts) :
    (decideClaim f).mainFact ≠ .scamWarning ∧ (decideClaim f).mainFact ≠ .scamVerify := by
  rw [mainFact_eq]
  simp only
  repeat' split
  all_goals decide

/-- 主要说法被提醒 ⇒ ①–⑤ 五条全部满足 (G1.5: “五条同时满足”, JS 392, 395). -/
theorem mainFact_nudge_conds (f : Facts) (h : (decideClaim f).mainFact = .nudge) :
    (decideClaim f).c1 = .satisfied ∧ (decideClaim f).c2 = .satisfied ∧
    (decideClaim f).c3 = .satisfied ∧ (decideClaim f).c4 = .satisfied ∧
    (decideClaim f).c5 = .satisfied := by
  rw [mainFact_eq] at h
  show (position f.f1 f.f2 f.f3 f.f6a.level).status = .satisfied ∧ cond2 f.f3 = .satisfied ∧
    cond3 f.f6a.level = .satisfied ∧
    (evidence f.f7 f.f9 (position f.f1 f.f2 f.f3 f.f6a.level).repsrc).status = .satisfied ∧
    cond5 f.f1 = .satisfied
  simp only at h
  generalize tracing _ _ _ _ _ _ = tr at h
  generalize (evidence f.f7 f.f9 (position f.f1 f.f2 f.f3 f.f6a.level).repsrc).status = c4 at *
  generalize (position f.f1 f.f2 f.f3 f.f6a.level).status = c1 at *
  generalize cond2 f.f3 = c2 at *
  generalize cond3 f.f6a.level = c3 at *
  generalize cond5 f.f1 = c5 at *
  revert h
  cases c1 <;> cases c2 <;> cases c3 <;> cases c4 <;> cases c5 <;> simp <;> split <;>
    (try split) <;> simp

/-! ## Property 1: a strong scam signal always gives the scam warning -/

/-- The scam-channel part, over all 504 cases of `afterMain` (kernel `decide`). -/
theorem afterMain_strong :
    ∀ (f1 : F1) (f10 : Option F10) (m : Verdict),
      (afterMain f1 .strong f10 m).1 = .scamWarning ∧ (afterMain f1 .strong f10 m).2.1 = none := by
  decide

/-- Only `strong` produces `scam_warning`, given a main-claim verdict that is not itself a
scam verdict (kernel `decide`). -/
theorem afterMain_scamWarning_iff :
    ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (m : Verdict),
      m ≠ .scamWarning → ((afterMain f1 f5 f10 m).1 = .scamWarning ↔ f5 = .strong) := by
  decide

/-- **强诈骗信号一律给诈骗警示，而且只给诈骗警示。**
A strong scam signal (F5 = `strong`, G2.12) always gives `verdict = scam_warning`, for every
value of the other eight facts (any stakes level, any position, evidence, lead, incidental
sentence): no nudge scope, `fact_verdict` null, `scam_verdict = scam_alert`, no trace
(`trace.needed = false`) and no trace scope. JS 397, 407, 413, 429, 431, 434;
G2.12, G2.12 追加款第一项, G2.13（一）（四）. -/
theorem strong_scam_warning (f : Facts) (h : f.f5 = .strong) :
    (decideClaim f).verdict = .scamWarning ∧
    (decideClaim f).nudgeScope = none ∧
    (decideClaim f).factVerdict = none ∧
    (decideClaim f).scamVerdict = .scamAlert ∧
    (decideClaim f).trace.needed = false ∧
    (decideClaim f).traceScope = none := by
  have hv := afterMain_strong f.f1 f.f10 (decideClaim f).mainFact
  rw [← h] at hv
  have hfv : (decideClaim f).factVerdict = none := by
    show (if f.f5 == F5.strong then none else _) = none
    simp [h]
  refine ⟨(verdict_eq f).trans hv.1, (nudgeScope_eq f).trans hv.2, hfv, ?_, ?_, ?_⟩
  · cases f with
    | mk f1 f2 f3 f5 f6a f7 f8 f9 f10 =>
      subst h
      rfl
  · show (if f.f5 == F5.strong && (tracing _ _ _ _ _ _ : Trace).needed then (_ : Trace) else (_ : Trace)).needed = false
    rw [h]
    generalize tracing _ _ _ _ _ _ = tr
    cases tr with
    | mk needed _ _ _ _ _ => cases needed <;> rfl
  · rw [traceScope_eq, hfv]
    simp

/-- **只有强诈骗信号才给诈骗警示**: `verdict = scam_warning` ⇔ F5 = `strong`. -/
theorem scamWarning_iff_strong (f : Facts) :
    (decideClaim f).verdict = .scamWarning ↔ f.f5 = .strong := by
  rw [verdict_eq]
  exact afterMain_scamWarning_iff f.f1 f.f5 f.f10 _ (mainFact_not_scam f).1

/-! ## Property 2: levels 0–3 never nudge (the incidental level-5 sentence aside) -/

/-- The level of every F6a impact, read through the nudge line: below the line (levels
0–3 and `none_fits`) ⇒ ③ fails (kernel `decide` over the 19 impacts). -/
theorem cond3_failed_of_below : ∀ a : F6a,
    atLeastNudgeLine a.level = false → cond3 a.level = .failed := by
  decide

/-- A level `n ≤ 3` is below the nudge line. -/
theorem below_of_le_3 {l : Option Nat} {n : Nat} (hl : l = some n) (hn : n ≤ 3) :
    atLeastNudgeLine l = false := by
  subst hl
  simp only [atLeastNudgeLine, nudgeLine]
  exact decide_eq_false (by omega)

/-- 后果不到 4 级（含“以上都不贴切”），主要说法一律不提醒 (G1.5, JS 292-294, 392). -/
theorem below_line_no_main_nudge (f : Facts) (h : atLeastNudgeLine f.f6a.level = false) :
    (decideClaim f).mainFact ≠ .nudge := by
  intro hm
  have h3 := (mainFact_nudge_conds f hm).2.2.1
  rw [c3_eq, cond3_failed_of_below f.f6a h] at h3
  cases h3

/-- The post-processing part (kernel `decide`, 504 cases): when the main claim is not
nudged (and, as always, not a scam verdict: `mainFact_not_scam`), the post is nudged
exactly when F10 = `yes_unsupported`, the post is read in full and there is no strong
scam signal. (Without `m ≠ scamWarning` the statement is false: `decide` refutes it at
m = `scam_warning`, F5 = `none`, which `decideClaim` never produces.) -/
theorem afterMain_nudge_iff_of_main_not_nudge :
    ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (m : Verdict),
      m ≠ .nudge → m ≠ .scamWarning →
      ((afterMain f1 f5 f10 m).1 = .nudge ↔
         (f10 = some .yesUnsupported ∧ f1 = .yes ∧ f5 ≠ .strong)) := by
  decide

/-- … and that nudge is on the incidental sentence (kernel `decide`, 504 cases). -/
theorem afterMain_scope_of_main_not_nudge :
    ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (m : Verdict),
      m ≠ .nudge → (afterMain f1 f5 f10 m).1 = .nudge →
      (afterMain f1 f5 f10 m).2.1 = some .incidentalSentence ∧
      (afterMain f1 f5 f10 m).2.2 = .satisfied := by
  decide

/-- Every nudge is on the main claim (which then was nudged) or on the incidental
sentence (kernel `decide`, 504 cases). -/
theorem afterMain_nudge_scope :
    ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (m : Verdict),
      (afterMain f1 f5 f10 m).1 = .nudge →
      (m = .nudge ∧ (afterMain f1 f5 f10 m).2.1 = some .mainClaim) ∨
      (f10 = some .yesUnsupported ∧ f1 = .yes ∧ f5 ≠ .strong ∧
        (afterMain f1 f5 f10 m).2.1 = some .incidentalSentence ∧
        (afterMain f1 f5 f10 m).2.2 = .satisfied) := by
  decide

/-- **后果 0–3 级的说法从不提醒（除附带五级句外）。**
If the stakes level of the claim is `n ≤ 3` (F6a ∈ {extra_care 1, health_safe_side 3,
view_public_affairs 3, ordinary_choice 2, one_person 2, nothing 0}) and the post has no
incidental unsupported level-5 sentence (the written exception: F10 ≠ `yes_unsupported`;
宪法5 第四款, G2.8 第十一项, G1.5 追加款), then the verdict is not `nudge` (G1.5:
“后果低于 4 一律不提醒”). -/
theorem levels_0_3_never_nudge (f : Facts) (n : Nat) (hl : f.f6a.level = some n) (hn : n ≤ 3)
    (hinc : f.f10 ≠ some .yesUnsupported) :
    (decideClaim f).verdict ≠ .nudge := by
  intro hv
  have hm := below_line_no_main_nudge f (below_of_le_3 hl hn)
  rw [verdict_eq] at hv
  exact hinc ((afterMain_nudge_iff_of_main_not_nudge f.f1 f.f5 f.f10 _ hm (mainFact_not_scam f).1).mp hv).1

/-- The same for every level below the nudge line, `none_fits` (level null) included. -/
theorem below_line_never_nudge (f : Facts) (h : atLeastNudgeLine f.f6a.level = false)
    (hinc : f.f10 ≠ some .yesUnsupported) :
    (decideClaim f).verdict ≠ .nudge := by
  intro hv
  have hm := below_line_no_main_nudge f h
  rw [verdict_eq] at hv
  exact hinc ((afterMain_nudge_iff_of_main_not_nudge f.f1 f.f5 f.f10 _ hm (mainFact_not_scam f).1).mp hv).1

/-- **The exception, exactly.** Below the nudge line the post is nudged **iff** it has an
incidental unsupported level-5 sentence (F10 = `yes_unsupported`), is read in full
(F1 = `yes`) and has no strong scam signal; that nudge is on the incidental sentence
(`nudge_scope = incidental_sentence`, `incidental.status = satisfied`), never on the main
claim. JS 406-410; 宪法5 第四款, G2.8 第十一项, G1.5 追加款, G2.2 追加款第五项,
G2.12 追加款第一项. -/
theorem below_line_nudge_iff_incidental (f : Facts) (h : atLeastNudgeLine f.f6a.level = false) :
    ((decideClaim f).verdict = .nudge ↔
       (f.f10 = some .yesUnsupported ∧ f.f1 = .yes ∧ f.f5 ≠ .strong)) ∧
    ((decideClaim f).verdict = .nudge →
       (decideClaim f).nudgeScope = some .incidentalSentence ∧
       (decideClaim f).incidental = .satisfied) := by
  have hm := below_line_no_main_nudge f h
  rw [verdict_eq, nudgeScope_eq, incidental_eq]
  exact ⟨afterMain_nudge_iff_of_main_not_nudge f.f1 f.f5 f.f10 _ hm (mainFact_not_scam f).1,
         afterMain_scope_of_main_not_nudge f.f1 f.f5 f.f10 _ hm⟩

/-- **每个提醒都在 4 级以上**: every nudge is either on the main claim, whose level is ≥ 4
(③ holds), or on the incidental sentence, which is level 5 by definition of F10
(G1.5 追加款: that sentence's conditions are judged on the sentence itself). -/
theorem nudge_is_at_least_level_4 (f : Facts) (hv : (decideClaim f).verdict = .nudge) :
    ((decideClaim f).nudgeScope = some .mainClaim ∧ atLeastNudgeLine (decideClaim f).level = true) ∨
    ((decideClaim f).nudgeScope = some .incidentalSentence ∧ f.f10 = some .yesUnsupported ∧
      (decideClaim f).incidental = .satisfied) := by
  rw [verdict_eq] at hv
  rcases afterMain_nudge_scope f.f1 f.f5 f.f10 _ hv with ⟨hm, hs⟩ | ⟨h10, _, _, hs, hi⟩
  · left
    refine ⟨(nudgeScope_eq f).trans hs, ?_⟩
    rw [level_eq]
    cases hl : atLeastNudgeLine f.f6a.level
    · exact absurd hm (below_line_no_main_nudge f hl)
    · rfl
  · exact Or.inr ⟨(nudgeScope_eq f).trans hs, h10, (incidental_eq f).trans hi⟩

/-- **The exception hypothesis cannot be dropped**: a level-0 post (F6a = `nothing`, a
`no_claim` main text) with one incidental unsupported level-5 sentence is nudged, on that
sentence. Concrete witness, checked by kernel `decide`. -/
theorem incidental_exception_is_real :
    let f : Facts := { f1 := .yes, f2 := .assertsOwn, f3 := .noClaim, f5 := .none,
                       f6a := .nothing, f7 := .lNone, f8 := .notSpecific, f9 := .none,
                       f10 := some .yesUnsupported }
    f.f6a.level = some 0 ∧ (decideClaim f).mainFact = .noNudge ∧
    (decideClaim f).verdict = .nudge ∧ (decideClaim f).nudgeScope = some .incidentalSentence := by
  decide

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a new axiom)

Only Lean's standard axioms appear: `propext` (derived `DecidableEq` instances, `simp`)
and `Quot.sound` (it enters through the `Enum (Option F10)` instance of `Facts.lean`, whose
completeness proof uses core list lemmas, and through `omega` in `below_of_le_3`). `sorryAx`
or a `native_decide` auxiliary axiom would change these messages and fail the build. -/

/-- info: 'LawLean.Scam.strong_scam_warning' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms strong_scam_warning

/-- info: 'LawLean.Scam.scamWarning_iff_strong' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms scamWarning_iff_strong

/-- info: 'LawLean.Scam.levels_0_3_never_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms levels_0_3_never_nudge

/-- info: 'LawLean.Scam.below_line_never_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms below_line_never_nudge

/-- info: 'LawLean.Scam.below_line_nudge_iff_incidental' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms below_line_nudge_iff_incidental

/-- info: 'LawLean.Scam.nudge_is_at_least_level_4' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nudge_is_at_least_level_4

/-- info: 'LawLean.Scam.incidental_exception_is_real' depends on axioms: [propext] -/
#guard_msgs in
#print axioms incidental_exception_is_real

end Scam
end LawLean
