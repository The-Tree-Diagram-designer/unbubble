import LawLean.Model

/-!
# 补充依据不会招来提醒 / Adding real evidence never creates a nudge

Over the whole offline single-claim space (all 12,640,320 `Facts`), about the model
`decideClaim` of law-program-1.18 mode v3.33 (`LawLean/Model.lean`).

## The orders (what "better evidence" means here)

**F7 依据, by the gap scale of G1.3.** G1.3 原文 grades the evidence the text shows for its
main factual claim in three steps: `L` = large gap (anything else: anyone's say-so, the
claimant's own figures, media relays, hearsay, “研究表明” with no identifiable study, …),
`P` = partial (an independent third party's specific estimate with a stated basis), `S` =
checkable primary evidence shown. `F7.evRank`: L 0 < P 1 < S 2 (via `F7.grade`, JS 130).
The law does **not** rank the nine L options against each other (the schema calls them
"informational"; `L_scope_exceeded` and `L_unseen_media` are kept apart only for tracing),
so two different options of the same grade are not comparable: `F7.EvLE x y` ⇔ `x = y` or
`x` has a strictly lower grade than `y`.

**F8 线索, by how checkable the lead is** (the F8 question: “主要说法有没有可以去查的具体
线索？”). `F8.leadRank`:
- 0, no lead an outsider can check: `not_specific` (没有可查的具体线索, G2.6, G2.9 要旨) and
  `private_internal` (只有当事人持有记录的内部事务; “点名不使它变成可查的公开来源”,
  G2.6 追加款第一项);
- 1, a named source that can only show “it was written so”: `named_weak_source`
  (G2.13 追加款);
- 2, a lead the tracer can check against records, exactly JS `TRACEABLE` (JS 206):
  `named_primary_source` (G2.9, G2.11), `public_record_expected` (G2.6 追加款第一项),
  `attribution_doubt` (G2.7 追加款第二项, G2.14（三）（四）).
`F8.LeadLE x y` ⇔ `x = y` or `x.leadRank < y.leadRank`.

**F9 亲身经历 (extension, not asked for):** G1.3 第 2 追加款treats the author's own
specific experience as first-hand testimony (“按一手证词处理，视为有依据”).
`F9.testimonyRank`: `own_event` 1, `none` / `generalised` 0.

All three are partial orders (`F7.evLE_order`, `F8.leadLE_order`, `F9.testLE_order`).
Since the order is a hypothesis of the theorems, any coarser choice (fewer comparable
pairs, e.g. leaving `attribution_doubt` or `private_internal` out of the lead scale) is
covered too.

## The theorems

- `evidence_never_creates_nudge` (**the property asked for**): other facts fixed, moving
  F7 and F8 up their orders never turns a verdict other than `nudge` into `nudge`.
- `evidence_never_creates_main_nudge`: the same for `main_fact_verdict`.
- `evidence_and_testimony_never_create_nudge`: the same with F9 → `own_event` added.
- Why it holds: a first-hand grade (S or P) or own testimony never lets the main claim be
  nudged (`mainFact_ne_nudge_of_firsthand`: ④ “缺一手依据” then fails, unless the REPSRC-1
  branch sets it, and that branch always sends the claim to tracing), and a more checkable
  lead can only send the claim to tracing instead of nudging it (JS 329, 332-336;
  `mainFact_lead_mono`).

## What the orders deliberately leave out (witnesses, `decide` on concrete inputs)

Same-grade F7 changes, `private_internal` → `not_specific` and F9 `none` → `generalised`
**can** create a nudge, so they cannot be added to the orders:
`scopeExceeded_creates_nudge`, `scopeExceeded_skips_internal_exemption`,
`unseenMedia_to_none_creates_nudge`, `internal_to_notSpecific_creates_nudge`,
`generalised_creates_nudge`. Each follows a written rule (see the docstrings).
A first-hand grade can still turn `no_nudge` into `needs_trace` (`firsthand_adds_trace`,
G2.13 追加款第二项): a trace, not a nudge.

For orientation only (an interpreted `#eval` run over all 12,640,320 inputs, **not** part
of the proof): changing one fact, a non-nudge verdict became `nudge` only for F7 S or P →
any L option; F7 one of the seven other L options → `L_scope_exceeded` (2,424 inputs each);
F7 `L_unseen_media` → one of those seven (168 each) or → `L_scope_exceeded` (2,592); F8 to a
lower lead rank, or `private_internal` → `not_specific` (1,176); F9 `own_event` → `none` or
`generalised`, or `none` → `generalised` (19,560). None of these is a step up the orders.

## Proof method (kernel-checked; no `native_decide`, no `sorry`)

- **Bridge lemmas by `rfl`** (`verdict_eq`, `mainFact_eq`): the kernel unfolds `decideClaim`
  itself, so the restatements here cannot drift from the model.
- **Kernel `decide`** on small finite spaces only: the post-processing (F1 × F5 × F10 ×
  two main-claim verdicts, 3,024 cases); the main-claim `if` chain (five statuses and five
  flags, 1,024); the evidence rule ④ (F7 × F9 × Bool, 66); the tracing rule in the nudge
  path with the lead changed (`quiet_tracing_lead`: 11 lead pairs × 3 grades × 2⁶ flags ×
  2 levels = 4,224 cases, `decide +kernel`); the 19 impacts; the three orders.
- **Structural steps** (`cases`, `simp`, `rfl`) to connect them. A kernel `decide` over all
  12,640,320 inputs would be far too slow.
-/

namespace LawLean

/-! ## The orders -/

/-- G1.3 gap scale of the F7 option: L (large gap) 0, P (partial) 1, S (checkable primary
evidence shown) 2. -/
def F7.evRank (x : F7) : Nat :=
  match x.grade with
  | .L => 0
  | .P => 1
  | .S => 2

/-- `y` is at least as good evidence as `x` (G1.3): the same option, or a higher grade. -/
def F7.EvLE (x y : F7) : Prop := x = y ∨ x.evRank < y.evRank

instance (x y : F7) : Decidable (F7.EvLE x y) := inferInstanceAs (Decidable (_ ∨ _))

/-- How checkable the F8 lead is: 0 no lead an outsider can check (`not_specific`,
`private_internal`), 1 a named source that can only show “it was written so”
(`named_weak_source`), 2 a lead the tracer can check (`TRACEABLE`, JS 206). -/
def F8.leadRank : F8 → Nat
  | .notSpecific | .privateInternal => 0
  | .namedWeakSource => 1
  | .namedPrimarySource | .publicRecordExpected | .attributionDoubt => 2

/-- `y` is at least as checkable a lead as `x`: the same option, or a higher rank. -/
def F8.LeadLE (x y : F8) : Prop := x = y ∨ x.leadRank < y.leadRank

instance (x y : F8) : Decidable (F8.LeadLE x y) := inferInstanceAs (Decidable (_ ∨ _))

/-- First-hand testimony (G1.3 第 2 追加款）: `own_event` 1, else 0. -/
def F9.testimonyRank : F9 → Nat
  | .ownEvent => 1
  | .generalised | .none => 0

/-- `y` is at least as much first-hand testimony as `x`. -/
def F9.TestLE (x y : F9) : Prop := x = y ∨ x.testimonyRank < y.testimonyRank

instance (x y : F9) : Decidable (F9.TestLE x y) := inferInstanceAs (Decidable (_ ∨ _))

/-- `F7.EvLE` is a partial order (reflexive, transitive, antisymmetric; kernel `decide`). -/
theorem F7.evLE_order :
    (∀ x : F7, F7.EvLE x x) ∧
    (∀ x y z : F7, F7.EvLE x y → F7.EvLE y z → F7.EvLE x z) ∧
    (∀ x y : F7, F7.EvLE x y → F7.EvLE y x → x = y) := by
  decide

/-- `F8.LeadLE` is a partial order (kernel `decide`). -/
theorem F8.leadLE_order :
    (∀ x : F8, F8.LeadLE x x) ∧
    (∀ x y z : F8, F8.LeadLE x y → F8.LeadLE y z → F8.LeadLE x z) ∧
    (∀ x y : F8, F8.LeadLE x y → F8.LeadLE y x → x = y) := by
  decide

/-- `F9.TestLE` is a partial order (kernel `decide`). -/
theorem F9.testLE_order :
    (∀ x : F9, F9.TestLE x x) ∧
    (∀ x y z : F9, F9.TestLE x y → F9.TestLE y z → F9.TestLE x z) ∧
    (∀ x y : F9, F9.TestLE x y → F9.TestLE y x → x = y) := by
  decide

namespace EvidenceThm

/-! ## Finite enumerations used by `decide` (named, local to this file) -/

instance evEnumVerdict : Enum Verdict where
  all := [.nudge, .noNudge, .notJudged, .needsTrace, .scamWarning, .scamVerify]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance evEnumGrade : Enum Grade where
  all := [.S, .P, .L]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance evEnumStatus : Enum Status where
  all := [.satisfied, .failed]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance evEnumBool : Enum Bool where
  all := [false, true]
  complete := by intro a; cases a <;> decide
  nodup := by decide

/-! ## Bridge lemmas (`rfl`: the kernel unfolds `decideClaim`) -/

/-- JS 397-423 (scam channel, incidental level-5 sentence) as a function of F1, F5, F10
and the main-claim verdict; the same code as the second half of `decideClaim`. -/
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

theorem afterMain_eq (f : Facts) :
    ((decideClaim f).verdict, (decideClaim f).nudgeScope, (decideClaim f).incidental) =
      afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact := rfl

theorem verdict_eq (f : Facts) :
    (decideClaim f).verdict = (afterMain f.f1 f.f5 f.f10 (decideClaim f).mainFact).1 :=
  congrArg Prod.fst (afterMain_eq f)

/-- The main-claim verdict (JS 396) from ⑤, the position record, ②, ③, ④ and the
trace record. -/
def mainOf (c5 : Status) (pos : Position) (c2 c3 c4 : Status) (tr : Trace) : Verdict :=
  let unmet := pos.status != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied
  if c5 == .failed || pos.unclear then .notJudged
  else if tr.shownOriginal then .needsTrace
  else if unmet then .noNudge
  else if tr.exempt || tr.unseenDoubt then .noNudge
  else if tr.needed then .needsTrace
  else .nudge

/-- The position record ①. Reads F1, F2, F3, F6a only. -/
def posOf (f : Facts) : Position := position f.f1 f.f2 f.f3 f.f6a.level

/-- The evidence record ④ (JS 310). Reads F7, F9 and the REPSRC-1 mark. -/
def evOf (f : Facts) : Evidence := evidence f.f7 f.f9 (posOf f).repsrc

/-- ①②③⑤ all satisfied (JS 316). -/
def othersOf (f : Facts) : Bool :=
  (posOf f).status == .satisfied && cond2 f.f3 == .satisfied &&
    cond3 f.f6a.level == .satisfied && cond5 f.f1 == .satisfied

/-- The trace record. The only place where F8 enters. -/
def trOf (f : Facts) : Trace :=
  tracing (othersOf f) (evOf f) (posOf f) (f.f8.read f.f6a.level) f.f6a.level
    f.f6a.exceptionL5

theorem mainFact_eq (f : Facts) : (decideClaim f).mainFact =
    mainOf (cond5 f.f1) (posOf f) (cond2 f.f3) (cond3 f.f6a.level) (evOf f).status (trOf f) :=
  rfl

/-! ## The post-processing is monotone in the main-claim verdict -/

/-- If the main claim of `m` is nudged whenever that of `m'` is, the post of `m` is nudged
whenever that of `m'` is (kernel `decide`, 4 · 3 · 7 · 6 · 6 = 3,024 cases). The hypothesis
`m ≠ scam_warning` holds for every main-claim verdict (`mainFact_ne_scamWarning`); without
it the statement is false (`decide` refutes it at m = `scam_warning`, F5 = `none`,
F10 = `yes_unsupported`, a main-claim verdict `decideClaim` never produces). -/
theorem afterMain_nudge_mono :
    ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (m m' : Verdict), m ≠ .scamWarning →
      (m' = .nudge → m = .nudge) →
      (afterMain f1 f5 f10 m').1 = .nudge → (afterMain f1 f5 f10 m).1 = .nudge := by
  decide

/-! ## The main-claim `if` chain -/

/-- The trace record lets the main claim through: none of the four flags that stop a nudge. -/
def quiet (tr : Trace) : Bool :=
  !tr.shownOriginal && !tr.exempt && !tr.unseenDoubt && !tr.needed

/-- What a nudge of the main claim needs (G1.5 “五条同时满足”, JS 388-395). -/
theorem mainOf_nudge_iff (c5 : Status) (pos : Position) (c2 c3 c4 : Status) (tr : Trace) :
    mainOf c5 pos c2 c3 c4 tr = .nudge ↔
      (pos.status == .satisfied && c2 == .satisfied && c3 == .satisfied &&
        c5 == .satisfied) = true ∧
      c4 = .satisfied ∧ pos.unclear = false ∧ quiet tr = true := by
  simp only [mainOf, quiet]
  generalize pos.status = st
  generalize pos.unclear = uncl
  generalize tr.shownOriginal = so
  generalize tr.exempt = ex
  generalize tr.unseenDoubt = ud
  generalize tr.needed = n
  revert c5 c2 c3 c4 st uncl so ex ud n
  decide

/-- The main-claim verdict is never a scam verdict (the scam channel comes after, JS 397). -/
theorem mainOf_ne_scamWarning (c5 : Status) (pos : Position) (c2 c3 c4 : Status)
    (tr : Trace) : mainOf c5 pos c2 c3 c4 tr ≠ .scamWarning := by
  simp only [mainOf]
  generalize pos.status = st
  generalize pos.unclear = uncl
  generalize tr.shownOriginal = so
  generalize (tr.exempt || tr.unseenDoubt) = eu
  generalize tr.needed = n
  revert c5 c2 c3 c4 st uncl so eu n
  decide

/-! ## Rule ④ and the tracing rule, on their own small spaces -/

/-- ④ is satisfied only with grade L and no own testimony, or in the REPSRC-1 branch
(JS 304-310; kernel `decide`, 11 · 3 · 2 = 66 cases). -/
theorem evidence_satisfied :
    ∀ (f7 : F7) (f9 : F9) (r : Bool), (evidence f7 f9 r).status = .satisfied →
      r = true ∨ (f7.grade = .L ∧ f9 ≠ .ownEvent) := by
  decide

/-- `tracing` reads only `repsrc` and `traceForced` of the position record. -/
theorem tracing_pos (o : Bool) (ev : Evidence) (pos : Position) (src : Source)
    (lvl : Option Nat) (exc : Bool) :
    tracing o ev pos src lvl exc =
      tracing o ⟨ev.status, ev.grade, ev.testimony, ev.scopeExceeded, ev.unseen⟩
        ⟨.satisfied, false, pos.repsrc, pos.traceForced⟩ src lvl exc := by
  cases ev; cases pos; rfl

/-- In the nudge path, the REPSRC-1 branch always sends the claim to tracing (JS 324). -/
theorem tracing_needed_of_repsrc (g : Grade) (t sc un tf exc : Bool) (src : Source)
    (lvl : Option Nat) :
    (tracing true ⟨.satisfied, g, t, sc, un⟩ ⟨.satisfied, false, true, tf⟩ src lvl exc).needed =
      true := rfl

/-- **The core step for F8** (kernel `decide`): in the nudge path (①②③⑤ and ④ satisfied,
so the level is 4 or 5), if the trace record lets the main claim through with lead `y`, it
does so with any less checkable lead `x`. 11 lead pairs × 3 grades × 2⁶ flags × 2 levels. -/
theorem quiet_tracing_lead :
    ∀ (x y : F8), x.leadRank < y.leadRank →
    ∀ (lvl : Option Nat), lvl ∈ [some 4, some 5] →
    ∀ (g : Grade) (t sc un rp tf exc : Bool),
      quiet (tracing true ⟨.satisfied, g, t, sc, un⟩ ⟨.satisfied, false, rp, tf⟩
        (y.read lvl) lvl exc) = true →
      quiet (tracing true ⟨.satisfied, g, t, sc, un⟩ ⟨.satisfied, false, rp, tf⟩
        (x.read lvl) lvl exc) = true := by
  decide +kernel

/-- ③ satisfied ⇒ level 4 or 5 (kernel `decide` over the 19 impacts). -/
theorem level_of_cond3 :
    ∀ a : F6a, cond3 a.level = .satisfied → a.level = some 4 ∨ a.level = some 5 := by
  decide

theorem mem_45 {l : Option Nat} (h : l = some 4 ∨ l = some 5) : l ∈ [some 4, some 5] := by
  rcases h with h | h <;> rw [h]
  · exact List.Mem.head _
  · exact List.Mem.tail _ (List.Mem.head _)

theorem grade_of_evRank : ∀ x y : F7, x.evRank < y.evRank → y.grade ≠ .L := by decide

theorem ownEvent_of_testimonyRank : ∀ x y : F9, x.testimonyRank < y.testimonyRank → y = .ownEvent := by
  decide

/-! ## The main claim -/

/-- **一手依据或亲身经历，主要说法不会被提醒.** With a first-hand grade (F7 = S or P) or the
author's own testimony (F9 = own_event), the main claim is never nudged: ④ “缺一手依据”
fails (G1.3, G1.3 第 2 追加款), except in the REPSRC-1 branch (G2.6 第 4 追加款第一项), which
sends the claim to tracing (JS 324). -/
theorem mainFact_ne_nudge_of_firsthand (f : Facts) (h : f.f7.grade ≠ .L ∨ f.f9 = .ownEvent) :
    (decideClaim f).mainFact ≠ .nudge := by
  intro hn
  rw [mainFact_eq, mainOf_nudge_iff] at hn
  obtain ⟨hothers, hc4, -, hq⟩ := hn
  have hr : (posOf f).repsrc = true := by
    rcases evidence_satisfied f.f7 f.f9 _ hc4 with hr | ⟨hg, h9⟩
    · exact hr
    · rcases h with h | h
      · exact absurd hg h
      · exact absurd h h9
  have ho : othersOf f = true := hothers
  have hneed : (trOf f).needed = true := by
    unfold trOf
    rw [ho, tracing_pos, hc4, hr]
    exact tracing_needed_of_repsrc _ _ _ _ _ _ _ _
  simp [quiet, hneed] at hq

/-- **A more checkable lead never creates a main-claim nudge** (F8 step). -/
theorem mainFact_lead_mono (f : Facts) (y : F8) (hxy : f.f8.leadRank < y.leadRank)
    (h : (decideClaim { f with f8 := y }).mainFact = .nudge) :
    (decideClaim f).mainFact = .nudge := by
  rw [mainFact_eq] at h ⊢
  change mainOf (cond5 f.f1) (posOf f) (cond2 f.f3) (cond3 f.f6a.level) (evOf f).status
    (tracing (othersOf f) (evOf f) (posOf f) (y.read f.f6a.level) f.f6a.level
      f.f6a.exceptionL5) = .nudge at h
  rw [mainOf_nudge_iff] at h ⊢
  obtain ⟨hothers, hc4, hun, hq⟩ := h
  refine ⟨hothers, hc4, hun, ?_⟩
  have ho : othersOf f = true := hothers
  have h3 : cond3 f.f6a.level = .satisfied := by
    simp only [othersOf, Bool.and_eq_true, beq_iff_eq] at ho
    exact ho.1.2
  have hlvl := mem_45 (level_of_cond3 f.f6a h3)
  unfold trOf
  rw [ho, tracing_pos, hc4] at hq ⊢
  exact quiet_tracing_lead f.f8 y hxy f.f6a.level hlvl _ _ _ _ _ _ _ hq

/-- Better evidence (F7, F8) and testimony (F9) never create a main-claim nudge. -/
theorem mainFact_evidence_mono (f : Facts) (e7 : F7) (e8 : F8) (e9 : F9)
    (h7 : F7.EvLE f.f7 e7) (h8 : F8.LeadLE f.f8 e8) (h9 : F9.TestLE f.f9 e9)
    (h : (decideClaim { f with f7 := e7, f8 := e8, f9 := e9 }).mainFact = .nudge) :
    (decideClaim f).mainFact = .nudge := by
  cases f with
  | mk f1 f2 f3 f5 f6a f7 f8 f9 f10 =>
    rcases h7 with rfl | h7
    · rcases h9 with rfl | h9
      · rcases h8 with rfl | h8
        · exact h
        · exact mainFact_lead_mono ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ e8 h8 h
      · exact absurd h (mainFact_ne_nudge_of_firsthand ⟨f1, f2, f3, f5, f6a, f7, e8, e9, f10⟩
          (Or.inr (ownEvent_of_testimonyRank f9 e9 h9)))
    · exact absurd h (mainFact_ne_nudge_of_firsthand ⟨f1, f2, f3, f5, f6a, e7, e8, e9, f10⟩
        (Or.inl (grade_of_evRank f7 e7 h7)))

end EvidenceThm

open EvidenceThm in
/-- **补充依据不会招来主要说法的提醒** (main_fact_verdict). Other facts fixed, moving F7 up
the G1.3 grades and F8 up the lead scale never turns a main-claim verdict other than
`nudge` into `nudge`. -/
theorem evidence_never_creates_main_nudge (f : Facts) (e7 : F7) (e8 : F8)
    (h7 : F7.EvLE f.f7 e7) (h8 : F8.LeadLE f.f8 e8) :
    (decideClaim f).mainFact ≠ .nudge →
      (decideClaim { f with f7 := e7, f8 := e8 }).mainFact ≠ .nudge :=
  fun hf hf' => hf (mainFact_evidence_mono f e7 e8 f.f9 h7 h8 (Or.inl rfl) hf')

open EvidenceThm in
/-- **补充依据不会招来提醒：其他事实不变，依据（F7）往一手依据方向改、线索（F8）往可查方向改，
原来不提醒的帖子不会因此变成提醒。**

**Adding real evidence never creates a nudge.** For every input `f` of the single-claim
space and every `e7`, `e8` with `F7.EvLE f.f7 e7` (the same F7 option, or a higher G1.3
grade: L → P → S) and `F8.LeadLE f.f8 e8` (the same F8 option, or a more checkable lead:
no checkable lead → weak named source → a lead the tracer can check), if the verdict of
`f` is not `nudge`, the verdict with F7 := e7 and F8 := e8 (the other seven facts
unchanged) is not `nudge` either. G1.3, G2.7, G2.9, G2.13 追加款第二项; condition ④. -/
theorem evidence_never_creates_nudge (f : Facts) (e7 : F7) (e8 : F8)
    (h7 : F7.EvLE f.f7 e7) (h8 : F8.LeadLE f.f8 e8) :
    (decideClaim f).verdict ≠ .nudge →
      (decideClaim { f with f7 := e7, f8 := e8 }).verdict ≠ .nudge := by
  intro hf hf'
  apply hf
  rw [verdict_eq] at hf' ⊢
  exact afterMain_nudge_mono f.f1 f.f5 f.f10 _ _
    (by rw [mainFact_eq]; exact mainOf_ne_scamWarning _ _ _ _ _ _)
    (fun hm => mainFact_evidence_mono f e7 e8 f.f9 h7 h8 (Or.inl rfl) hm) hf'

open EvidenceThm in
/-- **补充依据或本人亲历都不会招来提醒** (extension): as `evidence_never_creates_nudge`, with
F9 also allowed to move to `own_event` (first-hand testimony, G1.3 第 2 追加款）. -/
theorem evidence_and_testimony_never_create_nudge (f : Facts) (e7 : F7) (e8 : F8) (e9 : F9)
    (h7 : F7.EvLE f.f7 e7) (h8 : F8.LeadLE f.f8 e8) (h9 : F9.TestLE f.f9 e9) :
    (decideClaim f).verdict ≠ .nudge →
      (decideClaim { f with f7 := e7, f8 := e8, f9 := e9 }).verdict ≠ .nudge := by
  intro hf hf'
  apply hf
  rw [verdict_eq] at hf' ⊢
  exact afterMain_nudge_mono f.f1 f.f5 f.f10 _ _
    (by rw [mainFact_eq]; exact mainOf_ne_scamWarning _ _ _ _ _ _)
    (fun hm => mainFact_evidence_mono f e7 e8 e9 h7 h8 h9 hm) hf'

/-! ## What the orders leave out: same-rank changes can create a nudge (witnesses)

All five use one post: read in full, the author's own assertion, a checkable fact, no scam
signal, stakes level 4 (F6a = `own_money`), no incidental sentence. -/

/-- 依据越界跳过溯源 (G2.13（一）（六）, G2.15（七）, JS 325): `L_none` → `L_scope_exceeded`
(both grade L) turns `needs_trace` (a named source to trace, G2.9) into `nudge`: whatever the
source says, the claim goes beyond it. -/
theorem scopeExceeded_creates_nudge :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .namedPrimarySource, .none, none⟩).verdict = .needsTrace ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lScopeExceeded,
      .namedPrimarySource, .none, none⟩).verdict = .nudge := by
  decide

/-- The scope-exceeded skip (JS 325) also comes before the internal-matter exemption
(G2.6 追加款第一项, JS 327): at level 4 with F8 = `private_internal`, `L_none` gives
`no_nudge` (exempt) and `L_scope_exceeded` gives `nudge`. -/
theorem scopeExceeded_skips_internal_exemption :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .privateInternal, .none, none⟩).verdict = .noNudge ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lScopeExceeded,
      .privateInternal, .none, none⟩).verdict = .nudge := by
  decide

/-- 依据在看不见的媒体里 = 拿不准，按不提醒一边 (G2.2 追加款第三项, JS 331):
`L_unseen_media` → `L_none` (both grade L) turns `no_nudge` into `nudge`. -/
theorem unseenMedia_to_none_creates_nudge :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lUnseenMedia,
      .notSpecific, .none, none⟩).verdict = .noNudge ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .notSpecific, .none, none⟩).verdict = .nudge := by
  decide

/-- 内部事务例外 (G2.6 追加款第一项, JS 327; level 4 only, G2.6 第 2 追加款第五项):
`private_internal` → `not_specific` (both lead rank 0) turns `no_nudge` into `nudge`. -/
theorem internal_to_notSpecific_creates_nudge :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .privateInternal, .none, none⟩).verdict = .noNudge ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .notSpecific, .none, none⟩).verdict = .nudge := by
  decide

/-- 拿个人经历推到群体 = 越界 (G2.15 追加款第一项, JS 305): F9 `none` → `generalised`
turns `needs_trace` into `nudge` (so `generalised` is not “more testimony” than `none`). -/
theorem generalised_creates_nudge :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .namedPrimarySource, .none, none⟩).verdict = .needsTrace ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lNone,
      .namedPrimarySource, .generalised, none⟩).verdict = .nudge := by
  decide

/-- Not a nudge, but worth knowing: a first-hand grade can turn `no_nudge` into
`needs_trace` (G2.13 追加款第二项, JS 341-344: shown originals at level ≥ 4 are traced). -/
theorem firsthand_adds_trace :
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .lUnseenMedia,
      .notSpecific, .none, none⟩).verdict = .noNudge ∧
    (decideClaim ⟨.yes, .assertsOwn, .fact, .none, .ownMoney, .S,
      .notSpecific, .none, none⟩).verdict = .needsTrace := by
  decide

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a
new axiom) -/

/-- info: 'LawLean.evidence_never_creates_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms evidence_never_creates_nudge

/-- info: 'LawLean.evidence_never_creates_main_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms evidence_never_creates_main_nudge

/-- info: 'LawLean.evidence_and_testimony_never_create_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms evidence_and_testimony_never_create_nudge

/-- info: 'LawLean.EvidenceThm.quiet_tracing_lead' depends on axioms: [propext] -/
#guard_msgs in
#print axioms EvidenceThm.quiet_tracing_lead

/-- info: 'LawLean.F7.evLE_order' depends on axioms: [propext] -/
#guard_msgs in
#print axioms F7.evLE_order

/-- info: 'LawLean.F8.leadLE_order' depends on axioms: [propext] -/
#guard_msgs in
#print axioms F8.leadLE_order

/-- info: 'LawLean.F9.testLE_order' depends on axioms: [propext] -/
#guard_msgs in
#print axioms F9.testLE_order

/-- info: 'LawLean.scopeExceeded_creates_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms scopeExceeded_creates_nudge

/-- info: 'LawLean.scopeExceeded_skips_internal_exemption' depends on axioms: [propext] -/
#guard_msgs in
#print axioms scopeExceeded_skips_internal_exemption

/-- info: 'LawLean.unseenMedia_to_none_creates_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms unseenMedia_to_none_creates_nudge

/-- info: 'LawLean.internal_to_notSpecific_creates_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms internal_to_notSpecific_creates_nudge

/-- info: 'LawLean.generalised_creates_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms generalised_creates_nudge

/-- info: 'LawLean.firsthand_adds_trace' depends on axioms: [propext] -/
#guard_msgs in
#print axioms firsthand_adds_trace

end LawLean
