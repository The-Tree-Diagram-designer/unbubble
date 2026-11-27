/-!
# Toolchain smoke test

A hello-world check that the kernel accepts `decide` proofs in this project.
The real model (law-program v3.33, single claim, conclusion only) goes in other
modules under `LawLean/`.

Trust rule for this pilot: proofs use `decide` (kernel-checked), never
`native_decide`. The `#guard_msgs` blocks below make the build fail if a proof
starts to depend on any axiom: in Lean 4.36 a `native_decide` proof shows up as
an auxiliary axiom `<thm>._native.native_decide.ax_…`, and `sorry` as `sorryAx`
(both checked by hand).
-/

namespace LawLean

def hello : String := "world"

/-- The six conclusions the law program can return for one post. -/
inductive Verdict where
  | nudge | noNudge | notJudged | needsTrace | scamWarning | scamVerify
  deriving DecidableEq, Repr

/-- Hello-world theorem, closed by `decide`. -/
theorem two_plus_two : 2 + 2 = 4 := by decide

/-- A statement over every value of a finite type: split into the six cases,
each closed by `decide`. (Core Lean has no `Fintype`, so `decide` cannot take
the `∀` directly; the pilot will need its own finite-enumeration instances.) -/
theorem verdict_eq_self (v : Verdict) : (v == v) = true := by
  cases v <;> decide

/-- info: 'LawLean.two_plus_two' does not depend on any axioms -/
#guard_msgs in
#print axioms two_plus_two

/-- info: 'LawLean.verdict_eq_self' does not depend on any axioms -/
#guard_msgs in
#print axioms verdict_eq_self

end LawLean
