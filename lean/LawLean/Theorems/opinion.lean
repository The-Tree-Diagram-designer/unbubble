import LawLean.Model

/-!
# "Opinions never nudge" (constitution article 5): what holds and what does not

Property asked for: *if F3 is an opinion-type value, the verdict is not `nudge`, whatever
the other facts are.*

**Which F3 values are opinion-type.** Condition ② (`cond2`, JS 286: "the main claim is
a checkable fact, not pure opinion", G1.1, G2.1, constitution.5) fails for exactly four of
the five F3 values: `opinion` (constitution.5 第一款, G2.1 追加款, G2.8（四）), `noClaim`
(G2.10 level 0), `satire` (G1.1 OPN) and `questionOnly` (G2.2 追加款第四项). Only `fact`
passes. `opinionType` below is "F3 is not `fact`"; `opinionType_iff_cond2_failed` proves
it is exactly "② fails".

**Result.** As stated, the property is **false** on the model (and so, by the
byte-for-byte enumerator match, on law-program-1.18 mode v3.33). An opinion-type post *is*
nudged when it carries an unsupported incidental level-5 sentence (F10 =
`yes_unsupported`), the post is fully read (F1 = `yes`) and there is no strong scam signal
(F5 ≠ `strong`) (JS 406-410). The nudge then targets **that sentence only**
(`nudge_scope = incidental_sentence`); the opinion itself is never nudged. This is the
exception the law writes on purpose: constitution article 5, paragraph 4 (宪法第五条第四款:
"附带位置的五级说法……方可仅就该句判断提醒；此例外仅免除该说法须为整篇主要说法的要求，
不免除纯观点豁免"), G2.8 第十一项. So "opinions never nudge" holds for the opinion
(the main claim), not for a level-5 fact sentence carried along in an opinion post.

What this file proves, for every input of the single-claim space (12,640,320 inputs):

1. `not_opinion_never_nudges` (and `not_literal_opinion_never_nudges` for F3 = `opinion`
   only): the property as stated is false; concrete counterexample `counterexample`;
   `every_opinion_type_can_nudge`: each of the four opinion-type values has one.
2. `opinion_main_claim_never_nudges`: the main claim of an opinion-type post is never
   nudged (`main_fact_verdict ≠ nudge`, `nudge_scope ≠ main_claim`).
3. `opinion_nudge_iff`: an opinion-type post is nudged exactly when F1 = `yes`,
   F5 ≠ `strong` and F10 = `yes_unsupported`; `opinion_nudge_is_incidental`: such a nudge
   always targets the incidental sentence.
4. `opinion_never_nudges_without_incidental`: the asked property holds once the
   unsupported incidental level-5 sentence is excluded (F10 ≠ `yes_unsupported`).

**Proof method.** Kernel-checked proofs only: `decide` on finite statements (the five F3
values; one concrete input), and a structural proof for the statements over all inputs:
unfold `decideClaim`, name its `let`s (`extract_lets`), show from ② failing that the main
claim's verdict is `not_judged`, `needs_trace` or `no_nudge`, forget the rest of the main
claim (`clear_value`), then split on F1, F5, F10 and those three values (4 · 3 · 7 · 3 = 252
small cases, each closed by `simp`). No `decide` over the whole space (far too slow for
the kernel), no `native_decide`, no `sorry`; the axiom guards at the end fix the axioms.
-/

namespace LawLean.Opinion

open LawLean

/-! ## Opinion-type F3 values -/

/-- F3 is opinion-type: anything but a checkable fact (opinion, no claim, satire,
question only). -/
def opinionType : F3 → Bool
  | .fact => false
  | .opinion | .noClaim | .satire | .questionOnly => true

/-- 观点类 F3 恰好就是条件②（主要说法是可核对的事实）不满足的那几种。
F3 is opinion-type exactly when condition ② fails (`cond2`, JS 286). -/
theorem opinionType_iff_cond2_failed : ∀ a : F3, opinionType a = true ↔ cond2 a = .failed := by
  decide

/-! ## The core lemma -/

/-- The condition under which an opinion-type post is nudged: fully read, no strong scam
signal, and an unsupported incidental level-5 sentence. -/
def incidentalNudge (f : Facts) : Prop :=
  f.f1 = .yes ∧ f.f5 ≠ .strong ∧ f.f10 = some .yesUnsupported

instance (f : Facts) : Decidable (incidentalNudge f) := by
  unfold incidentalNudge; infer_instance

/-- 观点类帖子：主要说法的结论只会是不判断、待溯源或不提醒；整篇提醒当且仅当 `incidentalNudge`，而且提醒的是附带句。
If F3 is opinion-type, then for all other facts: the main claim's verdict is `not_judged`,
`needs_trace` or `no_nudge`; the verdict is `nudge` iff `incidentalNudge f`; `nudge_scope`
is `incidental_sentence` under that condition and null otherwise; and under that condition
the incidental sentence's status is `satisfied`. -/
theorem opinion_tail (f : Facts) (h : opinionType f.f3 = true) :
    ((decideClaim f).mainFact = .notJudged ∨ (decideClaim f).mainFact = .needsTrace ∨
        (decideClaim f).mainFact = .noNudge) ∧
      ((decideClaim f).verdict = .nudge ↔ incidentalNudge f) ∧
      (decideClaim f).nudgeScope = (if incidentalNudge f then some .incidentalSentence else none) ∧
      (incidentalNudge f → (decideClaim f).incidental = .satisfied) := by
  have h2 : cond2 f.f3 = .failed := (opinionType_iff_cond2_failed f.f3).1 h
  unfold incidentalNudge decideClaim
  extract_lets _level _excL5 _src _c5 _pos c2 _c3 _ev _c1 _c4 _others _tr unmet mainFact v1
    mainScope _scamVerdict _tr'
  -- ② failed (JS 282-285), so some condition is unmet (JS 388) ...
  have hu : unmet = true := by simp [unmet, c2, h2]
  -- ... so the main claim ends in JS 390, 391 or 392, never in JS 395 (`nudge`)
  have hm : mainFact = .notJudged ∨ mainFact = .needsTrace ∨ mainFact = .noNudge := by
    simp only [mainFact, hu, ↓reduceIte]
    repeat' split
    all_goals simp
  -- from here on only those three values of the main claim matter
  clear_value _level _excL5 _src _c5 _pos c2 _c3 _ev _c1 _c4 _others _tr unmet mainFact
    _scamVerdict _tr'
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  rcases hm with hm | hm | hm <;> subst hm <;>
    cases f1 <;> cases f5 <;> rcases f10 with _ | ⟨_ | _ | _ | _ | _ | _⟩ <;>
    simp [v1, mainScope]

/-! ## 1. The property as stated is false -/

/-- An opinion post (F3 = `opinion`, a view on public affairs, level 3, the author's own)
that also says one unsupported level-5 thing in passing (F10 = `yes_unsupported`), fully
read, no scam signal. Shape of such a post: "This new policy is a disgrace. And by the way,
stop your blood-pressure pills, they do more harm than good." -/
def counterexample : Facts :=
  { f1 := .yes, f2 := .assertsOwn, f3 := .opinion, f5 := .none, f6a := .viewPublicAffairs,
    f7 := .lNone, f8 := .notSpecific, f9 := .none, f10 := some .yesUnsupported }

/-- 反例：观点帖夹带一句没依据的五级句，整篇结论是“提醒”，但提醒的只是那一句，主要说法本身是“不提醒”。
On `counterexample` the verdict is `nudge`, the nudge targets the incidental sentence, the
main claim's own verdict is `no_nudge` and condition ② has failed. -/
theorem counterexample_decision :
    (decideClaim counterexample).verdict = .nudge ∧
    (decideClaim counterexample).nudgeScope = some .incidentalSentence ∧
    (decideClaim counterexample).incidental = .satisfied ∧
    (decideClaim counterexample).mainFact = .noNudge ∧
    (decideClaim counterexample).c2 = .failed := by
  decide

/-- 字面上的“观点类 F3 一律不提醒（不管其他事实）”不成立。
The property "F3 opinion-type ⇒ verdict ≠ nudge, for all other facts" is false. -/
theorem not_opinion_never_nudges :
    ¬ ∀ f : Facts, opinionType f.f3 = true → (decideClaim f).verdict ≠ .nudge :=
  fun h => h counterexample rfl counterexample_decision.1

/-- 只看 F3 = opinion（狭义的观点）也不成立。
Also false for the literal value F3 = `opinion`. -/
theorem not_literal_opinion_never_nudges :
    ¬ ∀ f : Facts, f.f3 = .opinion → (decideClaim f).verdict ≠ .nudge :=
  fun h => h counterexample rfl counterexample_decision.1

/-- 观点类 F3 的四种取值（观点、没论断、讽刺、只是提问）各有整篇被提醒的输入（都经由附带五级句）。
For each of the four opinion-type F3 values some input has the verdict `nudge`. -/
theorem every_opinion_type_can_nudge :
    ∀ a : F3, opinionType a = true →
      ∃ f : Facts, f.f3 = a ∧ (decideClaim f).verdict = .nudge := by
  intro a ha
  refine ⟨{ counterexample with f3 := a }, rfl, ?_⟩
  exact ((opinion_tail _ ha).2.1).2 ⟨rfl, (show F5.none ≠ F5.strong by decide), rfl⟩

/-! ## 2. The main claim of an opinion-type post is never nudged -/

/-- 观点类主要说法本身永远不提醒：main_fact_verdict 不是提醒，提醒范围也绝不是主要说法。
If F3 is opinion-type, then for all other facts the main claim is not nudged:
`main_fact_verdict ≠ nudge` and `nudge_scope ≠ main_claim`. -/
theorem opinion_main_claim_never_nudges (f : Facts) (h : opinionType f.f3 = true) :
    (decideClaim f).mainFact ≠ .nudge ∧ (decideClaim f).nudgeScope ≠ some .mainClaim := by
  obtain ⟨hm, -, hs, -⟩ := opinion_tail f h
  refine ⟨?_, ?_⟩
  · rcases hm with hm | hm | hm <;> rw [hm] <;> decide
  · rw [hs]; split <;> simp

/-! ## 3. When an opinion-type post is nudged -/

/-- 观点帖整篇被提醒，当且仅当：看全读完（F1=yes）、没有强诈骗信号（F5≠strong）、有一句没依据的附带五级句（F10=yes_unsupported）。
If F3 is opinion-type, then for all other facts: verdict = `nudge` ⇔ F1 = `yes` ∧
F5 ≠ `strong` ∧ F10 = `yes_unsupported`. -/
theorem opinion_nudge_iff (f : Facts) (h : opinionType f.f3 = true) :
    (decideClaim f).verdict = .nudge ↔
      (f.f1 = .yes ∧ f.f5 ≠ .strong ∧ f.f10 = some .yesUnsupported) :=
  (opinion_tail f h).2.1

/-- 观点帖若被提醒，提醒的一定是那句附带五级句，不是观点本身。
If F3 is opinion-type and the verdict is `nudge`, the nudge targets the incidental level-5
sentence (`nudge_scope = incidental_sentence`, `incidental.status = satisfied`). -/
theorem opinion_nudge_is_incidental (f : Facts) (h : opinionType f.f3 = true)
    (hv : (decideClaim f).verdict = .nudge) :
    (decideClaim f).nudgeScope = some .incidentalSentence ∧
      (decideClaim f).incidental = .satisfied := by
  obtain ⟨-, hiff, hs, hi⟩ := opinion_tail f h
  have hc : incidentalNudge f := hiff.1 hv
  exact ⟨by simp [hs, hc], hi hc⟩

/-! ## 4. The property, without an unsupported incidental level-5 sentence -/

/-- 没有“没依据的附带五级句”时，观点类帖子一律不提醒（不管其他事实）。
If F3 is opinion-type and F10 is not `yes_unsupported`, the verdict is not `nudge`, for all
other facts. -/
theorem opinion_never_nudges_without_incidental (f : Facts) (h : opinionType f.f3 = true)
    (h10 : f.f10 ≠ some .yesUnsupported) : (decideClaim f).verdict ≠ .nudge :=
  fun hv => h10 ((opinion_nudge_iff f h).1 hv).2.2

/-! ## Axiom guards (the build fails if a proof starts to use `sorry`, `native_decide` or a new axiom) -/

/-- info: 'LawLean.Opinion.opinionType_iff_cond2_failed' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinionType_iff_cond2_failed

/-- info: 'LawLean.Opinion.opinion_tail' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinion_tail

/-- info: 'LawLean.Opinion.counterexample_decision' depends on axioms: [propext] -/
#guard_msgs in
#print axioms counterexample_decision

/-- info: 'LawLean.Opinion.not_opinion_never_nudges' depends on axioms: [propext] -/
#guard_msgs in
#print axioms not_opinion_never_nudges

/-- info: 'LawLean.Opinion.not_literal_opinion_never_nudges' depends on axioms: [propext] -/
#guard_msgs in
#print axioms not_literal_opinion_never_nudges

/-- info: 'LawLean.Opinion.every_opinion_type_can_nudge' depends on axioms: [propext] -/
#guard_msgs in
#print axioms every_opinion_type_can_nudge

/-- info: 'LawLean.Opinion.opinion_main_claim_never_nudges' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinion_main_claim_never_nudges

/-- info: 'LawLean.Opinion.opinion_nudge_iff' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinion_nudge_iff

/-- info: 'LawLean.Opinion.opinion_nudge_is_incidental' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinion_nudge_is_incidental

/-- info: 'LawLean.Opinion.opinion_never_nudges_without_incidental' depends on axioms: [propext] -/
#guard_msgs in
#print axioms opinion_never_nudges_without_incidental

end LawLean.Opinion
