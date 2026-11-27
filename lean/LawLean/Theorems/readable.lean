import LawLean.Model
import LawLean.Theorems.scam
import LawLean.Theorems.total

/-!
# 看不全、读不完的帖子从不提醒（F1 ≠ yes ⇒ no nudge）

Over the whole offline single-claim space, about `decideClaim` (law-program-1.18, mode
v3.33): when the post is not seen whole and read to the end (F1 = `missing_media`,
`cut_off` or `unreadable`; G1.4, G2.2（五）, G2.2 追加款第三项), the post is never nudged —
neither the main claim nor the incidental level-5 sentence (G1.5 追加款, G2.2 追加款第五项:
“整篇没看全、读完，附带句也不提醒”, JS 408 and 414).

- `mainFact_of_not_yes`: the main claim is `not_judged` (JS 240-246 fail ⑤, JS 390).
- `not_yes_never_nudges`: `verdict ≠ nudge`, `fact_verdict ≠ nudge`, `nudge_scope = null`,
  the incidental sentence is never `satisfied` nor `needs_trace`.
- `not_yes_verdict`: the exact verdict: `scam_warning` (F5 = strong), `scam_verify`
  (F5 = check), else `not_judged` — whatever the other seven facts say.

Proof: the main-claim verdict reduces by `rfl` once F1 is fixed (⑤ fails first in the JS
1035 chain); then `Scam.afterMain` and `channels` (both bound to `decideClaim` by `rfl`)
are checked by kernel `decide` over F1 × F5 × Option F10 (3 · 3 · 7 cases).
-/

namespace LawLean
namespace Readable

/-- 看不全时主要说法“不该判断”(JS 390: `c5.status === 'failed'` comes first). -/
theorem mainFact_of_not_yes (f : Facts) (h : f.f1 ≠ .yes) :
    (decideClaim f).mainFact = .notJudged := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  cases f1 with
  | yes => exact absurd rfl h
  | missingMedia => rfl
  | cutOff => rfl
  | unreadable => rfl

/-- The tail over the small space (kernel `decide`, 63 cases). -/
theorem tail_not_yes : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10), f1 ≠ .yes →
    (Scam.afterMain f1 f5 f10 .notJudged).1 ≠ .nudge ∧
    (Scam.afterMain f1 f5 f10 .notJudged).2.1 = none ∧
    (Scam.afterMain f1 f5 f10 .notJudged).2.2 = .notApplicable ∧
    (Total.channels f1 f5 f10 .notJudged).2.1 ≠ some .nudge ∧
    (Scam.afterMain f1 f5 f10 .notJudged).1 =
      (match f5 with | .strong => .scamWarning | .check => .scamVerify | .none => .notJudged) := by
  decide

/-- **看不全、读不完的帖子从不提醒（整篇，附带五级句也算在内）。**
F1 ≠ `yes` ⇒ the verdict is not `nudge`, the fact channel is not `nudge`, there is no
nudge scope, and the incidental level-5 sentence is `not_applicable` (neither nudged nor
sent to trace). G1.4, G1.5 追加款, G2.2 追加款第五项; JS 390, 408, 1060. -/
theorem not_yes_never_nudges (f : Facts) (h : f.f1 ≠ .yes) :
    (decideClaim f).verdict ≠ .nudge ∧
    (decideClaim f).factVerdict ≠ some .nudge ∧
    (decideClaim f).nudgeScope = none ∧
    (decideClaim f).incidental = .notApplicable := by
  have t := tail_not_yes f.f1 f.f5 f.f10 h
  rw [← mainFact_of_not_yes f h] at t
  have hc := congrArg (fun p => p.2.1) (Total.channels_eq f)
  simp only at hc
  refine ⟨?_, ?_, ?_, ?_⟩
  · rw [Scam.verdict_eq]; exact t.1
  · rw [hc]; exact t.2.2.2.1
  · rw [Scam.nudgeScope_eq]; exact t.2.1
  · rw [Scam.incidental_eq]; exact t.2.2.1

/-- The exact verdict of a post that is not seen whole: the scam channel alone decides
(`scam_warning` for a strong signal, `scam_verify` for a check signal), else `not_judged`. -/
theorem not_yes_verdict (f : Facts) (h : f.f1 ≠ .yes) :
    (decideClaim f).verdict =
      (match f.f5 with | .strong => .scamWarning | .check => .scamVerify | .none => .notJudged) := by
  have t := tail_not_yes f.f1 f.f5 f.f10 h
  rw [Scam.verdict_eq, mainFact_of_not_yes f h]; exact t.2.2.2.2

/-! ## Axiom guards -/

/-- info: 'LawLean.Readable.not_yes_never_nudges' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms not_yes_never_nudges

/-- info: 'LawLean.Readable.not_yes_verdict' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms not_yes_verdict

end Readable
end LawLean
