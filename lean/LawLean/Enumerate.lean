import LawLean.Code

/-!
# `lake exe enumerate`: every input of the single-claim space, in the fixed order

Prints one line per (F1, F2, F3, F5, F7, F8, F9, F10) combination (665,280 lines), each
the codes of its 19 F6a values concatenated (`LawLean/Code.lean`), then a newline. The
loop order is `Facts.all` (`LawLean/Facts.lean`): F1 › F2 › F3 › F5 › F7 › F8 › F9 ›
F10 › F6a, every fact in schema order, F10 "not asked" first. `diff/enum-js.mjs` prints
the same bytes from the JS law program.

Usage:

    lake exe enumerate [--fields full|verdict] [--rows N] [--at I[,I…]]

- `--fields full` (default): 10 characters per input (190 + 1 per line, 127,068,480
  bytes); `--fields verdict`: 1 character per input (20 per line, 13,305,600 bytes).
- `--rows N`: only the first N lines.
- `--at I,J,…`: instead, one line per input index `I` (0-based, the position in the
  fixed order): `I <facts as JSON> <full code>`.

stderr gets `summary inputs=… rows=… nudge=… no_nudge=… not_judged=… needs_trace=…
scam_warning=… scam_verify=…` (the same line the JS prints) and
`lean: guard_failures=…` (inputs where the JS guard of JS 432 would throw; expected 0).
-/

open LawLean

structure Config where
  fields : LawLean.Fields := .full
  rows : Nat := 665280
  at? : Option (List Nat) := none

partial def parseArgs (cfg : Config) : List String → Except String Config
  | [] => .ok cfg
  | "--fields" :: "full" :: rest => parseArgs { cfg with fields := .full } rest
  | "--fields" :: "verdict" :: rest => parseArgs { cfg with fields := .verdict } rest
  | "--rows" :: n :: rest =>
    match n.toNat? with
    | some k => parseArgs { cfg with rows := k } rest
    | none => .error s!"--rows: not a number: {n}"
  | "--at" :: is :: rest =>
    let parts := is.splitOn ","
    let nums := parts.filterMap String.toNat?
    if nums.length != parts.length then .error s!"--at: not a list of numbers: {is}"
    else parseArgs { cfg with at? := some nums } rest
  | a :: _ => .error s!"unknown argument {a} (usage: enumerate [--fields full|verdict] [--rows N] [--at I,J,...])"

/-- Mixed-radix decoding of an input index in the fixed order (sizes 4 8 5 3 11 6 3 7 19,
F6a fastest). -/
def decodeIndex (i : Nat) : Option Facts := do
  let a6 := (Enum.all : List F6a).toArray
  let a10 := (Enum.all : List (Option F10)).toArray
  let a9 := (Enum.all : List F9).toArray
  let a8 := (Enum.all : List F8).toArray
  let a7 := (Enum.all : List F7).toArray
  let a5 := (Enum.all : List F5).toArray
  let a3 := (Enum.all : List F3).toArray
  let a2 := (Enum.all : List F2).toArray
  let a1 := (Enum.all : List F1).toArray
  let f6a ← a6[i % 19]?
  let i := i / 19
  let f10 ← a10[i % 7]?
  let i := i / 7
  let f9 ← a9[i % 3]?
  let i := i / 3
  let f8 ← a8[i % 6]?
  let i := i / 6
  let f7 ← a7[i % 11]?
  let i := i / 11
  let f5 ← a5[i % 3]?
  let i := i / 3
  let f3 ← a3[i % 5]?
  let i := i / 5
  let f2 ← a2[i % 8]?
  let i := i / 8
  let f1 ← a1[i]?
  pure { f1, f2, f3, f5, f6a, f7, f8, f9, f10 }

def summaryLine (inputs rows : Nat) (counts : Array Nat) : String :=
  let vs : List Verdict := [.nudge, .noNudge, .notJudged, .needsTrace, .scamWarning, .scamVerify]
  let parts := vs.map fun v => s!"{v.js}={counts.getD v.idx 0}"
  s!"summary inputs={inputs} rows={rows} " ++ " ".intercalate parts

def main (args : List String) : IO UInt32 := do
  match parseArgs {} args with
  | .error e =>
    IO.eprintln e
    return 2
  | .ok cfg =>
  let out ← IO.getStdout
  if let some idxs := cfg.at? then
    for i in idxs do
      match decodeIndex i with
      | some f => out.putStrLn s!"{i} {f.json} {(decideClaim f).code}"
      | none =>
        IO.eprintln s!"--at {i}: outside 0..12640319"
        return 2
    out.flush
    return 0
  let mut counts : Array Nat := #[0, 0, 0, 0, 0, 0]
  let mut rows := 0
  let mut inputs := 0
  let mut guardFails := 0
  for f1 in (Enum.all : List F1) do
   for f2 in (Enum.all : List F2) do
    for f3 in (Enum.all : List F3) do
     for f5 in (Enum.all : List F5) do
      for f7 in (Enum.all : List F7) do
       for f8 in (Enum.all : List F8) do
        for f9 in (Enum.all : List F9) do
         for f10 in (Enum.all : List (Option F10)) do
          if rows < cfg.rows then
            let mut line := ""
            for f6a in (Enum.all : List F6a) do
              let d := decideClaim { f1, f2, f3, f5, f6a, f7, f8, f9, f10 }
              line := line ++ d.codeOf cfg.fields
              counts := counts.modify d.verdict.idx (· + 1)
              if !d.guardOk then guardFails := guardFails + 1
              inputs := inputs + 1
            out.putStr (line.push '\n')
            rows := rows + 1
  out.flush
  IO.eprintln (summaryLine inputs rows counts)
  IO.eprintln s!"lean: guard_failures={guardFails}"
  return 0
