/-!
# The facts of one claim (law-program-1.18, mode v3.33, single claim, offline)

The input space of the model: the nine facts that `decide(facts, { law: 'v3.33' })` of
the JS law program reads for one flat (single-claim) answer, with exactly the option
sets the exhaustive-check scripts of the feasibility study enumerate:

| fact | options | JS source of the option list |
|---|---|---|
| F1  | 4  | facts-schema.v2.9.4.json (the guide of mode v3.33, law-program.mjs:39) |
| F2  | 8  | same |
| F3  | 5  | same |
| F5  | 3  | same |
| F6a | 19 | same (F6, the step-two item, is never given: offline product) |
| F7  | 11 | same |
| F8  | 6  | same |
| F9  | 3  | same |
| F10 | 6 + "not asked" = 7 | same; `undefined` (F10 not asked) is enumerated first |

4 × 8 × 5 × 3 × 19 × 11 × 6 × 3 × 7 = 12,640,320 inputs.

Each type lists its constructors in **schema order** (the order of `options` in
facts-schema.v2.9.4.json). `Enum.all` is that order; the enumerators
(`LawLean/Enumerate.lean`, `diff/enum-js.mjs`) iterate in it. Every value of every
type has a rule in law-program-1.18 mode v3.33 (`HANDLED`, law-program.mjs:135;
F7 by its grade and `L_CITE`, law-program.mjs:144-147), so JS `validateFacts`
(law-program.mjs:156) accepts every input of this space: the Lean types *are* the
validated input space. Inputs outside it (F6 given, trace results, several claims,
"unsure" marks, other modes) are not modelled.
-/

namespace LawLean

/-! ## Finite enumeration (core Lean has no `Fintype`) -/

/-- A finite type with every value listed exactly once, in a fixed order. -/
class Enum (α : Type) where
  all : List α
  complete : ∀ a : α, a ∈ all
  nodup : all.Nodup

/-- `∀` over an `Enum` type is decidable (checks the list; no `propext`). -/
instance Enum.decForall {α : Type} [Enum α] (p : α → Prop) [DecidablePred p] :
    Decidable (∀ a, p a) :=
  if h : ∀ a ∈ (Enum.all : List α), p a then
    isTrue (fun a => h a (Enum.complete a))
  else
    isFalse (fun h' => h (fun a _ => h' a))

/-- `∃` over an `Enum` type is decidable. -/
instance Enum.decExists {α : Type} [Enum α] (p : α → Prop) [DecidablePred p] :
    Decidable (∃ a, p a) :=
  if h : ∃ a ∈ (Enum.all : List α), p a then
    isTrue (match h with | ⟨a, _, ha⟩ => ⟨a, ha⟩)
  else
    isFalse (fun ⟨a, ha⟩ => h ⟨a, Enum.complete a, ha⟩)

/-! ### List lemmas for the `nodup` proofs (core Lean has no `Nodup.map`) -/

theorem nodup_map_of_injective {α β : Type} (l : List α) (f : α → β)
    (hf : ∀ x y, f x = f y → x = y) (hl : l.Nodup) : (l.map f).Nodup := by
  induction l with
  | nil => exact List.nodup_nil
  | cons a l ih =>
    rw [List.map_cons, List.nodup_cons]
    refine ⟨fun h => ?_, ih (List.nodup_cons.mp hl).2⟩
    obtain ⟨a', ha', heq⟩ := List.mem_map.mp h
    have : a' = a := hf a' a heq
    subst this
    exact (List.nodup_cons.mp hl).1 ha'

/-- A `flatMap` lists nothing twice when every inner list does and every element of the
inner list of `a` carries `a` as its key. -/
theorem nodup_flatMap_of_key {α β : Type} (l : List α) (f : α → List β) (key : β → α)
    (hl : l.Nodup) (hf : ∀ a ∈ l, (f a).Nodup) (hk : ∀ a ∈ l, ∀ b ∈ f a, key b = a) :
    (l.flatMap f).Nodup := by
  induction l with
  | nil => exact List.nodup_nil
  | cons a l ih =>
    rw [List.flatMap_cons, List.nodup_append]
    have ha : a ∉ l := (List.nodup_cons.mp hl).1
    refine ⟨hf a List.mem_cons_self, ih (List.nodup_cons.mp hl).2
      (fun x hx => hf x (List.mem_cons_of_mem _ hx))
      (fun x hx => hk x (List.mem_cons_of_mem _ hx)), ?_⟩
    intro b hb b' hb' heq
    obtain ⟨a', ha', hb''⟩ := List.mem_flatMap.mp hb'
    have k1 := hk a List.mem_cons_self b hb
    have k2 := hk a' (List.mem_cons_of_mem _ ha') b' hb''
    subst heq
    have : a = a' := k1.symm.trans k2
    subst this
    exact ha ha'

/-- "Not asked" first, then the answers in their own order (JS: `[undefined, ...O.F10]`). -/
instance Enum.option {α : Type} [Enum α] : Enum (Option α) where
  all := none :: (Enum.all : List α).map some
  complete := by
    intro a
    cases a with
    | none => exact List.mem_cons_self
    | some x => exact List.mem_cons_of_mem _ (List.mem_map_of_mem (Enum.complete x))
  nodup := by
    refine List.nodup_cons.mpr ⟨?_, ?_⟩
    · intro h
      obtain ⟨_, _, h⟩ := List.mem_map.mp h
      cases h
    · exact nodup_map_of_injective _ _ (fun _ _ h => Option.some.inj h) Enum.nodup

/-! ## The nine facts -/

/-- F1 看全读完 (G1.4, G2.2). -/
inductive F1 where
  | yes | missingMedia | cutOff | unreadable
  deriving DecidableEq, Repr

instance : Enum F1 where
  all := [.yes, .missingMedia, .cutOff, .unreadable]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F1.js : F1 → String
  | .yes => "yes" | .missingMedia => "missing_media" | .cutOff => "cut_off"
  | .unreadable => "unreadable"

/-- F2 作者立场 (G2.2, G2.4, G2.6). -/
inductive F2 where
  | assertsOwn | stanceBySelection | reportsNoStance | reportsNamedReport | bothSides
  | unsourcedNews | doubtingForward | unclear
  deriving DecidableEq, Repr

instance : Enum F2 where
  all := [.assertsOwn, .stanceBySelection, .reportsNoStance, .reportsNamedReport,
          .bothSides, .unsourcedNews, .doubtingForward, .unclear]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F2.js : F2 → String
  | .assertsOwn => "asserts_own" | .stanceBySelection => "stance_by_selection"
  | .reportsNoStance => "reports_no_stance" | .reportsNamedReport => "reports_named_report"
  | .bothSides => "both_sides" | .unsourcedNews => "unsourced_news"
  | .doubtingForward => "doubting_forward" | .unclear => "unclear"

/-- F3 类型: fact or not (G1.1, G2.1, constitution.5). -/
inductive F3 where
  | fact | opinion | noClaim | satire | questionOnly
  deriving DecidableEq, Repr

instance : Enum F3 where
  all := [.fact, .opinion, .noClaim, .satire, .questionOnly]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F3.js : F3 → String
  | .fact => "fact" | .opinion => "opinion" | .noClaim => "no_claim" | .satire => "satire"
  | .questionOnly => "question_only"

/-- F5 诈骗信号 (G2.12). -/
inductive F5 where
  | strong | check | none
  deriving DecidableEq, Repr

instance : Enum F5 where
  all := [.strong, .check, .none]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F5.js : F5 → String
  | .strong => "strong" | .check => "check" | .none => "none"

/-- F6a 后果 (the reader impact; G1.2, G2.10). Its level is `F6a.level` (`LawLean/Model.lean`). -/
inductive F6a where
  | medDrugs | refuseMedicine | firstAidEscape | physicalDanger | dropPrecautions
  | ownMoney | actOnRulesOrVote | hostility | govtMisdeed | exposePerson | healthHabits
  | panicOrTarget | extraCare | healthSafeSide | viewPublicAffairs | ordinaryChoice
  | onePerson | nothing | noneFits
  deriving DecidableEq, Repr

instance : Enum F6a where
  all := [.medDrugs, .refuseMedicine, .firstAidEscape, .physicalDanger, .dropPrecautions,
          .ownMoney, .actOnRulesOrVote, .hostility, .govtMisdeed, .exposePerson,
          .healthHabits, .panicOrTarget, .extraCare, .healthSafeSide, .viewPublicAffairs,
          .ordinaryChoice, .onePerson, .nothing, .noneFits]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F6a.js : F6a → String
  | .medDrugs => "med_drugs" | .refuseMedicine => "refuse_medicine"
  | .firstAidEscape => "first_aid_escape" | .physicalDanger => "physical_danger"
  | .dropPrecautions => "drop_precautions" | .ownMoney => "own_money"
  | .actOnRulesOrVote => "act_on_rules_or_vote" | .hostility => "hostility"
  | .govtMisdeed => "govt_misdeed" | .exposePerson => "expose_person"
  | .healthHabits => "health_habits" | .panicOrTarget => "panic_or_target"
  | .extraCare => "extra_care" | .healthSafeSide => "health_safe_side"
  | .viewPublicAffairs => "view_public_affairs" | .ordinaryChoice => "ordinary_choice"
  | .onePerson => "one_person" | .nothing => "nothing" | .noneFits => "none_fits"

/-- F7 依据 (G1.3, G2.7, G2.11, G2.15): S (original shown), P (independent third-party
estimate), or one of nine L options (no first-hand evidence). -/
inductive F7 where
  | S | P | lNone | lSelfCitation | lSpeakerOnly | lMediaRelay | lHearsay | lVagueStudy
  | lSelfServing | lScopeExceeded | lUnseenMedia
  deriving DecidableEq, Repr

instance : Enum F7 where
  all := [.S, .P, .lNone, .lSelfCitation, .lSpeakerOnly, .lMediaRelay, .lHearsay,
          .lVagueStudy, .lSelfServing, .lScopeExceeded, .lUnseenMedia]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F7.js : F7 → String
  | .S => "S" | .P => "P" | .lNone => "L_none" | .lSelfCitation => "L_self_citation"
  | .lSpeakerOnly => "L_speaker_only" | .lMediaRelay => "L_media_relay"
  | .lHearsay => "L_hearsay" | .lVagueStudy => "L_vague_study"
  | .lSelfServing => "L_self_serving" | .lScopeExceeded => "L_scope_exceeded"
  | .lUnseenMedia => "L_unseen_media"

/-- F8 线索 (what lead the claim gives for tracing; G2.6, G2.9, G2.13). -/
inductive F8 where
  | namedPrimarySource | namedWeakSource | publicRecordExpected | privateInternal
  | notSpecific | attributionDoubt
  deriving DecidableEq, Repr

instance : Enum F8 where
  all := [.namedPrimarySource, .namedWeakSource, .publicRecordExpected, .privateInternal,
          .notSpecific, .attributionDoubt]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F8.js : F8 → String
  | .namedPrimarySource => "named_primary_source" | .namedWeakSource => "named_weak_source"
  | .publicRecordExpected => "public_record_expected" | .privateInternal => "private_internal"
  | .notSpecific => "not_specific" | .attributionDoubt => "attribution_doubt"

/-- F9 亲身经历 (G1.3 追加款, G2.15 追加款第一项). -/
inductive F9 where
  | ownEvent | generalised | none
  deriving DecidableEq, Repr

instance : Enum F9 where
  all := [.ownEvent, .generalised, .none]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F9.js : F9 → String
  | .ownEvent => "own_event" | .generalised => "generalised" | .none => "none"

/-- F10 附带五级句 (constitution.5 第四款, G2.8 第十一项). The fact itself is optional:
`Facts.f10 : Option F10`, `none` = not asked (JS `undefined`). -/
inductive F10 where
  | none | yesUnsupported | yesSupported | yesReported | yesRelayedNamed | yesOpinion
  deriving DecidableEq, Repr

instance : Enum F10 where
  all := [.none, .yesUnsupported, .yesSupported, .yesReported, .yesRelayedNamed, .yesOpinion]
  complete := by intro a; cases a <;> decide
  nodup := by decide

def F10.js : F10 → String
  | .none => "none" | .yesUnsupported => "yes_unsupported" | .yesSupported => "yes_supported"
  | .yesReported => "yes_reported" | .yesRelayedNamed => "yes_relayed_named"
  | .yesOpinion => "yes_opinion"

/-! ## One input -/

/-- The flat facts of one claim. No field names the publisher or a political stance
(constitution.2): the decision cannot depend on them. -/
structure Facts where
  f1 : F1
  f2 : F2
  f3 : F3
  f5 : F5
  f6a : F6a
  f7 : F7
  f8 : F8
  f9 : F9
  f10 : Option F10
  deriving DecidableEq, Repr

/-- The facts as the JS object the enumerators pass to `decide` (key order F1 F2 F3 F5
F6a F7 F8 F9 F10; F10 left out when not asked), as `JSON.stringify` prints it. -/
def Facts.json (f : Facts) : String :=
  let q (k v : String) := "\"" ++ k ++ "\":\"" ++ v ++ "\""
  let base := [q "F1" f.f1.js, q "F2" f.f2.js, q "F3" f.f3.js, q "F5" f.f5.js,
               q "F6a" f.f6a.js, q "F7" f.f7.js, q "F8" f.f8.js, q "F9" f.f9.js]
  let all := match f.f10 with
    | none => base
    | some x => base ++ [q "F10" x.js]
  "{" ++ ",".intercalate all ++ "}"

/-- **The fixed enumeration order** (shared with `diff/enum-js.mjs`): nested loops
F1 › F2 › F3 › F5 › F7 › F8 › F9 › F10 › F6a, each over `Enum.all` (schema order;
F10: not asked, then its six answers), F6a innermost (fastest). Input index
`i = ((((((((f1·8 + f2)·5 + f3)·3 + f5)·11 + f7)·6 + f8)·3 + f9)·7 + f10)·19 + f6a)`
with each fact replaced by its position in `Enum.all`. -/
def Facts.all : List Facts :=
  (Enum.all : List F1).flatMap fun f1 =>
  (Enum.all : List F2).flatMap fun f2 =>
  (Enum.all : List F3).flatMap fun f3 =>
  (Enum.all : List F5).flatMap fun f5 =>
  (Enum.all : List F7).flatMap fun f7 =>
  (Enum.all : List F8).flatMap fun f8 =>
  (Enum.all : List F9).flatMap fun f9 =>
  (Enum.all : List (Option F10)).flatMap fun f10 =>
  (Enum.all : List F6a).map fun f6a =>
    { f1, f2, f3, f5, f6a, f7, f8, f9, f10 }

/-- The fixed order covers every input. -/
theorem Facts.mem_all (f : Facts) : f ∈ Facts.all := by
  cases f with
  | mk f1 f2 f3 f5 f6a f7 f8 f9 f10 =>
    simp only [Facts.all, List.mem_flatMap, List.mem_map]
    exact ⟨f1, Enum.complete _, f2, Enum.complete _, f3, Enum.complete _, f5, Enum.complete _,
      f7, Enum.complete _, f8, Enum.complete _, f9, Enum.complete _, f10, Enum.complete _,
      f6a, Enum.complete _, rfl⟩

/-- Sizes of the nine option sets, in loop order (F1 F2 F3 F5 F7 F8 F9 F10 F6a). -/
theorem Facts.sizes :
    [(Enum.all : List F1).length, (Enum.all : List F2).length, (Enum.all : List F3).length,
     (Enum.all : List F5).length, (Enum.all : List F7).length, (Enum.all : List F8).length,
     (Enum.all : List F9).length, (Enum.all : List (Option F10)).length,
     (Enum.all : List F6a).length] = [4, 8, 5, 3, 11, 6, 3, 7, 19] := by decide

/-- 4 · 8 · 5 · 3 · 11 · 6 · 3 · 7 · 19 = 12,640,320 inputs. -/
theorem Facts.space_size : 4 * 8 * 5 * 3 * 11 * 6 * 3 * 7 * 19 = 12640320 := by decide

/-- Closes `∀ a ∈ l, ∀ b ∈ f a, key b = a` for one loop level of `Facts.all`. -/
local macro "key_tac" : tactic =>
  `(tactic| (intro a _ b hb; revert hb
             simp only [List.mem_flatMap, List.mem_map, forall_exists_index, and_imp]
             intros; subst_vars; rfl))

/-- The fixed order lists every input exactly once. -/
theorem Facts.nodup_all : Facts.all.Nodup := by
  unfold Facts.all
  refine nodup_flatMap_of_key _ _ Facts.f1 Enum.nodup (fun f1 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f2 Enum.nodup (fun f2 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f3 Enum.nodup (fun f3 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f5 Enum.nodup (fun f5 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f7 Enum.nodup (fun f7 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f8 Enum.nodup (fun f8 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f9 Enum.nodup (fun f9 _ => ?_) (by key_tac)
  refine nodup_flatMap_of_key _ _ Facts.f10 Enum.nodup (fun f10 _ => ?_) (by key_tac)
  exact nodup_map_of_injective _ _ (fun _ _ h => congrArg Facts.f6a h) Enum.nodup

/-- `Facts` with the fixed order: `∀ f : Facts, …` is decidable (by listing all
12,640,320 inputs; fine for the compiled program, far too slow for the kernel). -/
instance : Enum Facts where
  all := Facts.all
  complete := Facts.mem_all
  nodup := Facts.nodup_all

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a new axiom) -/

/-- info: 'LawLean.nodup_map_of_injective' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nodup_map_of_injective

/-- info: 'LawLean.nodup_flatMap_of_key' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nodup_flatMap_of_key

/-- info: 'LawLean.Facts.mem_all' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms Facts.mem_all

/-- info: 'LawLean.Facts.nodup_all' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms Facts.nodup_all

/-- info: 'LawLean.Facts.sizes' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms Facts.sizes

/-- info: 'LawLean.Facts.space_size' does not depend on any axioms -/
#guard_msgs in
#print axioms Facts.space_size

end LawLean
