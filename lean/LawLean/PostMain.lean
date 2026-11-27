import LawLean.Code
import LawLean.Post
import LawLean.TraceIn

/-!
# `lake exe post`: the decision of posts read from stdin (multi-claim differential test)

One post per input line: `<F1><F5>:<claim>[,<claim>…]`, every fact a base-36 digit = its
position in `Enum.all` (schema order); a claim is 9 digits `F2 F3 F6a F7 F8 F9 F10 T IT`,
F10 `0` = not asked (else position + 1), `T` / `IT` = the claim's `trace` /
`incidental_trace` (`0` = none, else position + 1 in `TRACE_RESULTS`).
Output per line (`diff/post-js.mjs eval` prints the same from the JS program): the
10-character code of the post's decision object (`LawLean/Code.lean`), then
`multi.deciding_claim` (a digit), then the bit masks of `multi.nudge_claims` and
`multi.trace_claims` (B64), or `!` for a line that does not parse. `--flat`: one-claim lines,
the flat decision `decideClaimT` (10 characters only).
-/

open LawLean

def digit36 (c : Char) : Option Nat :=
  if '0' ≤ c ∧ c ≤ '9' then some (c.toNat - '0'.toNat)
  else if 'a' ≤ c ∧ c ≤ 'z' then some (c.toNat - 'a'.toNat + 10)
  else none

def pickAt {α : Type} [Enum α] (c : Char) : Option α := do
  let i ← digit36 c
  (Enum.all : List α)[i]?

def parseClaim (s : String) : Option (Claim × Nat × Nat) := do
  match s.toList with
  | [a, b, c, d, e, f, g, t, it] =>
    let f2 ← pickAt a
    let f3 ← pickAt b
    let f6a ← pickAt c
    let f7 ← pickAt d
    let f8 ← pickAt e
    let f9 ← pickAt f
    let f10 ← pickAt (α := Option F10) g
    let t ← digit36 t
    let it ← digit36 it
    pure ({ f2, f3, f6a, f7, f8, f9, f10 }, t, it)
  | _ => none

def parsePost (line : String) : Option (F1 × F5 × List (Claim × Nat × Nat)) := do
  match line.splitOn ":" with
  | [h, cs] =>
    match h.toList with
    | [a, b] =>
      let f1 ← pickAt a
      let f5 ← pickAt b
      let claims ← (cs.splitOn ",").mapM parseClaim
      pure (f1, f5, claims)
    | _ => none
  | _ => none

def maskOf (is : List Nat) : Nat := is.foldl (fun m i => m + 2 ^ i) 0

def LawLean.PostDecision.code (p : PostDecision) : String :=
  match p.record with
  | none => "!"
  | some d => d.code ++ String.singleton (Char.ofNat (48 + p.k)) ++
      String.singleton (b64 (maskOf p.nudgeClaims)) ++ String.singleton (b64 (maskOf p.traceClaims))

partial def loop (flat : Bool) (h : IO.FS.Stream) (out : IO.FS.Stream) (n : Nat) : IO Nat := do
  let line ← h.getLine
  if line.isEmpty then return n
  let l := String.ofList (line.toList.filter (fun c => c != (Char.ofNat 10) && c != (Char.ofNat 13)))
  let code := match parsePost l with
    | some (f1, f5, cs) =>
      let tr (n : Nat) : Option TraceResult :=
        if n == 0 then none else (Enum.all : List TraceResult)[n - 1]?
      if !cs.all (fun x => x.2.1 ≤ 6 && x.2.2 ≤ 6) then "!"
      else if flat then
        match cs with
        | [(c, t, it)] => (decideClaimT (c.facts f1 f5) (tr t) (tr it)).code
        | _ => "!"
      else
        (decidePostT f1 f5 (cs.map fun x => (x.1, tr x.2.1, tr x.2.2))).code
    | none => "!"
  out.putStrLn code
  loop flat h out (n + 1)

def main (args : List String) : IO UInt32 := do
  let n ← loop (args.contains "--flat") (← IO.getStdin) (← IO.getStdout) 0
  IO.eprintln s!"lean: posts={n}"
  return 0
