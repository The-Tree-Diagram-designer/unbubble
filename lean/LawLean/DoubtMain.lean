import LawLean.Code
import LawLean.Doubt

/-!
# `lake exe doubt`: the app's doubt rule (doubt-cut-1 + `decideUnsure`) on lines from stdin

One answer per line: `<F1 F2 F3 F5 F6a F7 F8 F9 F10>:<R1 R2 R3 R6a R7 R8 R9 R10>`, facts as
base-36 positions in `Enum.all` (F10 `0` = not asked, else position + 1), runner-ups `-` (not
near the edge) or the position of the runner-up answer (F10: in the six answers).
Output (`diff/doubt-js.mjs eval` prints the same from the JS program): `verdict`,
`fact_verdict`, `main_fact_verdict`, `nudge_scope`, `incidental_withdrawn` (`w` / `-`), then
the eight marks F1 F2 F3 F6a F7 F8 F9 F10 as `0` / `1`; `!` for a line that does not parse.
-/

open LawLean

def digit36' (c : Char) : Option Nat :=
  if '0' ≤ c ∧ c ≤ '9' then some (c.toNat - '0'.toNat)
  else if 'a' ≤ c ∧ c ≤ 'z' then some (c.toNat - 'a'.toNat + 10)
  else none

def pickAt {α : Type} [Enum α] (c : Char) : Option α := do
  let i ← digit36' c
  (Enum.all : List α)[i]?

def runnerAt {α : Type} [Enum α] (c : Char) : Option (Option α) :=
  if c == '-' then some none else (pickAt (α := α) c).map some

def parseDoubt (line : String) : Option (Facts × Runners) := do
  match line.splitOn ":" with
  | [a, b] =>
    match a.toList, b.toList with
    | [c1, c2, c3, c5, c6, c7, c8, c9, c10], [r1, r2, r3, r6, r7, r8, r9, r10] =>
      let f1 ← pickAt c1
      let f2 ← pickAt c2
      let f3 ← pickAt c3
      let f5 ← pickAt c5
      let f6a ← pickAt c6
      let f7 ← pickAt c7
      let f8 ← pickAt c8
      let f9 ← pickAt c9
      let f10 ← pickAt (α := Option F10) c10
      let g1 ← runnerAt r1
      let g2 ← runnerAt r2
      let g3 ← runnerAt r3
      let g6 ← runnerAt r6
      let g7 ← runnerAt r7
      let g8 ← runnerAt r8
      let g9 ← runnerAt r9
      let g10 ← runnerAt r10
      pure ({ f1, f2, f3, f5, f6a, f7, f8, f9, f10 },
            { f1 := g1, f2 := g2, f3 := g3, f6a := g6, f7 := g7, f8 := g8, f9 := g9, f10 := g10 })
    | _, _ => none
  | _ => none

def LawLean.UnsureOut.code (o : UnsureOut) (u : Unsure) : String :=
  let b (x : Bool) := if x then '1' else '0'
  String.ofList [optVerdictCode o.verdict, optVerdictCode o.factVerdict, o.mainFact.code,
    scopeCode o.nudgeScope, if o.withdrawn then 'w' else '-',
    b u.f1, b u.f2, b u.f3, b u.f6a, b u.f7, b u.f8, b u.f9, b u.f10]

partial def dloop (h : IO.FS.Stream) (out : IO.FS.Stream) (n : Nat) : IO Nat := do
  let line ← h.getLine
  if line.isEmpty then return n
  let l := String.ofList (line.toList.filter (fun c => c != (Char.ofNat 10) && c != (Char.ofNat 13)))
  let code := match parseDoubt l with
    | some (f, r) => (decideApp f r).code (marks f r)
    | none => "!"
  out.putStrLn code
  dloop h out (n + 1)

def main : IO UInt32 := do
  let n ← dloop (← IO.getStdin) (← IO.getStdout) 0
  IO.eprintln s!"lean: answers={n}"
  return 0
