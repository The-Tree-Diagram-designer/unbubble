import LawLean.Model

/-!
# Several main claims in one post: MULTI-1 (law-program-1.18, mode v3.33)

`decide(facts, { law: 'v3.33' })` with `facts = { F1, F5, claims: [c₁, …, cₙ] }` (JS 189 →
`decideClaims`, JS 540): every claim is decided alone by `decideOne` on the post facts
F1, F5 plus its own claim facts (`claimFacts`, JS 522), then the per-claim decisions are
combined by `combineClaimDecisions` (JS 531). G2.1 第 4 追加款第三项:
“任一个说法依上句提醒的，整篇提醒 …；没有说法提醒、而任一个说法待溯源的，整篇待溯源（标 V）；
都不是的，整篇不提醒”.

The merge reads each claim's decision only through `fact_verdict`, `scam_verdict` (the
first claim's; every claim has the same F5), `stakes.level`, `nudge_scope` and
`trace_scope`. The returned object is the decision of the *deciding claim* `k`
(`decidingClaim`, JS 501) with `verdict`, `fact_verdict`, `nudge_scope`,
`trace_scope` replaced (JS 548), plus `multi.deciding_claim`, `nudge_claims`,
`trace_claims`.

The merge is written over a list of per-claim *decisions* (`mergePost`), so the same code
serves the decision with trace results (`LawLean/TraceIn.lean`) and the doubt layer
(`LawLean/Doubt.lean`), which JS combines with the same `combineClaimDecisions`
(JS 546, 906).
-/

namespace LawLean

/-- The facts of one main claim (`CLAIM_FACTS`, JS 493, without F4 and F6: F4 only names
the claim, F6 is outside the modelled space). -/
structure Claim where
  f2 : F2
  f3 : F3
  f6a : F6a
  f7 : F7
  f8 : F8
  f9 : F9
  f10 : Option F10
  deriving DecidableEq, Repr

/-- `claimFacts` (JS 522): the post facts F1, F5 plus the claim's own facts. -/
def Claim.facts (f1 : F1) (f5 : F5) (c : Claim) : Facts :=
  { f1, f2 := c.f2, f3 := c.f3, f5, f6a := c.f6a, f7 := c.f7, f8 := c.f8, f9 := c.f9, f10 := c.f10 }

/-- `combineClaims` (JS 497): `null` when every claim is `null` (strong scam signal),
else `nudge` if any, else `needs_trace` if any, else `not_judged` when every claim is,
else `no_nudge`. (JS `every` of an empty list is true: `[]` gives `null`.) -/
def combineClaims (fvs : List (Option Verdict)) : Option Verdict :=
  if fvs.all (· == none) then none
  else if fvs.contains (some .nudge) then some .nudge
  else if fvs.contains (some .needsTrace) then some .needsTrace
  else if fvs.all (· == some .notJudged) then some .notJudged
  else some .noNudge

/-- `lvl` of JS 502: `stakes.level ?? -1`. -/
def lvlKey : Option Nat → Int
  | none => -1
  | some n => n

/-- JS `cand.reduce((b, x) => (lvl(x) > lvl(b) ? x : b))[1]`: the first claim of highest
level. -/
def firstMax : List (Nat × Int) → Nat
  | [] => 0
  | x :: rest => (rest.foldl (fun b y => if y.2 > b.2 then y else b) x).1

/-- `decidingClaim` (JS 501) over (fact verdict, level) per claim: among the claims
whose fact verdict is the post's (every claim when the post's is `null`), the first of
highest level; when none qualifies, the first of highest level of all. -/
def decidingIdx (xs : List (Option Verdict × Option Nat)) (post : Option Verdict) : Nat :=
  let idx := (List.range xs.length).zip xs
  let pool := idx.filter fun p => post == none || p.2.1 == post
  let cand := if pool.isEmpty then idx else pool
  firstMax (cand.map fun p => (p.1, lvlKey p.2.2))

/-- The indices whose value satisfies `p`, in order (JS 534: `nudge`, `trace`). -/
def indicesWhere {α : Type} (p : α → Bool) (xs : List α) : List Nat :=
  ((List.range xs.length).zip xs).filterMap fun q => if p q.2 then some q.1 else none

/-- What `decideClaims` returns (the fields the comparison reads). -/
structure PostDecision where
  /-- `verdict` (JS 532; `none` = JS `null`, only for an empty claim list) -/
  verdict : Option Verdict
  /-- `fact_verdict` = `combineClaims` of the claims -/
  factVerdict : Option Verdict
  /-- `multi.deciding_claim` (0-based) -/
  k : Nat
  /-- `multi.nudge_claims` -/
  nudgeClaims : List Nat
  /-- `multi.trace_claims` -/
  traceClaims : List Nat
  /-- the deciding claim's decision with `verdict`, `fact_verdict`, `nudge_scope`,
  `trace_scope` replaced (JS 548); `none` for an empty claim list -/
  record : Option Decision
  deriving Repr

/-- `combineClaimDecisions` (JS 531) + the record of `decideClaims` (JS 548) over the
per-claim decisions. -/
def mergePost (ds : List Decision) : PostDecision :=
  let fvs := ds.map (·.factVerdict)
  let postFact := combineClaims fvs
  let scam := (ds.head?.map (·.scamVerdict)).getD .none   -- JS 546: `ds[0].scam_verdict`
  -- JS 532: `scamVerdict === 'scam_alert' ? 'scam_warning' : combineChannels(…)` (the
  -- first case is already the first case of `combineChannels`)
  let verdict := combineChannelsV325 postFact scam
  let k := decidingIdx (ds.map fun d => (d.factVerdict, d.level)) postFact
  let record := ds[k]?.map fun d =>
    { d with verdict := verdict.getD d.verdict, factVerdict := postFact,
             nudgeScope := if postFact == some .nudge then d.nudgeScope else none,
             traceScope := if postFact == some .needsTrace then d.traceScope else none }
  { verdict, factVerdict := postFact, k,
    nudgeClaims := indicesWhere (· == some .nudge) fvs,
    traceClaims := indicesWhere (· == some .needsTrace) fvs,
    record }

/-- **The decision of a post with several main claims** (no trace results): `decide({ F1,
F5, claims }, { law: 'v3.33' })`. -/
def decidePost (f1 : F1) (f5 : F5) (cs : List Claim) : PostDecision :=
  mergePost (cs.map fun c => decideClaim (c.facts f1 f5))

end LawLean
