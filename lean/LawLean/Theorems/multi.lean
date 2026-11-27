import LawLean.Post
import LawLean.Theorems.total
import LawLean.Theorems.scam

/-!
# Several main claims (MULTI-1): order does not matter, adding a claim never removes a nudge

About `decidePost` / `mergePost` (`LawLean/Post.lean`, JS `decideClaims` +
`combineClaimDecisions`, G2.1 第 4 追加款第三项), for **any number of claims**:

1. **顺序无关** — `combineClaims_perm`, `post_verdict_perm`, `post_factVerdict_perm`,
   `mergePost_perm`: permuting the claims changes neither the post's verdict nor its fact
   verdict, nor which claims are nudged / sent to trace (as a multiset of claims).
2. **加说法不撤提醒** — `post_nudge_iff`, `post_nudge_mono`, `post_alert_mono`: the post is
   nudged iff F5 ≠ strong and some claim is nudged on its own; so adding claims (any
   superset) keeps a nudge, and keeps "nudge or needs_trace" in the fact channel.
3. **一个说法 = 平铺的单说法判定** — `post_single`: a one-claim post gets exactly the verdict and
   fact verdict of the flat decision (uses the proved JS 432 guard).
4. **The record row is order-dependent** — `record_order_matters`: the claim whose
   kind / stakes the post's row records (`decidingClaim`, ties → the first claim: the
   program's own reading) can change with the order, and with it `nudge_scope`. The
   verdict never does (1.).

Proofs: plain list reasoning (`List.Perm`, membership) on `combineClaims`, plus kernel
`decide` on the small value spaces of `combineChannelsV325`, the channel tail
(`Total.channels`, bound to `decideClaim` by `rfl`) and one concrete two-claim post.
-/

namespace LawLean
namespace Multi

open Total

/-! ## `combineClaims` -/

theorem all_perm {α : Type} (p : α → Bool) {l₁ l₂ : List α} (h : l₁.Perm l₂) :
    l₁.all p = l₂.all p := by
  apply Bool.eq_iff_iff.mpr
  simp only [List.all_eq_true]
  exact ⟨fun H x hx => H x (h.mem_iff.mpr hx), fun H x hx => H x (h.mem_iff.mp hx)⟩

theorem contains_perm {l₁ l₂ : List (Option Verdict)} (v : Option Verdict) (h : l₁.Perm l₂) :
    l₁.contains v = l₂.contains v := by
  apply Bool.eq_iff_iff.mpr
  simp only [List.contains_iff_mem]
  exact h.mem_iff

/-- **顺序无关**（合并函数）: `combineClaims` does not depend on the order of the claims. -/
theorem combineClaims_perm {l₁ l₂ : List (Option Verdict)} (h : l₁.Perm l₂) :
    combineClaims l₁ = combineClaims l₂ := by
  unfold combineClaims
  rw [all_perm _ h, contains_perm _ h, contains_perm _ h, all_perm _ h]

/-- The post's fact verdict is `nudge` exactly when some claim's is. -/
theorem combineClaims_nudge_iff (l : List (Option Verdict)) :
    combineClaims l = some .nudge ↔ some .nudge ∈ l := by
  unfold combineClaims
  by_cases hn : some Verdict.nudge ∈ l
  · have hc : l.contains (some .nudge) = true := List.contains_iff_mem.mpr hn
    have ha : l.all (· == none) = false := by
      apply Bool.eq_false_iff.mpr
      intro h
      have := List.all_eq_true.mp h _ hn
      simp at this
    rw [ite_eq_right (by rw [ha]; decide), ite_eq_left hc]
    exact ⟨fun _ => hn, fun _ => rfl⟩
  · have hc : l.contains (some .nudge) = false := by
      apply Bool.eq_false_iff.mpr; intro h; exact hn (List.contains_iff_mem.mp h)
    rw [ite_eq_right (show ¬ (l.contains (some .nudge) = true) by rw [hc]; decide)]
    constructor
    · intro h; split at h <;> (try split at h) <;> (try split at h) <;> cases h
    · intro h; exact absurd h hn

/-- The post's fact verdict is `nudge` or `needs_trace` exactly when some claim's is. -/
theorem combineClaims_alert_iff (l : List (Option Verdict)) :
    (combineClaims l = some .nudge ∨ combineClaims l = some .needsTrace) ↔
      (some .nudge ∈ l ∨ some .needsTrace ∈ l) := by
  by_cases hn : some Verdict.nudge ∈ l
  · exact ⟨fun _ => Or.inl hn, fun _ => Or.inl ((combineClaims_nudge_iff l).mpr hn)⟩
  · have hc : l.contains (some .nudge) = false := by
      apply Bool.eq_false_iff.mpr; intro h; exact hn (List.contains_iff_mem.mp h)
    have hn' : combineClaims l ≠ some .nudge := fun h => hn ((combineClaims_nudge_iff l).mp h)
    unfold combineClaims at hn' ⊢
    rw [ite_eq_right (show ¬ (l.contains (some .nudge) = true) by rw [hc]; decide)] at hn' ⊢
    by_cases ht : some Verdict.needsTrace ∈ l
    · have ht' : l.contains (some .needsTrace) = true := List.contains_iff_mem.mpr ht
      have ha : l.all (· == none) = false := by
        apply Bool.eq_false_iff.mpr
        intro h
        have := List.all_eq_true.mp h _ ht
        simp at this
      rw [ite_eq_right (by rw [ha]; decide), ite_eq_left ht']
      exact ⟨fun _ => Or.inr ht, fun _ => Or.inr rfl⟩
    · have ht' : l.contains (some .needsTrace) = false := by
        apply Bool.eq_false_iff.mpr; intro h; exact ht (List.contains_iff_mem.mp h)
      rw [ite_eq_right (show ¬ (l.contains (some .needsTrace) = true) by rw [ht']; decide)]
      constructor
      · intro h
        rcases h with h | h <;> (split at h <;> (try split at h) <;> cases h)
      · intro h; rcases h with h | h
        · exact absurd h hn
        · exact absurd h ht

/-! ## The scam channel of a post -/

/-- `scam_verdict` of one claim is a function of F5 (JS 431). -/
def scamOf : F5 → ScamVerdict
  | .strong => .scamAlert
  | .check => .scamVerifyPrompt
  | .none => .none

theorem scamVerdict_eq (f : Facts) : (decideClaim f).scamVerdict = scamOf f.f5 := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  cases f5 <;> rfl

/-- `combineChannelsV325` gives `nudge` iff the scam channel is not an alert and the fact
channel nudges (kernel `decide`, 7 · 3 cases). -/
theorem combine_nudge_iff : ∀ (p : Option Verdict) (s : ScamVerdict),
    combineChannelsV325 p s = some .nudge ↔ (s ≠ .scamAlert ∧ p = some .nudge) := by
  intro p s
  cases s <;> (cases p with | none => decide | some v => cases v <;> decide)

theorem mergePost_scam (f1 : F1) (f5 : F5) (c : Claim) (cs : List Claim) :
    ((((c :: cs).map fun c => decideClaim (c.facts f1 f5)).head?.map (·.scamVerdict)).getD .none) =
      scamOf f5 := by
  simp only [List.map_cons, List.head?_cons, Option.map_some, Option.getD_some]
  exact scamVerdict_eq _

/-- The fact verdicts of the claims of a post. -/
def claimFvs (f1 : F1) (f5 : F5) (cs : List Claim) : List (Option Verdict) :=
  cs.map fun c => (decideClaim (c.facts f1 f5)).factVerdict

theorem decidePost_factVerdict (f1 : F1) (f5 : F5) (cs : List Claim) :
    (decidePost f1 f5 cs).factVerdict = combineClaims (claimFvs f1 f5 cs) := by
  simp [decidePost, mergePost, claimFvs, List.map_map, Function.comp_def]

theorem decidePost_verdict (f1 : F1) (f5 : F5) (c : Claim) (cs : List Claim) :
    (decidePost f1 f5 (c :: cs)).verdict =
      combineChannelsV325 (combineClaims (claimFvs f1 f5 (c :: cs))) (scamOf f5) := by
  have h := mergePost_scam f1 f5 c cs
  simp only [decidePost, mergePost, claimFvs, List.map_map, Function.comp_def] at h ⊢
  rw [h]

/-! ## 1. Order independence -/

theorem claimFvs_perm (f1 : F1) (f5 : F5) {cs cs' : List Claim} (h : cs.Perm cs') :
    (claimFvs f1 f5 cs).Perm (claimFvs f1 f5 cs') :=
  h.map _

/-- **顺序无关**: permuting the claims keeps the post's fact verdict. -/
theorem post_factVerdict_perm (f1 : F1) (f5 : F5) {cs cs' : List Claim} (h : cs.Perm cs') :
    (decidePost f1 f5 cs).factVerdict = (decidePost f1 f5 cs').factVerdict := by
  rw [decidePost_factVerdict, decidePost_factVerdict, combineClaims_perm (claimFvs_perm f1 f5 h)]

/-- **顺序无关**: permuting the claims keeps the post's verdict (any number of claims). -/
theorem post_verdict_perm (f1 : F1) (f5 : F5) {cs cs' : List Claim} (h : cs.Perm cs') :
    (decidePost f1 f5 cs).verdict = (decidePost f1 f5 cs').verdict := by
  cases cs with
  | nil => rw [List.Perm.nil_eq h]
  | cons c cs =>
    cases cs' with
    | nil => exact absurd (List.Perm.nil_eq h.symm) (by simp)
    | cons c' cs' =>
      rw [decidePost_verdict, decidePost_verdict, combineClaims_perm (claimFvs_perm f1 f5 h)]

/-- **顺序无关**: the claims that are nudged (and those sent to trace) are the same claims,
whatever the order. -/
theorem nudged_claims_perm (f1 : F1) (f5 : F5) (v : Option Verdict) {cs cs' : List Claim}
    (h : cs.Perm cs') :
    (cs.filter fun c => (decideClaim (c.facts f1 f5)).factVerdict == v).Perm
      (cs'.filter fun c => (decideClaim (c.facts f1 f5)).factVerdict == v) :=
  h.filter _

/-! ## 2. Adding a claim never removes a nudge -/

/-- **整篇提醒 ⇔ 没有强诈骗信号，而且有一个说法自己就提醒** (any number ≥ 1 of claims). -/
theorem post_nudge_iff (f1 : F1) (f5 : F5) (c : Claim) (cs : List Claim) :
    (decidePost f1 f5 (c :: cs)).verdict = some .nudge ↔
      (f5 ≠ .strong ∧ ∃ x ∈ c :: cs, (decideClaim (x.facts f1 f5)).factVerdict = some .nudge) := by
  rw [decidePost_verdict, combine_nudge_iff, combineClaims_nudge_iff]
  have hs : scamOf f5 ≠ .scamAlert ↔ f5 ≠ .strong := by cases f5 <;> decide
  rw [hs]
  simp only [claimFvs, List.mem_map]

/-- **加说法不撤提醒**: if a post is nudged, every post with the same F1, F5 and at least
these claims (more claims, any order, repeats allowed) is nudged. -/
theorem post_nudge_mono (f1 : F1) (f5 : F5) (cs cs' : List Claim) (hne : cs ≠ [])
    (hne' : cs' ≠ []) (hsub : ∀ x ∈ cs, x ∈ cs')
    (h : (decidePost f1 f5 cs).verdict = some .nudge) :
    (decidePost f1 f5 cs').verdict = some .nudge := by
  cases cs with
  | nil => exact absurd rfl hne
  | cons c cs =>
    cases cs' with
    | nil => exact absurd rfl hne'
    | cons c' cs' =>
      rw [post_nudge_iff] at h ⊢
      obtain ⟨h5, x, hx, hv⟩ := h
      exact ⟨h5, x, hsub x hx, hv⟩

/-- Adding a claim keeps the fact channel at `nudge` or `needs_trace` (a claim sent to
trace is never dropped by more claims). -/
theorem post_alert_mono (f1 : F1) (f5 : F5) (cs cs' : List Claim) (hsub : ∀ x ∈ cs, x ∈ cs')
    (h : (decidePost f1 f5 cs).factVerdict = some .nudge ∨
         (decidePost f1 f5 cs).factVerdict = some .needsTrace) :
    (decidePost f1 f5 cs').factVerdict = some .nudge ∨
      (decidePost f1 f5 cs').factVerdict = some .needsTrace := by
  rw [decidePost_factVerdict] at h ⊢
  rw [combineClaims_alert_iff] at h ⊢
  have hm : ∀ v, v ∈ claimFvs f1 f5 cs → v ∈ claimFvs f1 f5 cs' := by
    intro v hv
    simp only [claimFvs, List.mem_map] at hv ⊢
    obtain ⟨x, hx, rfl⟩ := hv
    exact ⟨x, hsub x hx, rfl⟩
  rcases h with h | h
  · exact Or.inl (hm _ h)
  · exact Or.inr (hm _ h)

/-- Special case: one more claim. -/
theorem add_claim_keeps_nudge (f1 : F1) (f5 : F5) (c : Claim) (cs : List Claim) (hne : cs ≠ [])
    (h : (decidePost f1 f5 cs).verdict = some .nudge) :
    (decidePost f1 f5 (c :: cs)).verdict = some .nudge ∧
      (decidePost f1 f5 (cs ++ [c])).verdict = some .nudge :=
  ⟨post_nudge_mono f1 f5 cs _ hne (by simp) (fun x hx => List.mem_cons_of_mem _ hx) h,
   post_nudge_mono f1 f5 cs _ hne (by simp) (fun x hx => List.mem_append_left _ hx) h⟩

/-! ## 3. One claim = the flat decision -/

/-- The fact channel of one claim is `null` or a fact verdict (kernel `decide` over the
channel tail, 4 · 3 · 7 · 4 cases). -/
theorem channels_fv_range : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10), ∀ m ∈ factVerdicts,
    combineClaims [(channels f1 f5 f10 m).2.1] = (channels f1 f5 f10 m).2.1 := by
  decide

theorem combineClaims_single (f : Facts) :
    combineClaims [(decideClaim f).factVerdict] = (decideClaim f).factVerdict := by
  have h := channels_fv_range f.f1 f.f5 f.f10 _ (mainFact_mem f)
  have hc := congrArg (fun p => p.2.1) (channels_eq f)
  simp only at hc
  rw [hc]; exact h

/-- **一个说法的帖子 = 平铺的单说法判定**: same verdict, same fact verdict. -/
theorem post_single (f1 : F1) (f5 : F5) (c : Claim) :
    (decidePost f1 f5 [c]).verdict = some (decideClaim (c.facts f1 f5)).verdict ∧
    (decidePost f1 f5 [c]).factVerdict = (decideClaim (c.facts f1 f5)).factVerdict := by
  have hs := combineClaims_single (c.facts f1 f5)
  have hg := guard_holds (c.facts f1 f5)
  simp only [Decision.guardOk, beq_iff_eq] at hg
  refine ⟨?_, ?_⟩
  · rw [decidePost_verdict]
    simp only [claimFvs, List.map_cons, List.map_nil]
    rw [hs, show scamOf f5 = (decideClaim (c.facts f1 f5)).scamVerdict from
      (scamVerdict_eq (c.facts f1 f5)).symm]
    exact hg
  · rw [decidePost_factVerdict]
    simp only [claimFvs, List.map_cons, List.map_nil]
    exact hs

/-! ## 4. The record row depends on the order (a finding, not a bug of the verdict) -/

/-- A level-4 claim nudged on its own main claim. -/
def claimMain : Claim :=
  { f2 := .assertsOwn, f3 := .fact, f6a := .ownMoney, f7 := .lNone, f8 := .notSpecific,
    f9 := .none, f10 := none }

/-- A level-4 opinion whose incidental level-5 sentence is nudged. -/
def claimInc : Claim :=
  { f2 := .assertsOwn, f3 := .opinion, f6a := .ownMoney, f7 := .lNone, f8 := .notSpecific,
    f9 := .none, f10 := some .yesUnsupported }

/-- Both orders nudge the post, but the recorded `nudge_scope` follows the first claim
(tie on level 4 → the first claim, JS 505). -/
theorem record_order_matters :
    (decidePost .yes .none [claimMain, claimInc]).verdict = some .nudge ∧
    (decidePost .yes .none [claimInc, claimMain]).verdict = some .nudge ∧
    ((decidePost .yes .none [claimMain, claimInc]).record.map (·.nudgeScope)) = some (some .mainClaim) ∧
    ((decidePost .yes .none [claimInc, claimMain]).record.map (·.nudgeScope)) =
      some (some .incidentalSentence) := by
  decide

/-! ## Axiom guards -/

/-- info: 'LawLean.Multi.post_verdict_perm' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms post_verdict_perm

/-- info: 'LawLean.Multi.post_nudge_mono' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms post_nudge_mono

/-- info: 'LawLean.Multi.post_alert_mono' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms post_alert_mono

/-- info: 'LawLean.Multi.post_single' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms post_single

/-- info: 'LawLean.Multi.record_order_matters' depends on axioms: [propext] -/
#guard_msgs in
#print axioms record_order_matters

end Multi
end LawLean
