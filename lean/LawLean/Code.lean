import LawLean.Model

/-!
# The compact output code of one decision

Shared byte for byte with `diff/enum-js.mjs` (`codeOf` there). One input → 10 ASCII
characters (`--fields full`, the default) or 1 character (`--fields verdict`):

| pos | field (JS name) | characters |
|---|---|---|
| 1 | `verdict` | `n` nudge, `x` no_nudge, `j` not_judged, `t` needs_trace, `w` scam_warning, `v` scam_verify |
| 2 | `main_fact_verdict` | same letters |
| 3 | `fact_verdict` | same letters, `-` = null |
| 4 | `nudge_scope` | `m` main_claim, `i` incidental_sentence, `-` null |
| 5 | `trace_scope` | same as 4 |
| 6 | `incidental.status` | `a` not_applicable, `s` satisfied, `t` needs_trace |
| 7 | `stakes.level` | `0`–`5`, `u` = null |
| 8 | `stakes.exception_l5` | `e` true, `-` false |
| 9 | `trace` flags | `B64[needed·1 + skipped_by_g213·2 + exempt·4 + unseen_doubt·8 + shown_original·16 + repsrc·32]` |
| 10 | `failed` conditions | `B64[scam·1 + ⑤·2 + ①·4 + ②·8 + ③·16 + ④·32]` (bit set = the id is in `failed`) |

`B64` = `0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/` (index → char).
The JS side writes `?` for any value it does not expect and `!` ×10 when `decide`
throws; the Lean side never writes either.

What the product reads off these: gate = level ≥ 4
(position 7); nudge level of a nudge = 5 when the scope is the incidental sentence,
else the level (positions 4, 7).
-/

namespace LawLean

def Verdict.code : Verdict → Char
  | .nudge => 'n' | .noNudge => 'x' | .notJudged => 'j' | .needsTrace => 't'
  | .scamWarning => 'w' | .scamVerify => 'v'

def optVerdictCode : Option Verdict → Char
  | none => '-'
  | some v => v.code

def scopeCode : Option Scope → Char
  | none => '-'
  | some .mainClaim => 'm'
  | some .incidentalSentence => 'i'

def IncStatus.code : IncStatus → Char
  | .notApplicable => 'a' | .satisfied => 's' | .needsTrace => 't'

def levelCode : Option Nat → Char
  | none => 'u'
  | some n => if n ≤ 9 then Char.ofNat (48 + n) else '?'

def b64Alphabet : String :=
  "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/"

def b64 (n : Nat) : Char := (b64Alphabet.toList.getD n '?')

def bit (b : Bool) (w : Nat) : Nat := if b then w else 0

def Trace.bits (t : Trace) : Nat :=
  bit t.needed 1 + bit t.skippedByG213 2 + bit t.exempt 4 + bit t.unseenDoubt 8 +
  bit t.shownOriginal 16 + bit t.repsrc 32

/-- `scam` (bit 1) never fails in JS (`satisfied` or `not_applicable`, JS 231-234). -/
def Decision.failedBits (d : Decision) : Nat :=
  bit (d.c5 == .failed) 2 + bit (d.c1 == .failed) 4 + bit (d.c2 == .failed) 8 +
  bit (d.c3 == .failed) 16 + bit (d.c4 == .failed) 32

/-- The 10-character code (`--fields full`). -/
def Decision.code (d : Decision) : String :=
  String.ofList [d.verdict.code, d.mainFact.code, optVerdictCode d.factVerdict,
    scopeCode d.nudgeScope, scopeCode d.traceScope, d.incidental.code, levelCode d.level,
    (if d.exceptionL5 then 'e' else '-'), b64 d.trace.bits, b64 d.failedBits]

/-- The output fields. -/
inductive Fields where
  | full | verdict
  deriving DecidableEq, Repr

def Decision.codeOf (fs : Fields) (d : Decision) : String :=
  match fs with
  | .full => d.code
  | .verdict => String.singleton d.verdict.code

/-- The JS names of the six verdicts, in the order of the summary line. -/
def Verdict.js : Verdict → String
  | .nudge => "nudge" | .noNudge => "no_nudge" | .notJudged => "not_judged"
  | .needsTrace => "needs_trace" | .scamWarning => "scam_warning" | .scamVerify => "scam_verify"

def Verdict.idx : Verdict → Nat
  | .nudge => 0 | .noNudge => 1 | .notJudged => 2 | .needsTrace => 3 | .scamWarning => 4
  | .scamVerify => 5

end LawLean
