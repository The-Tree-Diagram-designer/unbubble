import LawLean.Model

/-!
# The doubt layer as the app uses it: doubt-cut-1 + `decideUnsure` (law-program-1.18, v3.33)

**`decideUnsure(facts, { unsure, law: 'v3.33' })`** (JS 805; G2.13 追加款第三项 and its
later addenda — "拿不准的，按不提醒的一边认定；五级例外按提醒一边")
on one flat answer, no trace results. Modelled branch by branch:

- pre-block: an unsure strong F5 → F5 none (B6); an unsure F8
  `named_weak_source` → `named_primary_source` (W2); D17(a): an unsure F3 (fact or
  opinion) on F6a `refuse_medicine`, with F1 and F2 not unsure → F3 fact.
- no doubted fact among F1 F2 F3 F6a F7 F8 F9 F10 (JS 821, 824) → the plain decision.
- S1 (JS 829): level-5 exception, no own/completeness/opinion doubt, main claim not
  nudged, F7 / F9 doubted → decide again with F7 `L_none` / F9 none.
- the main claim (JS 840), the incidental sentence (JS 855-860), the channels.

Unsure F4 / F6 are left out: F4 (主次) and F6 (the step-two item) are not inputs of the
model, and under doubt-cut-1 F4 is never marked (its runner-up never changes the verdict).

**doubt-cut-1** (the app's `MultiClaimDecoder`): a head whose top probability
is at most the cut-off is *near the edge*; it is **unsure only when its runner-up changes
the verdict class** (N nudge / T needs_trace / S scam_warning / X the rest, the app's
`FactDecoder.cls`), and **F5 is never unsure**. The probabilities are outside the model:
a `Runners` value gives, for each head near the edge, its runner-up answer (`none` = not
near the edge). `decideApp` = the marks, then `decideUnsure` (JS: only when a mark exists;
without marks `decideUnsure` returns the plain decision anyway).

A post of several claims is decided per claim with the post marks plus the claim's own
(`decideUnsureClaims`, JS 899) and merged by the same `combineClaimDecisions` as
`decide` (`LawLean/Post.lean`).
-/

namespace LawLean

/-- The `unsure` marks (`true` = the key is present). `f5` exists for JS fidelity;
doubt-cut-1 never sets it. -/
structure Unsure where
  f1 : Bool := false
  f2 : Bool := false
  f3 : Bool := false
  f5 : Bool := false
  f6a : Bool := false
  f7 : Bool := false
  f8 : Bool := false
  f9 : Bool := false
  f10 : Bool := false
  deriving DecidableEq, Repr

/-- `fs.length > 0` (JS 821: the marks among `DOUBT_FACTS`; F5 is not one). -/
def Unsure.any (u : Unsure) : Bool :=
  u.f1 || u.f2 || u.f3 || u.f6a || u.f7 || u.f8 || u.f9 || u.f10

/-- What `decideUnsure` returns (the compared fields). -/
structure UnsureOut where
  verdict : Option Verdict
  factVerdict : Option Verdict
  mainFact : Verdict
  nudgeScope : Option Scope
  withdrawn : Bool
  deriving DecidableEq, Repr

/-- The facts `decideUnsure` decides on after its pre-block. -/
def preFacts (f : Facts) (u : Unsure) : Facts :=
  let d17a := u.f3 && !u.f1 && !u.f2 && f.f6a == .refuseMedicine &&
              (f.f3 == .fact || f.f3 == .opinion)                       -- JS 816 (isD17a: the impact)
  { f with
    f5 := if u.f5 && f.f5 == .strong then .none else f.f5               -- JS 811 (B6)
    f8 := if u.f8 && f.f8 == .namedWeakSource then .namedPrimarySource else f.f8   -- JS 815 (W2)
    f3 := if d17a then .fact else f.f3 }                                -- JS 816 (D17(a))

/-- D17(a) applied (`resolvedIn.d17a`, JS 816). -/
def d17aOf (f : Facts) (u : Unsure) : Bool :=
  u.f3 && !u.f1 && !u.f2 && f.f6a == .refuseMedicine && (f.f3 == .fact || f.f3 == .opinion)

/-- An own / completeness / fact-vs-opinion doubt (D17(a) takes the F3 doubt out). -/
def ownDoubtOf (f : Facts) (u : Unsure) : Bool := u.f1 || u.f2 || (u.f3 && !d17aOf f u)

/-- S1 substitutions (JS 831-832): F7 to `L_none`, F9 to none. -/
def s7Of (f : Facts) (u : Unsure) : Bool := u.f7 && (preFacts f u).f7.grade != .L
def s9Of (f : Facts) (u : Unsure) : Bool := u.f9 && (preFacts f u).f9 == .ownEvent

/-- S1 applies (JS 829, 833): level-5 exception, no own doubt, main claim not nudged, a
substitution exists. `d` = the decision on the pre-block facts. -/
def s1Of (f : Facts) (u : Unsure) (d : Decision) : Bool :=
  d.exceptionL5 && !ownDoubtOf f u && d.mainFact != .nudge && (s7Of f u || s9Of f u)

/-- `ff` (JS 828, 834): the facts the main claim is decided on. -/
def ffOf (f : Facts) (u : Unsure) (d : Decision) : Facts :=
  if s1Of f u d then
    { preFacts f u with f7 := if s7Of f u then .lNone else (preFacts f u).f7,
                        f9 := if s9Of f u then .none else (preFacts f u).f9 }
  else preFacts f u

/-- `dm` (JS 828). -/
def dmOf (f : Facts) (u : Unsure) (d : Decision) : Decision :=
  if s1Of f u d then decideClaim (ffOf f u d) else d

/-- The level-5 F8 rule applies (JS 844: “直接提醒还是先交溯源拿不准”). -/
def directOf (f : Facts) (u : Unsure) (d : Decision) : Bool :=
  (dmOf f u d).mainFact == .needsTrace && d.exceptionL5 && !ownDoubtOf f u && u.f8 &&
    !((preFacts f u).f8 == .namedPrimarySource || (preFacts f u).f8 == .attributionDoubt) &&
    !(dmOf f u d).trace.shownOriginal

/-- `m`, the main claim under doubt (JS 840). -/
def mainUnsure (f : Facts) (u : Unsure) (d : Decision) : Verdict :=
  let m0 := (dmOf f u d).mainFact
  let exc := d.exceptionL5
  if m0 == .nudge then
    if ownDoubtOf f u then .noNudge                                     -- JS 841
    else if !exc && (u.f6a || u.f7 || u.f9) then .noNudge               -- JS 842 (F4: not modelled)
    else if !exc && u.f8 then .needsTrace                               -- JS 843
    else .nudge
  else if directOf f u d then                                           -- JS 844
    if (decideClaim { ffOf f u d with f8 := .notSpecific }).mainFact == .nudge then .nudge  --
    else m0                                                             -- JS 851
  else m0

/-- `fv`. -/
def fvUnsure (strong incKept incTraceKept : Bool) (m : Verdict) : Option Verdict :=
  if strong then none
  else if m == .nudge || incKept then some .nudge
  else if incTraceKept && m != .needsTrace then some .needsTrace
  else some m

/-- **`decideUnsure`** of law-program-1.18, mode v3.33, one flat answer, no trace results. -/
def decideUnsure (f : Facts) (u : Unsure) : UnsureOut :=
  let d := decideClaim (preFacts f u)                                   -- JS 820
  if !u.any then                                                        -- JS 824
    { verdict := some d.verdict, factVerdict := d.factVerdict, mainFact := d.mainFact,
      nudgeScope := d.nudgeScope, withdrawn := false }
  else
  let m := mainUnsure f u d
  -- the incidental level-5 sentence: only F1 and F10 count (JS 855-860)
  let incEligible := d.incidental == .satisfied
  let incKept := incEligible && !u.f1 && !u.f10
  let incTrace := d.incidental == .needsTrace
  let incTraceKept := incTrace && !u.f1 && !u.f10
  let withdrawn := (incEligible && !incKept) || (incTrace && !incTraceKept)
  -- combined as decide() does
  let fv := fvUnsure (d.scamVerdict == .scamAlert) incKept incTraceKept m
  let verdict := combineChannelsV325 fv d.scamVerdict
  { verdict, factVerdict := fv, mainFact := m,
    nudgeScope := if verdict == some .nudge then
        (if m == .nudge then some .mainClaim else some .incidentalSentence) else none,
    withdrawn }

/-! ## doubt-cut-1 -/

/-- The runner-up answer of each head near the edge (`none` = not near). F5 has none:
doubt-cut-1 never marks it. -/
structure Runners where
  f1 : Option F1 := none
  f2 : Option F2 := none
  f3 : Option F3 := none
  f6a : Option F6a := none
  f7 : Option F7 := none
  f8 : Option F8 := none
  f9 : Option F9 := none
  f10 : Option F10 := none
  deriving DecidableEq, Repr

/-- The app's verdict class (`FactDecoder.cls`). -/
def Verdict.cls : Verdict → Nat
  | .nudge => 0 | .needsTrace => 1 | .scamWarning => 2 | _ => 3

/-- Does reading `g` instead of `f` change the verdict class? -/
def clsChanges (f g : Facts) : Bool :=
  (decideClaim g).verdict.cls != (decideClaim f).verdict.cls

/-- **doubt-cut-1 marks**: a head near the edge is unsure only when its runner-up changes the
verdict class; F5 never. -/
def marks (f : Facts) (r : Runners) : Unsure :=
  { f1 := r.f1.any fun x => clsChanges f { f with f1 := x }
    f2 := r.f2.any fun x => clsChanges f { f with f2 := x }
    f3 := r.f3.any fun x => clsChanges f { f with f3 := x }
    f5 := false
    f6a := r.f6a.any fun x => clsChanges f { f with f6a := x }
    f7 := r.f7.any fun x => clsChanges f { f with f7 := x }
    f8 := r.f8.any fun x => clsChanges f { f with f8 := x }
    f9 := r.f9.any fun x => clsChanges f { f with f9 := x }
    f10 := r.f10.any fun x => clsChanges f { f with f10 := some x } }

/-- **The app's decision of one claim with the doubt rule**: doubt-cut-1, then `decideUnsure`. -/
def decideApp (f : Facts) (r : Runners) : UnsureOut :=
  decideUnsure f (marks f r)

end LawLean
