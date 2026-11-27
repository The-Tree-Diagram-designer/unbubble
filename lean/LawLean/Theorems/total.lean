import LawLean.Model

/-!
# Totality and determinism of the v3.33 single-claim decision; the enumeration list

每个输入恰好得到一个结论，结论永远是六种之一、不会走到 JS 的报错分支；枚举表里每个输入恰好出现一次。

Every input gets exactly one conclusion; the conclusion is always one of the six verdicts
and never reaches an error branch of the JS program; the fixed enumeration list holds
every input exactly once (12,640,320 entries).

## What "never an error" means here

The JS law program (law-program-1.18, mode v3.33) can fail on an input in three ways:

1. `validateFacts` (JS 156) and `unhandled()` (JS 234, 246, 274, 286, 300, 301, 340, 423)
   throw on a fact value without a rule. In the model the input types hold only the
   values that have a rule (`LawLean/Facts.lean`), and `decideClaim` is a plain
   (non-`partial`) Lean definition, so it is total: every input has a value. There is no
   "error" or "unset" constructor in `Verdict` (`verdicts_complete`, `verdicts_nodup`).
2. The channel guard of JS 432 throws when `verdict ≠ combineChannelsV325(fact_verdict,
   scam_verdict)`. The model computes that check as `Decision.guardOk`; the enumerator
   only counted it at run time (0 failures). **Here it is proved for every input**
   (`guard_holds`), through `mainFact_mem` (the main-claim verdict is never a scam
   verdict) and a factorisation of `decideClaim` (`channels_eq`). `channels_guard_needs_range`
   shows the range lemma is really needed: with a scam verdict as main verdict the guard
   would fail.
3. Beyond the verdict: the stakes level is always `none` (JS null) or 0–5 (`level_mem`),
   so its character in the comparison code (`LawLean/Code.lean`) is always `u` or a digit.

Also proved: every one of the six verdicts is reached by some input (`verdict_reachable`,
explicit witnesses that the kernel evaluates; this also shows `decideClaim` really
reduces, it is not an opaque / `partial` constant).

## Proof method

Kernel-checked only: `decide` over small finite sub-spaces (at most 336 cases: F1 × F5 ×
F10 × the four main verdicts), `cases`, `rfl` (definitional unfolding of `decideClaim`),
and a few `simp` / `rw` steps with core list lemmas. **No `native_decide`**, no `sorry`;
the axiom guards at the end make the build fail otherwise. A kernel `decide` over all
12,640,320 inputs at once is not used (far too slow for the kernel); the factorisation
reduces the guard to a 336-case check instead.

`decideClaim` is not modified: `channels` below is a copy of its last part (JS 397-431)
with the main-claim verdict as a parameter, and `channels_eq` proves, by unfolding, that
the copy returns exactly what `decideClaim` returns, so the copy cannot drift from the model.

Sensitivity (checked in a scratch copy, then deleted): changing the
`fact_verdict` rule of JS 429 in both `Model.lean` and `channels` (incidental-only
trace → `no_nudge`) makes `channels_guard` fail (`decide` proves it false); changing
only `Model.lean` (JS 420 without `not_judged`) makes `channels_eq` fail.
-/

namespace LawLean.Total

open LawLean

/-! ## The value sets -/

/-- The six verdicts (order of the enumerator's summary line). -/
def verdicts : List Verdict :=
  [.nudge, .noNudge, .notJudged, .needsTrace, .scamWarning, .scamVerify]

/-- The four verdicts the fact rules give the main claim (`main_fact_verdict`, JS 396). -/
def factVerdicts : List Verdict := [.nudge, .noNudge, .notJudged, .needsTrace]

/-- The stakes levels the code can print (`stakes.level`: JS null or 0–5). -/
def levels : List (Option Nat) := [none, some 0, some 1, some 2, some 3, some 4, some 5]

/-- 结论类型恰好六种，没有“出错”或“未定”值。
`Verdict` has exactly the six JS verdicts and no error / unset value. -/
theorem verdicts_complete : ∀ v : Verdict, v ∈ verdicts := by
  intro v; cases v <;> decide

/-- 六种结论互不相同。 The six verdicts are pairwise distinct. -/
theorem verdicts_nodup : verdicts.Nodup := by decide

/-! ## (1) Totality and determinism -/

/-- 对每个输入，裁决函数都有结果，而且结果唯一（全函数、确定性）。
For every input, `decideClaim` returns a decision, and exactly one (total, deterministic). -/
theorem decideClaim_total (f : Facts) :
    ∃ d : Decision, decideClaim f = d ∧ ∀ d' : Decision, decideClaim f = d' → d' = d :=
  ⟨decideClaim f, rfl, fun _ h => h.symm⟩

/-- 对每个输入，结论恰好一个。
For every input there is exactly one verdict. -/
theorem verdict_exactly_one (f : Facts) :
    ∃ v : Verdict, (decideClaim f).verdict = v ∧ ∀ v' : Verdict, (decideClaim f).verdict = v' → v' = v :=
  ⟨(decideClaim f).verdict, rfl, fun _ h => h.symm⟩

/-! ## (2) Never an error value -/

/-- 对每个输入，结论是六种之一。
For every input the verdict is one of the six. -/
theorem verdict_mem (f : Facts) : (decideClaim f).verdict ∈ verdicts :=
  verdicts_complete _

/-- The if-chain of the main-claim verdict (JS 390-395) with its five tests as parameters. -/
def mainOf (notJudged shownOriginal unmet noTrace needed : Bool) : Verdict :=
  if notJudged then .notJudged
  else if shownOriginal then .needsTrace
  else if unmet then .noNudge
  else if noTrace then .noNudge
  else if needed then .needsTrace
  else .nudge

theorem mainOf_mem : ∀ a b c d e : Bool, mainOf a b c d e ∈ factVerdicts := by decide

/-- 主要说法的事实结论永远是“提醒 / 不提醒 / 不判断 / 待溯源”之一，不会是诈骗结论。
For every input the main-claim verdict (`main_fact_verdict`) is nudge, no_nudge,
not_judged or needs_trace, never a scam verdict. -/
theorem mainFact_mem (f : Facts) : (decideClaim f).mainFact ∈ factVerdicts :=
  mainOf_mem _ _ _ _ _

/-- The last part of `decideClaim` (JS 397-431: scam channel, incidental level-5
sentence, the two channels), copied from `LawLean/Model.lean` with the main-claim verdict
`mainFact` as a parameter; returns (`verdict`, `fact_verdict`, `scam_verdict`).
`channels_eq` proves it agrees with `decideClaim`. -/
def channels (f1 : F1) (f5 : F5) (f10 : Option F10) (mainFact : Verdict) :
    Verdict × Option Verdict × ScamVerdict :=
  let v1 : Verdict :=
    match f5 with
    | .strong => .scamWarning
    | .check => if mainFact == .nudge then .nudge else .scamVerify
    | .none => mainFact
  let mainScope : Option Scope := if v1 == .nudge then some .mainClaim else none
  let (verdict, _nudgeScope, inc) : Verdict × Option Scope × IncStatus :=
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
  let factVerdict : Option Verdict :=
    if f5 == .strong then none
    else if mainFact == .nudge || inc == .satisfied then some .nudge
    else if inc == .needsTrace && mainFact != .needsTrace then some .needsTrace
    else some mainFact
  let scamVerdict : ScamVerdict :=
    match f5 with
    | .strong => .scamAlert
    | .check => .scamVerifyPrompt
    | .none => .none
  (verdict, factVerdict, scamVerdict)

/-- `decideClaim` factors through `channels`: its verdict and two channels depend on the
input only through F1, F5, F10 and the main-claim verdict. -/
theorem channels_eq (f : Facts) :
    ((decideClaim f).verdict, (decideClaim f).factVerdict, (decideClaim f).scamVerdict) =
      channels f.f1 f.f5 f.f10 (decideClaim f).mainFact := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  cases f5 <;> (cases f10 with | none => rfl | some x => cases x <;> rfl)

/-- The guard of JS 432 holds for every F1, F5, F10 and every main-claim verdict the fact
rules can give (4 × 3 × 7 × 4 = 336 cases, kernel `decide`). -/
theorem channels_guard : ∀ f1 : F1, ∀ f5 : F5, ∀ f10 : Option F10, ∀ m ∈ factVerdicts,
    combineChannelsV325 (channels f1 f5 f10 m).2.1 (channels f1 f5 f10 m).2.2 =
      some (channels f1 f5 f10 m).1 := by
  decide

/-- The range lemma `mainFact_mem` is needed: were the main-claim verdict a scam verdict,
the guard would fail (F1 = yes, F5 = none, F10 = yes_relayed_named). -/
theorem channels_guard_needs_range :
    combineChannelsV325 (channels .yes .none (some .yesRelayedNamed) .scamVerify).2.1
        (channels .yes .none (some .yesRelayedNamed) .scamVerify).2.2 ≠
      some (channels .yes .none (some .yesRelayedNamed) .scamVerify).1 := by
  decide

/-- 对每个输入，JS 432 行的通道一致性检查都成立（JS 不会在那里抛异常）：
结论 = combineChannelsV325(事实通道, 诈骗通道)。
For every input the JS 432 guard holds (`verdict = combineChannelsV325(fact_verdict,
scam_verdict)`), so the JS never throws there; proved, not only counted by the enumerator. -/
theorem guard_holds (f : Facts) : (decideClaim f).guardOk = true := by
  have h := channels_guard f.f1 f.f5 f.f10 _ (mainFact_mem f)
  rw [← channels_eq f] at h
  exact beq_iff_eq.mpr h

/-- 对每个输入，后果等级是空（以上都不贴切）或 0–5 级。
For every input the stakes level is `none` (JS null) or 0–5. -/
theorem level_mem (f : Facts) : (decideClaim f).level ∈ levels := by
  -- `(decideClaim f).level` is `f.f6a.level` by definition; 19 cases via the level table
  -- (`simp`, not `decide`: deciding `∈` on `List (Option Nat)` pulls in `Classical.choice`)
  show f.f6a.level ∈ levels
  rw [F6a.level_table]
  cases f.f6a <;> simp [F6a.levelTable, levels]

/-! ### Every verdict occurs (no verdict is dead code) -/

/-- 六种结论每一种都会出现：给出具体输入。
Each of the six verdicts is the verdict of some input (explicit witnesses, kernel `decide`). -/
theorem verdict_reachable : ∀ v : Verdict, ∃ f : Facts, (decideClaim f).verdict = v := by
  intro v
  cases v
  · -- nudge: own assertion of a level-5 fact with no first-hand evidence and no lead
    exact ⟨⟨.yes, .assertsOwn, .fact, .none, .medDrugs, .lNone, .notSpecific, .none, none⟩, by decide⟩
  · -- no_nudge: first-hand testimony (own event)
    exact ⟨⟨.yes, .assertsOwn, .fact, .none, .medDrugs, .S, .namedPrimarySource, .ownEvent, none⟩, by decide⟩
  · -- not_judged: the author's position is unclear
    exact ⟨⟨.yes, .unclear, .fact, .none, .medDrugs, .S, .namedPrimarySource, .ownEvent, none⟩, by decide⟩
  · -- needs_trace: no first-hand evidence but a named primary source
    exact ⟨⟨.yes, .assertsOwn, .fact, .none, .medDrugs, .lNone, .namedPrimarySource, .none, none⟩, by decide⟩
  · -- scam_warning: strong scam signal
    exact ⟨⟨.yes, .assertsOwn, .fact, .strong, .medDrugs, .S, .namedPrimarySource, .ownEvent, none⟩, by decide⟩
  · -- scam_verify: scam check signal, main claim not nudged
    exact ⟨⟨.yes, .assertsOwn, .fact, .check, .medDrugs, .S, .namedPrimarySource, .ownEvent, none⟩, by decide⟩

/-! ## (3) The enumeration list -/

theorem length_flatMap_const {α β : Type} (l : List α) (g : α → List β) (n : Nat)
    (h : ∀ a, (g a).length = n) : (l.flatMap g).length = l.length * n := by
  induction l with
  | nil => simp
  | cons a l ih => simp [List.flatMap_cons, h, ih, Nat.succ_mul, Nat.add_comm]

/-- 枚举表共有 12,640,320 项。
The fixed enumeration list `Facts.all` has 4 · 8 · 5 · 3 · 11 · 6 · 3 · 7 · 19 =
12,640,320 entries. -/
theorem all_length : Facts.all.length = 12640320 := by
  simp only [Facts.all, List.length_flatMap, List.length_map, List.map_const',
    List.sum_replicate_nat]
  decide

/-- 每个输入在枚举表里恰好出现一次。
Every input appears in the fixed enumeration list `Facts.all` exactly once. -/
theorem all_count (f : Facts) : Facts.all.count f = 1 := by
  simp [List.Nodup.count Facts.nodup_all, Facts.mem_all f]

/-! ## The whole property in one statement -/

/-- 总定理：每个输入恰好一个结论、属六种之一、主要说法的结论不是诈骗结论、JS 432 检查成立、
在枚举表里恰好出现一次。
For every input: exactly one verdict; it is one of the six; the main-claim verdict is a
fact verdict; the JS 432 guard holds; the input appears exactly once in `Facts.all`. -/
theorem total (f : Facts) :
    (∃ v : Verdict, (decideClaim f).verdict = v ∧
      ∀ v' : Verdict, (decideClaim f).verdict = v' → v' = v) ∧
    (decideClaim f).verdict ∈ verdicts ∧
    (decideClaim f).mainFact ∈ factVerdicts ∧
    (decideClaim f).guardOk = true ∧
    (decideClaim f).level ∈ levels ∧
    Facts.all.count f = 1 :=
  ⟨verdict_exactly_one f, verdict_mem f, mainFact_mem f, guard_holds f, level_mem f,
   all_count f⟩

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a
non-standard axiom; `propext` and `Quot.sound` are Lean's standard axioms) -/

/-- info: 'LawLean.Total.verdicts_complete' depends on axioms: [propext] -/
#guard_msgs in
#print axioms verdicts_complete

/-- info: 'LawLean.Total.verdicts_nodup' does not depend on any axioms -/
#guard_msgs in
#print axioms verdicts_nodup

/-- info: 'LawLean.Total.decideClaim_total' depends on axioms: [propext] -/
#guard_msgs in
#print axioms decideClaim_total

/-- info: 'LawLean.Total.verdict_exactly_one' depends on axioms: [propext] -/
#guard_msgs in
#print axioms verdict_exactly_one

/-- info: 'LawLean.Total.verdict_mem' depends on axioms: [propext] -/
#guard_msgs in
#print axioms verdict_mem

/-- info: 'LawLean.Total.mainFact_mem' depends on axioms: [propext] -/
#guard_msgs in
#print axioms mainFact_mem

/-- info: 'LawLean.Total.channels_eq' depends on axioms: [propext] -/
#guard_msgs in
#print axioms channels_eq

/-- info: 'LawLean.Total.channels_guard' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms channels_guard

/-- info: 'LawLean.Total.channels_guard_needs_range' does not depend on any axioms -/
#guard_msgs in
#print axioms channels_guard_needs_range

/-- info: 'LawLean.Total.guard_holds' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms guard_holds

/-- info: 'LawLean.Total.level_mem' depends on axioms: [propext] -/
#guard_msgs in
#print axioms level_mem

/-- info: 'LawLean.Total.verdict_reachable' depends on axioms: [propext] -/
#guard_msgs in
#print axioms verdict_reachable

/-- info: 'LawLean.Total.all_length' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms all_length

/-- info: 'LawLean.Total.all_count' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms all_count

/-- info: 'LawLean.Total.total' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms total

end LawLean.Total
