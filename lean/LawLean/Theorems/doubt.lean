import LawLean.Doubt
import LawLean.Theorems.scam
import LawLean.Theorems.total
import LawLean.Theorems.multi

/-!
# The doubt layer (doubt-cut-1 + `decideUnsure`): what doubt can and cannot do

About `decideUnsure` / `decideApp` (`LawLean/Doubt.lean`; JS 805, G2.13 追加款第三项
“拿不准的按不提醒的一边认定”, its level-5 exception, G2.12 第 3 追加款第二项), for every
single-claim input and every set of doubted facts:

1. **强诈骗信号不会因拿不准被削弱** — `strong_never_weakened`, `app_strong_never_weakened`:
   F5 = strong and F5 not marked unsure (doubt-cut-1 never marks F5) ⇒ `scam_warning`, null
   fact channel, whatever else is doubted. `f5_doubt_would_weaken` shows the rule
   "F5 is never unsure" is what guarantees it: with F5 marked, JS B6 drops the warning.
2. **拿不准不会凭空造出提醒** — `unsure_nudge_reading`: if the doubt rule nudges, then either
   the answer as given (the top reading) nudges, or the claim is a **level-5 exception**
   claim and some reading that differs from the given answer **only in doubted facts**
   nudges (the G2.13 追加款第三项 exception: at level 5 a doubt about the evidence / the lead
   is read on the nudge side, JS 829-851). `unsure_nudge_below_exception`: outside the
   level-5 exception, a doubt-rule nudge is always a nudge of the top reading.
   `f5_doubt_creates_nudge`: with F5 marked (not allowed by doubt-cut-1) a nudge can appear
   that the given answer does not have.
3. Without doubted facts the doubt rule is the plain decision (`unsure_none`).

Proofs: unfolding `decideUnsure` and case analysis on its branches; the per-claim facts are
the proved lemmas of `scam.lean` / `total.lean` / `multi.lean` (scam channel, the JS 432
guard), plus one congruence lemma (the decision reads F8 only through `F8.read`).
-/

namespace LawLean
namespace DoubtThm

open Total Multi

/-! ## Facts about one decision -/

/-- The fact channel (JS 429), written out (`rfl`). -/
theorem factVerdict_eq (g : Facts) : (decideClaim g).factVerdict =
    (if g.f5 == .strong then none
     else if (decideClaim g).mainFact == .nudge || (decideClaim g).incidental == .satisfied then
       some .nudge
     else if (decideClaim g).incidental == .needsTrace && (decideClaim g).mainFact != .needsTrace then
       some .needsTrace
     else some (decideClaim g).mainFact) := rfl

/-- A main-claim or incidental nudge without a strong scam signal is a post nudge. -/
theorem verdict_nudge_of (g : Facts) (h5 : g.f5 ≠ .strong)
    (h : (decideClaim g).mainFact = .nudge ∨ (decideClaim g).incidental = .satisfied) :
    (decideClaim g).verdict = .nudge := by
  have hg := guard_holds g
  simp only [Decision.guardOk, beq_iff_eq] at hg
  have hfv : (decideClaim g).factVerdict = some .nudge := by
    rw [factVerdict_eq]
    have : (g.f5 == .strong) = false := by cases hf : g.f5 <;> simp_all
    rw [this]
    rcases h with h | h <;> simp [h]
  rw [hfv, scamVerdict_eq] at hg
  have := (combine_nudge_iff (some .nudge) (scamOf g.f5)).mpr
    ⟨by cases hf : g.f5 <;> simp_all [scamOf], rfl⟩
  rw [this] at hg
  exact (Option.some.inj hg).symm

/-- The decision reads F8 only through `F8.read` (JS 253). -/
theorem decideClaim_f8_congr (f : Facts) (x : F8) (h : x.read f.f6a.level = f.f8.read f.f6a.level) :
    decideClaim { f with f8 := x } = decideClaim f := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  simp only at h
  unfold decideClaim
  simp only [h]

/-! ## 1. A strong scam signal is never weakened -/

/-- Without doubted facts the doubt rule is the plain decision. -/
theorem unsure_none (f : Facts) :
    decideUnsure f ({} : Unsure) = UnsureOut.mk (some (decideClaim f).verdict)
      (decideClaim f).factVerdict (decideClaim f).mainFact (decideClaim f).nudgeScope false := by
  rfl

theorem preFacts_f5 (f : Facts) (u : Unsure) (h5 : u.f5 = false) : (preFacts f u).f5 = f.f5 := by
  simp [preFacts, h5]

/-- **强诈骗信号不会因拿不准被削弱。** F5 = strong and F5 not marked ⇒ the doubt rule gives
`scam_warning` and a null fact channel, whatever other facts are doubted. -/
theorem strong_never_weakened (f : Facts) (u : Unsure) (h5 : u.f5 = false)
    (hs : f.f5 = .strong) :
    (decideUnsure f u).verdict = some .scamWarning ∧ (decideUnsure f u).factVerdict = none := by
  have hp : (preFacts f u).f5 = .strong := (preFacts_f5 f u h5).trans hs
  have hd := Scam.strong_scam_warning (preFacts f u) hp
  unfold decideUnsure
  split
  · exact ⟨congrArg some hd.1, hd.2.2.1⟩
  · simp only [hd.2.2.2.1]
    exact ⟨rfl, rfl⟩

/-- The same for the app (doubt-cut-1 never marks F5). -/
theorem app_strong_never_weakened (f : Facts) (r : Runners) (hs : f.f5 = .strong) :
    (decideApp f r).verdict = some .scamWarning ∧ (decideApp f r).factVerdict = none :=
  strong_never_weakened f (marks f r) rfl hs

/-- An answer: strong scam signal, and an own level-5 claim without evidence. -/
def scamAnswer : Facts :=
  { f1 := .yes, f2 := .assertsOwn, f3 := .fact, f5 := .strong, f6a := .medDrugs, f7 := .lNone,
    f8 := .notSpecific, f9 := .none, f10 := none }

/-- **Why F5 must never be unsure**: had F5 been marked (JS B6, G2.12 第 3 追加款第二项),
the warning would go, and the doubt rule would nudge a post whose given answer only gets
the scam warning. -/
theorem f5_doubt_would_weaken :
    (decideClaim scamAnswer).verdict = .scamWarning ∧
    (decideUnsure scamAnswer { f5 := true, f7 := true }).verdict = some .nudge := by
  decide

/-! ## 2. Doubt never creates a nudge out of nothing -/

/-- `g` differs from `f` only in facts marked unsure (F5: never). -/
def Agree (u : Unsure) (f g : Facts) : Prop :=
  (u.f1 = false → g.f1 = f.f1) ∧ (u.f2 = false → g.f2 = f.f2) ∧ (u.f3 = false → g.f3 = f.f3) ∧
  g.f5 = f.f5 ∧ (u.f6a = false → g.f6a = f.f6a) ∧ (u.f7 = false → g.f7 = f.f7) ∧
  (u.f8 = false → g.f8 = f.f8) ∧ (u.f9 = false → g.f9 = f.f9) ∧ (u.f10 = false → g.f10 = f.f10)

theorem agree_pre (f : Facts) (u : Unsure) (h5 : u.f5 = false) : Agree u f (preFacts f u) := by
  refine ⟨fun _ => rfl, fun _ => rfl, ?_, preFacts_f5 f u h5, fun _ => rfl, fun _ => rfl, ?_,
    fun _ => rfl, fun _ => rfl⟩
  · intro h; simp [preFacts, h]
  · intro h; simp [preFacts, h]

/-- The pre-block changes nothing outside the level-5 exception (F8 `named_weak_source` reads
as `named_primary_source` below level 5; D17(a) needs `refuse_medicine`, a level-5
exception impact). -/
theorem pre_below_exception (f : Facts) (u : Unsure) (h5 : u.f5 = false)
    (he : f.f6a.exceptionL5 = false) : decideClaim (preFacts f u) = decideClaim f := by
  have hl : (f.f6a.level == some 5) = false := by rw [← F6a.exceptionL5_iff_level5]; exact he
  have hd : d17aOf f u = false := by
    have hr : (f.f6a == .refuseMedicine) = false := by
      cases h6 : f.f6a <;> first | rfl | (rw [h6] at he; exact absurd he (by decide))
    simp [d17aOf, hr]
  have hp : preFacts f u = { f with f8 := if u.f8 && f.f8 == .namedWeakSource then .namedPrimarySource else f.f8 } := by
    simp only [preFacts, h5, Bool.false_and, Bool.false_eq_true, ite_false]
    simp only [d17aOf] at hd
    simp only [hd, Bool.false_eq_true, ite_false]
  rw [hp]
  apply decideClaim_f8_congr
  by_cases hw : (u.f8 && f.f8 == .namedWeakSource) = true
  · simp only [hw, ite_true]
    simp only [Bool.and_eq_true, beq_iff_eq] at hw
    rw [hw.2]
    simp [F8.read, hl]
  · simp only [Bool.not_eq_true] at hw
    simp [hw]

/-- `fv` is `nudge` exactly when there is no strong signal and the main claim or the kept
incidental sentence nudges (kernel `decide`). -/
theorem fvUnsure_nudge : ∀ (st ik itk : Bool) (m : Verdict),
    fvUnsure st ik itk m = some .nudge ↔ (st = false ∧ (m = .nudge ∨ ik = true)) := by
  decide

/-- When the doubt rule nudges the main claim: the decided main claim nudged, or the level-5 F8
rule applied and the reading “no checkable lead” nudges (kernel `decide` on the shape). -/
theorem mainUnsure_shape : ∀ (m0 m3 : Verdict) (od exc a b c : Bool),
    (if m0 == .nudge then
        (if od then Verdict.noNudge else if (!exc && a) then .noNudge
         else if (!exc && b) then .needsTrace else .nudge)
      else if c then (if m3 == .nudge then .nudge else m0) else m0) = .nudge →
    (m0 = .nudge ∧ (exc = true ∨ a = false)) ∨ (c = true ∧ m3 = .nudge) := by
  decide

theorem directOf_exc (f : Facts) (u : Unsure) (d : Decision) (h : directOf f u d = true) :
    d.exceptionL5 = true ∧ u.f8 = true := by
  simp only [directOf, Bool.and_eq_true] at h
  exact ⟨h.1.1.1.1.2, h.1.1.2⟩

theorem s1Of_exc (f : Facts) (u : Unsure) (d : Decision) (h : s1Of f u d = true) :
    d.exceptionL5 = true := by
  simp only [s1Of, Bool.and_eq_true] at h
  exact h.1.1.1

theorem agree_ff (f : Facts) (u : Unsure) (d : Decision) (h5 : u.f5 = false) :
    Agree u f (ffOf f u d) := by
  have hp := agree_pre f u h5
  unfold ffOf
  split
  · obtain ⟨a1, a2, a3, a5, a6, a7, a8, a9, a10⟩ := hp
    refine ⟨a1, a2, a3, a5, a6, ?_, a8, ?_, a10⟩
    · intro h7; simp [s7Of, h7]; exact a7 h7
    · intro h9; simp [s9Of, h9]; exact a9 h9
  · exact hp

theorem agree_f8 (f g : Facts) (u : Unsure) (hg : Agree u f g) (h8 : u.f8 = true) (x : F8) :
    Agree u f { g with f8 := x } := by
  obtain ⟨a1, a2, a3, a5, a6, a7, a8, a9, a10⟩ := hg
  exact ⟨a1, a2, a3, a5, a6, a7, fun h => absurd h8 (by simp [h]), a9, a10⟩

theorem exceptionL5_pre (f : Facts) (u : Unsure) :
    (decideClaim (preFacts f u)).exceptionL5 = f.f6a.exceptionL5 := rfl

/-- **The witness**: if the doubt rule nudges, some reading that differs from the given
answer only in doubted facts nudges; outside the level-5 exception that reading is the
pre-block reading (which decides as the given answer: `pre_below_exception`). -/
theorem unsure_nudge_witness (f : Facts) (u : Unsure) (h5 : u.f5 = false)
    (h : (decideUnsure f u).verdict = some .nudge) :
    ∃ g, Agree u f g ∧ (decideClaim g).verdict = .nudge ∧
      (f.f6a.exceptionL5 = false → g = preFacts f u) := by
  have hag := agree_pre f u h5
  unfold decideUnsure at h
  split at h
  · exact ⟨preFacts f u, hag, Option.some.inj h, fun _ => rfl⟩
  · dsimp only at h
    generalize hd : decideClaim (preFacts f u) = d at h
    obtain ⟨hsc, hfv⟩ := (combine_nudge_iff _ _).mp h
    obtain ⟨hst, hm⟩ := (fvUnsure_nudge _ _ _ _).mp hfv
    -- no strong scam signal on the candidate readings (they all keep F5)
    have hf5 : f.f5 ≠ .strong := by
      intro hs
      apply hsc
      rw [← hd, scamVerdict_eq, preFacts_f5 f u h5, hs]; rfl
    rcases hm with hm | hik
    · unfold mainUnsure at hm
      dsimp only at hm
      rcases mainUnsure_shape _ _ _ _ _ _ _ hm with ⟨h0, _⟩ | ⟨hc, h3⟩
      · -- the decided main claim nudges: reading `ff` (or the pre-block reading)
        refine ⟨ffOf f u d, agree_ff f u d h5, ?_, ?_⟩
        · apply verdict_nudge_of _ (by rw [(agree_ff f u d h5).2.2.2.1]; exact hf5)
          left
          unfold dmOf at h0
          by_cases hs1 : s1Of f u d = true
          · rw [ite_eq_left hs1] at h0; exact h0
          · rw [ite_eq_right hs1] at h0
            have : ffOf f u d = preFacts f u := by unfold ffOf; rw [ite_eq_right hs1]
            rw [this, hd]; exact h0
        · intro he
          unfold ffOf
          rw [ite_eq_right]
          intro hs1
          have := s1Of_exc f u d hs1
          rw [← hd, exceptionL5_pre, he] at this
          cases this
      · -- the level-5 F8 rule: the reading with no checkable lead
        obtain ⟨hex, h8⟩ := directOf_exc f u d hc
        refine ⟨{ ffOf f u d with f8 := .notSpecific },
          agree_f8 f _ u (agree_ff f u d h5) h8 _, ?_, ?_⟩
        · apply verdict_nudge_of _ (by
            show (ffOf f u d).f5 ≠ .strong
            rw [(agree_ff f u d h5).2.2.2.1]; exact hf5)
          exact Or.inl h3
        · intro he
          rw [← hd, exceptionL5_pre, he] at hex
          cases hex
    · -- the incidental sentence was nudged on the pre-block reading
      refine ⟨preFacts f u, hag, ?_, fun _ => rfl⟩
      apply verdict_nudge_of _ (by rw [hag.2.2.2.1]; exact hf5)
      right
      simp only [Bool.and_eq_true, beq_iff_eq] at hik
      rw [hd]; exact hik.1.1

/-- **拿不准不会凭空造出提醒。** If the doubt rule nudges (F5 not marked, as doubt-cut-1
guarantees), then the answer as given nudges, or the claim is a level-5 exception claim
(G2.13 追加款第三项例外) and a reading that differs from the given answer only in doubted
facts nudges. -/
theorem unsure_nudge_reading (f : Facts) (u : Unsure) (h5 : u.f5 = false)
    (h : (decideUnsure f u).verdict = some .nudge) :
    (decideClaim f).verdict = .nudge ∨
    (f.f6a.exceptionL5 = true ∧ ∃ g, Agree u f g ∧ (decideClaim g).verdict = .nudge) := by
  obtain ⟨g, hg, hv, he⟩ := unsure_nudge_witness f u h5 h
  cases hx : f.f6a.exceptionL5
  · left
    rw [← pre_below_exception f u h5 hx, ← he hx]; exact hv
  · exact Or.inr ⟨rfl, g, hg, hv⟩

/-- **Outside the level-5 exception a doubt only ever removes nudges**: a doubt-rule nudge is
a nudge of the answer as given. -/
theorem unsure_nudge_below_exception (f : Facts) (u : Unsure) (h5 : u.f5 = false)
    (he : f.f6a.exceptionL5 = false) (h : (decideUnsure f u).verdict = some .nudge) :
    (decideClaim f).verdict = .nudge := by
  rcases unsure_nudge_reading f u h5 h with h' | ⟨hx, _⟩
  · exact h'
  · rw [he] at hx; cases hx

/-- The app's form (doubt-cut-1 marks; F5 is never marked). -/
theorem app_nudge_reading (f : Facts) (r : Runners)
    (h : (decideApp f r).verdict = some .nudge) :
    (decideClaim f).verdict = .nudge ∨
    (f.f6a.exceptionL5 = true ∧ ∃ g, Agree (marks f r) f g ∧ (decideClaim g).verdict = .nudge) :=
  unsure_nudge_reading f (marks f r) rfl h

/-- With F5 marked (which doubt-cut-1 forbids), the doubt rule nudges a level-4 post whose
given answer gets only the scam warning: the theorem above needs `u.f5 = false`. -/
theorem f5_doubt_creates_nudge :
    (decideClaim { scamAnswer with f6a := .ownMoney }).verdict = .scamWarning ∧
    (decideUnsure { scamAnswer with f6a := .ownMoney } { f5 := true }).verdict =
      some .nudge ∧
    (decideClaim { scamAnswer with f6a := .ownMoney, f5 := .none }).verdict = .nudge := by
  decide

/-! ## Axiom guards -/

/-- info: 'LawLean.DoubtThm.strong_never_weakened' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms strong_never_weakened

/-- info: 'LawLean.DoubtThm.app_strong_never_weakened' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms app_strong_never_weakened

/-- info: 'LawLean.DoubtThm.f5_doubt_would_weaken' depends on axioms: [propext] -/
#guard_msgs in
#print axioms f5_doubt_would_weaken

/-- info: 'LawLean.DoubtThm.unsure_nudge_reading' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms unsure_nudge_reading

/-- info: 'LawLean.DoubtThm.unsure_nudge_below_exception' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms unsure_nudge_below_exception

/-- info: 'LawLean.DoubtThm.app_nudge_reading' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms app_nudge_reading

/-- info: 'LawLean.DoubtThm.unsure_none' depends on axioms: [propext] -/
#guard_msgs in
#print axioms unsure_none

end DoubtThm
end LawLean
