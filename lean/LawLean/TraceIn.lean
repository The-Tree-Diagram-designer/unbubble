import LawLean.Model
import LawLean.Post

/-!
# The decision of one claim with trace results (JS 365, 420)

`decide(facts, { law: 'v3.33', trace, incidental_trace })` of law-program-1.18 on one flat
answer: `decideClaim` (`LawLean/Model.lean`) plus the two trace-result inputs
(G2.14 and its addenda, REPSRC-1 = G2.6 第 4 追加款第一项):

- `trace` (one of `TRACE_RESULTS`): read only when the claim is sent to trace
  (`tr.needed`, JS 365). All three JS branches (REPSRC-1 JS 366-370, shown original
  JS 371-374, the rest JS 375-382 with B5) map supported / unverified →
  `no_nudge`, not_supported / expected_record_missing → `nudge`, partly_supported /
  conflict_unresolved → still `needs_trace`; they differ in which conditions they re-set.
- `incidental_trace`: read only for F10 = `yes_relayed_named` with F1 = yes and no strong
  scam signal (JS 416): not_supported / expected_record_missing → the sentence is nudged,
  supported / unverified → not, the other two → still to trace.
- `scam_trace` is only recorded (JS 237, 359-360) and changes no compared
  field, so it is not an input here.

The code below is `decideClaim` with exactly those changes (marked with the JS lines);
`decideClaimT_none` proves by `rfl` that without trace results it *is* `decideClaim`.
-/

namespace LawLean

/-- `TRACE_RESULTS` (facts-schema.v2.9.4 `trace_result.values`), in that order. -/
inductive TraceResult where
  | supported | partlySupported | notSupported | expectedRecordMissing | unverified
  | conflictUnresolved
  deriving DecidableEq, Repr

instance : Enum TraceResult where
  all := [.supported, .partlySupported, .notSupported, .expectedRecordMissing, .unverified,
          .conflictUnresolved]
  complete := by intro a; cases a <;> decide
  nodup := by decide

/-- `resolved` of (the three maps coincide): `none` = JS
`null` (still `needs_trace`). -/
def TraceResult.resolve : TraceResult → Option Verdict
  | .supported | .unverified => some .noNudge
  | .notSupported | .expectedRecordMissing => some .nudge
  | .partlySupported | .conflictUnresolved => none

/-- `r` of JS 416: `some true` = 'nudge', `some false` = 'no', `none` = still to trace. -/
def TraceResult.resolveIncidental : TraceResult → Option Bool
  | .supported | .unverified => some false
  | .notSupported | .expectedRecordMissing => some true
  | .partlySupported | .conflictUnresolved => none

/-- **The decision of one claim with trace results** (`trace`, `incidental_trace`). -/
def decideClaimT (f : Facts) (t it : Option TraceResult) : Decision :=
  -- ③ the stakes are computed before ① (JS 248); the exception mark (JS 290)
  let level := f.f6a.level
  let excL5 := f.f6a.exceptionL5
  -- F8 as read from JS 253 on (W2)
  let src := f.f8.read level
  -- the five conditions
  let c5 := cond5 f.f1                                   -- JS 240-246
  let pos := position f.f1 f.f2 f.f3 level              --
  let c2 := cond2 f.f3                                   -- JS 286
  let c3 := cond3 level                                  -- JS 292-294
  let ev := evidence f.f7 f.f9 pos.repsrc               -- JS 310
  let c1 := pos.status
  let c4 := ev.status
  -- JS 316: ①②③⑤ satisfied
  let others := c1 == .satisfied && c2 == .satisfied && c3 == .satisfied && c5 == .satisfied
  let tr := tracing others ev pos src level excL5       --
  -- JS 365: the trace result (only when the claim is sent to trace, `tr.needed`)
  let resolved : Option Verdict :=
    match t with
    | none => none
    | some r => if tr.needed then r.resolve else none
  -- the conditions the trace result re-decides (JS 369-370, 374, 380)
  let (c1, c4) : Status × Status :=
    match resolved with
    | none => (c1, c4)
    | some v =>
      if tr.repsrc then                                 -- JS 370 (REPSRC-1, G2.6 第 4 追加款第一项)
        if v == .noNudge then (.failed, c4)             -- JS 369: 仍按转述, 作者没表态
        else if v == .nudge then (.satisfied, .satisfied) -- JS 370: 按作者自己的断言, 依据记 L
        else (c1, c4)
      else if tr.shownOriginal then                     -- JS 371-374 (G2.14 追加款第二项)
        if v == .nudge then (c1, .satisfied) else (c1, c4)
      else                                              -- JS 375-380 (B5, G2.14 第 2 追加款)
        if v == .noNudge then (c1, .failed) else (c1, c4)
  -- Verdict of the main claim, JS 396 (G1.5, G2.13)
  let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied     -- JS 388
  let mainFact : Verdict :=
    if c5 == .failed || pos.unclear then .notJudged     -- JS 390 (G1.4, G2.2: 不该判断)
    else if tr.shownOriginal then resolved.getD .needsTrace  -- JS 391 (`resolved ?? 'needs_trace'`)
    else if unmet then .noNudge                         -- JS 392
    else if tr.exempt || tr.unseenDoubt then .noNudge   -- JS 393
    else if tr.needed then resolved.getD .needsTrace    -- JS 394
    else .nudge                                         -- JS 395: 五条同时满足
  -- the scam channel, JS 397-398 (G2.12; V1: no scam check is pending)
  let v1 : Verdict :=
    match f.f5 with
    | .strong => .scamWarning                                      -- JS 397 (G2.12)
    | .check => if mainFact == .nudge then .nudge else .scamVerify -- JS 398 (G2.12 第 4 追加款第二项)
    | .none => mainFact
  -- the incidental level-5 sentence, JS 423 (constitution.5 第四款, G2.8 第十一项,
  -- G2.2 追加款第五项, G1.5 追加款)
  let mainScope : Option Scope := if v1 == .nudge then some .mainClaim else none   -- JS 404
  let (verdict, nudgeScope, inc) : Verdict × Option Scope × IncStatus :=
    match f.f10 with
    | none => (v1, mainScope, .notApplicable)                      -- JS 405: 未问
    | some .yesUnsupported =>                                      -- JS 406-410
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)   -- JS 407 (G2.12 追加款第一项)
      else if f.f1 != .yes then (v1, mainScope, .notApplicable)    -- JS 408 (G1.5 追加款, G2.2 追加款第五项)
      else if v1 == .nudge then (v1, mainScope, .satisfied)        -- JS 409: 主要说法已提醒, 一并提示
      else (.nudge, some .incidentalSentence, .satisfied)          -- JS 410: 只对这一句提醒 (G2.8 第十一项, G2.8 追加款)
    | some .yesRelayedNamed =>                                     -- JS 411 (M3; RELAY-1)
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)   -- JS 413
      else if f.f1 != .yes then (v1, mainScope, .notApplicable)    -- JS 414
      else
        match it.bind TraceResult.resolveIncidental with           -- JS 416
        -- JS 417-418: 原件不支持或该有记录却查不到 → 只对这一句提醒 (or 一并提示)
        | some true => if v1 == .nudge then (v1, mainScope, .satisfied)
                       else (.nudge, some .incidentalSentence, .satisfied)
        -- JS 419: 原件支持 / 一般未查到 → 这一句不提醒 (status stays not_applicable)
        | some false => (v1, mainScope, .notApplicable)
        -- JS 420: 仍待溯源 (V); the post becomes needs_trace only from no_nudge / not_judged
        | none =>
          if v1 == .noNudge || v1 == .notJudged then (.needsTrace, mainScope, .needsTrace)
          else (v1, mainScope, .needsTrace)
    -- JS 422 (转述并辟谣或中立转述通知, 不提醒) and JS 423 (none, yes_supported, yes_opinion)
    | some .yesReported | some .none | some .yesSupported | some .yesOpinion =>
      (v1, mainScope, .notApplicable)
  -- the two channels, JS 431
  let factVerdict : Option Verdict :=                              -- JS 429
    if f.f5 == .strong then none
    else if mainFact == .nudge || inc == .satisfied then some .nudge
    else if inc == .needsTrace && mainFact != .needsTrace then some .needsTrace
    else some mainFact
  let incTraceOnly := inc == .needsTrace && factVerdict == some .needsTrace &&
                      mainFact != .needsTrace                      -- JS 430
  let scamVerdict : ScamVerdict :=                                 -- JS 431
    match f.f5 with
    | .strong => .scamAlert
    | .check => .scamVerifyPrompt
    | .none => .none
  -- JS 434: a strong scam signal takes the warning whatever a trace finds → no trace (G2.13（一）（四）)
  let tr' : Trace :=
    if f.f5 == .strong && tr.needed then { tr with needed := false, skippedByG213 := true } else tr
  let traceScope : Option Scope :=                                 -- JS 474
    if incTraceOnly then some .incidentalSentence
    else if factVerdict == some .needsTrace then some .mainClaim
    else none
  { verdict, mainFact, factVerdict, scamVerdict, nudgeScope, traceScope, incidental := inc,
    level, exceptionL5 := excL5, trace := tr', c5, c1, c2, c3, c4 }


/-- Without trace results the extended decision is `decideClaim` (kernel `rfl`). -/
theorem decideClaimT_none (f : Facts) : decideClaimT f none none = decideClaim f := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  cases f10 with
  | none => rfl
  | some x => cases x <;> rfl

/-- A post of several claims, each with its own `trace` and `incidental_trace`
(`perClaim`, JS 524; `decideClaims`, JS 544). -/
def decidePostT (f1 : F1) (f5 : F5) (cs : List (Claim × Option TraceResult × Option TraceResult)) :
    PostDecision :=
  mergePost (cs.map fun x => decideClaimT (x.1.facts f1 f5) x.2.1 x.2.2)

/-- info: 'LawLean.decideClaimT_none' depends on axioms: [propext] -/
#guard_msgs in
#print axioms decideClaimT_none

end LawLean
