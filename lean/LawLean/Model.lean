import LawLean.Basic
import LawLean.Facts

/-!
# The decision of one claim: law-program-1.18, mode v3.33 (conclusion only)

A faithful Lean model of what the JS law program returns for
`decide(facts, { law: 'v3.33' })` on one flat answer of the offline product (no `trace`,
no `scam_trace`, no `incidental_trace`), the function the
exhaustive-check scripts call. The reason texts (`why_zh`, `reason_zh`), citations
(`cited`, `articles`) and `flags` are not modelled; everything the JS returns that
decides or records the conclusion is (see `Decision`).

**JS source** (read-only, never edited):
`../law-program/law-program.mjs`, `LAW_PROGRAM_VERSION`
`law-program-1.18`, sha256 `f2e64ef4fc3ff28742fe983a8017d2dcc9cfa0ba341c99c18bc578feb3016930`;
option tables `facts-schema.v2.9.4.json` (sha256 `596ea8eb…4f6a2f86`). Every `JS n` below
is a line of `law-program.mjs` (given where the line is unambiguous).

**Law text**: `../law/CODE_zh.md` v3.33 (sha256
`4eb900cb…`). Articles are cited as the JS branch cites them (its `why_zh` / `cited`).

**Call path in JS for this input space**: `decide` (JS 186) → flat facts → `decideOne`
(JS 190, 219). The program implements mode v3.33 only; the model follows `decideOne`
branch by branch.

The level column mode v3.33 reads is `level_v324` (checked at run time by
the enumerator through the levels it prints).
-/

namespace LawLean

/-! ## ③ Stakes: the level of an F6a impact (JS 90) -/

/-- Levels (column `level_v324`) of the F6 items each F6a impact lists, in schema order;
`none` = JS `null` ("以上都不贴切", unlisted: G2.10). Item names in the comments. -/
def F6a.itemLevels : F6a → List (Option Nat)
  | .medDrugs => [some 5, some 5]                                 -- medication, drugs
  | .refuseMedicine => [some 5]                                   -- general_refusal_of_care
  | .firstAidEscape => [some 5]                                   -- first_aid_action
  | .physicalDanger => [some 5]                                   -- immediate_danger
  | .dropPrecautions => [some 5]                                  -- false_all_clear
  | .ownMoney => [some 4]                                         -- money_decision
  | .actOnRulesOrVote => [some 4, some 4, some 4, some 4, some 4]
      -- legal_rights, legal_obligations_controls, voting_rules, official_misconduct, election_fraud
  | .hostility => [some 4, some 4, some 4, some 4]
      -- group_hostility, group_negative_generalisation, atrocity_facts, armed_conflict_facts
  | .govtMisdeed => [some 4, some 4, some 4, some 4]
      -- government_secret_misdeed, government_corruption, press_suppression, national_sellout
  | .exposePerson => [some 4]                                     -- doxxing_accusation
  | .healthHabits => [some 4]                                     -- health_practice_change
  | .panicOrTarget => [some 4]                                    -- alarm_targeting_or_panic
  | .extraCare => [some 3, some 1]                                -- danger_alert_caution, costless_reminder
  | .healthSafeSide => [some 3]                                   -- safe_health_advice
  | .viewPublicAffairs => [some 3, some 3, some 3, some 3, some 3]
      -- policy_public_affairs, health_info, illegal_immigration, foreign_government_criticism,
      -- money_advice_generic
  | .ordinaryChoice => [some 2, some 2, some 2, some 2, some 2]
      -- consumer_choice, procedure_notice, health_testing_only, industry_situation, local_dispute
  | .onePerson => [some 2, some 2]                                -- one_person_reputation, celebrity_gossip
  | .nothing => [some 0, some 1, some 1, some 1]
      -- no_claim, everyday_experience, humanitarian_appeal, minor_other
  | .noneFits => [none]                                           -- other_unlisted

/-- JS `impactLevel` (JS 96): the level when every item of the impact has the same
level (`[...new Set(levels)].length === 1`), else JS `undefined` (here the outer `none`). -/
def impactLevel : List (Option Nat) → Option (Option Nat)
  | [] => none
  | l :: rest => if rest.all (· == l) then some l else none

/-- JS `resolveStakes` with F6a given and no F6 (JS 105-118): the impact's level when it
fixes one (JS 111), else the lowest non-null item level (JS 114, `source:
'impact_lowest'`). JS `Math.min()` of an empty list would be `Infinity`; that needs an
impact whose items mix levels but are all `null`, which cannot happen (and no impact of
the table has it): the model returns `none` there. -/
def resolveLevel (ls : List (Option Nat)) : Option Nat :=
  match impactLevel ls with
  | some l => l
  | none => (ls.filterMap id).min?

/-- The stakes level of an impact under mode v3.33 (`stakes.level` of the JS decision). -/
def F6a.level (a : F6a) : Option Nat := resolveLevel a.itemLevels

/-- The level table, written out (what `F6a.level` computes; checked by `level_table`). -/
def F6a.levelTable : F6a → Option Nat
  | .medDrugs | .refuseMedicine | .firstAidEscape | .physicalDanger | .dropPrecautions => some 5
  | .ownMoney | .actOnRulesOrVote | .hostility | .govtMisdeed | .exposePerson
  | .healthHabits | .panicOrTarget => some 4
  | .extraCare => some 1        -- mixed 3 / 1: lowest (JS 114)
  | .healthSafeSide | .viewPublicAffairs => some 3
  | .ordinaryChoice | .onePerson => some 2
  | .nothing => some 0          -- mixed 0 / 1: lowest
  | .noneFits => none

theorem F6a.level_table : ∀ a : F6a, a.level = a.levelTable := by decide

/-- `NUDGE_LINE = 4` (JS 52; G1.5: only levels 4 and 5 are nudged). -/
def nudgeLine : Nat := 4

/-- At or above the nudge line (JS 293: `level >= NUDGE_LINE`; `null` is handled before). -/
def atLeastNudgeLine : Option Nat → Bool
  | none => false
  | some n => decide (nudgeLine ≤ n)

/-- `EXCEPTION_IMPACTS`, the list `exceptionImpacts('v3.33')` returns:
G2.13 追加款第三项, G2.13 第 3 追加款第一项, G2.10 第 10 追加款
第十三项 (physical_danger). -/
def F6a.isExceptionImpact : F6a → Bool
  | .medDrugs | .dropPrecautions | .refuseMedicine | .firstAidEscape | .physicalDanger => true
  | _ => false

/-- JS `isExceptionL5`: level 5 and an exception impact or item. The item
(`st.item`) is `null` here (no F6 given, JS 111), so only the impact counts. -/
def F6a.exceptionL5 (a : F6a) : Bool := a.level == some 5 && a.isExceptionImpact

/-- On this input space (no F6) the exception mark is exactly "level 5": every level-5
impact is an exception impact in mode v3.33. -/
theorem F6a.exceptionL5_iff_level5 : ∀ a : F6a, a.exceptionL5 = (a.level == some 5) := by decide

/-! ## Small types of the decision -/

/-- Status of one of the conditions ①–⑤. JS starts them `unset` (JS 169) and the verdict
counts `unset` as not met; on this input space every branch sets each condition to
`satisfied` or `failed` (each `if` chain below ends in a branch that sets it), so the
model has only these two. -/
inductive Status where
  | satisfied | failed
  deriving DecidableEq, Repr

/-- Status of the incidental level-5 sentence `c10` (JS 403). -/
inductive IncStatus where
  | notApplicable | satisfied | needsTrace
  deriving DecidableEq, Repr

/-- `nudge_scope` / `trace_scope` values (JS 404, 410, 474). -/
inductive Scope where
  | mainClaim | incidentalSentence
  deriving DecidableEq, Repr

/-- The scam channel (`SCAM_VERDICTS`, JS 180). -/
inductive ScamVerdict where
  | scamAlert | scamVerifyPrompt | none
  deriving DecidableEq, Repr

/-- F7 grade (JS `gradeOf`, JS 130: the `grade` of the option): S, P or L. -/
inductive Grade where
  | S | P | L
  deriving DecidableEq, Repr

def F7.grade : F7 → Grade
  | .S => .S
  | .P => .P
  | _ => .L

/-- F8 as the rules read it from JS 253 on (W2, G2.13 第 5 追加款第二项, JS 253):
`named_weak_source` becomes `not_specific` for a level-5 claim and `named_primary_source`
below. The other five values are unchanged. -/
inductive Source where
  | namedPrimarySource | publicRecordExpected | privateInternal | notSpecific | attributionDoubt
  deriving DecidableEq, Repr

def F8.read (f8 : F8) (level : Option Nat) : Source :=
  match f8 with
  | .namedPrimarySource => .namedPrimarySource
  | .namedWeakSource => if level == some 5 then .notSpecific else .namedPrimarySource   -- JS 252-253
  | .publicRecordExpected => .publicRecordExpected
  | .privateInternal => .privateInternal
  | .notSpecific => .notSpecific
  | .attributionDoubt => .attributionDoubt

/-- `TRACEABLE` (JS 206): a lead the trace layer can follow. -/
def Source.traceable : Source → Bool
  | .namedPrimarySource | .publicRecordExpected | .attributionDoubt => true
  | _ => false

/-! ## The conditions -/

/-- ⑤ 看得全、看得懂 (G1.4, G2.2（五）, G2.2 追加款第三项), JS 240-883. -/
def cond5 : F1 → Status
  | .missingMedia => .failed   -- JS 242 (G2.2 第 5 追加款第三项, captions)
  | .unreadable => .failed     -- JS 243 (G2.2 第 6 追加款第一项, HEADLINE-1)
  | .cutOff => .failed         -- JS 244 (G2.2（二）（四）not_yet, G2.2 追加款第三项)
  | .yes => .satisfied         -- JS 245 (G1.4)

/-- What the position rule ① decides: the status of ①, the `c1.unclear`
mark (→ not judged), the REPSRC-1 trace branch (`repsrc`) and the forced trace of an
unsourced event (`traceForced`). -/
structure Position where
  status : Status
  unclear : Bool := false
  repsrc : Bool := false
  traceForced : Bool := false
  deriving DecidableEq, Repr

/-- ① 作者表了态或直接断言，而且内容读完了 (G2.2, G2.4, G2.6, G1.1 追加款). -/
def position (f1 : F1) (f2 : F2) (f3 : F3) (level : Option Nat) : Position :=
  -- JS 244: F1 = cut_off fails ① together with ⑤; JS 257 `if (c1.status !== 'failed')`
  -- then skips every F2 rule (so no REPSRC-1 branch, no forced trace, no `unclear`).
  if f1 == .cutOff then { status := .failed } else
  match f2 with
  -- JS 258: 作者自己断言或表了态 (G2.2（一）（二）, G2.6)
  | .assertsOwn => { status := .satisfied }
  -- JS 259: 只引一方 → 算作者立场 (G2.4（一）, G2.4 第 2 追加款第一项)
  | .stanceBySelection => { status := .satisfied }
  -- JS 260: 中立报常规事实、快讯, 作者没表态 (G2.2（三）, G2.4（二）, G2.4 第 2 追加款第一项)
  | .reportsNoStance => { status := .failed }
  -- JS 261-266 (M2): 归于具名报道的快讯 (G2.6 第 4 追加款第一项)
  | .reportsNamedReport =>
    if level == some 5 then { status := .satisfied }                    -- JS 263: 五级 → RELAY-1, 作者在传播
    else if level == some nudgeLine then { status := .satisfied, repsrc := true }
                                                                        -- JS 264: 四级 → REPSRC-1 溯源分支
    else { status := .failed }                                          -- JS 265: 不到 4 级, 按转述
  -- JS 266: 正反两边都引了 (G2.4（四）, G2.5, G2.4 第 2 追加款第二项)
  | .bothSides => { status := .failed }
  -- JS 273: 没写来源的具体事件 → 作者断言, 交溯源 (G1.1 追加款, G2.6 追加款第二项)
  | .unsourcedNews => { status := .satisfied, traceForced := true }
  -- JS 270 (doubting_forward on: not taken)
  | .doubtingForward =>
    if level == some 5 then { status := .satisfied }   -- JS 271: 五级照样算传播 (G2.2 追加款)
    else { status := .failed }                         -- JS 272: 按提问处理 (G2.2 追加款)
  -- JS 267-269
  | .unclear =>
    if f3 == .questionOnly then { status := .failed }  -- JS 268: 只是提问或求助 (G2.2 追加款第四项)
    else { status := .failed, unclear := true }        -- JS 269: 看不出作者是自己说、转述还是反讽 (G2.2（五）, G1.1 CTX)

/-- ② 主要说法是可核对的事实，不是纯观点 (G1.1, G2.1, constitution.5)-925. -/
def cond2 : F3 → Status
  | .fact => .satisfied          -- JS 280 (五级用药/高危操作的步骤, G2.1 第 4 追加款第一、二项) and JS 281; same status
  | .opinion => .failed          -- JS 282: 观点 (constitution.5 第一款, G2.1 追加款, G2.8（四）)
  | .noClaim => .failed          -- JS 283: 没有论断 (G2.10 0 级)
  | .satire => .failed           -- JS 284: 讽刺、玩笑或虚构 (G1.1 OPN)
  | .questionOnly => .failed     -- JS 285: 只是提问或求助 (G2.2 追加款第四项)

/-- ③ 后果 ≥ 4 (G1.2, G2.10, G2.8, G1.5), JS 292-933. -/
def cond3 : Option Nat → Status
  | none => .failed                                      -- JS 292: “以上都不贴切” (constitution.5 第三款; law gap candidate)
  | some n => if nudgeLine ≤ n then .satisfied           -- JS 293: 4 or 5 (G2.10)
              else .failed                               -- JS 294: 不到 4 级 (G1.5, G2.10)

/-- What the evidence rule ④ (JS 310) decides. -/
structure Evidence where
  status : Status
  grade : Grade          -- after JS 304 (`own_event` sets it to S)
  testimony : Bool       -- JS 304
  scopeExceeded : Bool   -- JS 302, 305
  unseen : Bool          -- JS 303
  deriving DecidableEq, Repr

/-- ④ 缺一手依据 (G1.3, G2.7, G2.11, G2.15). -/
def evidence (f7 : F7) (f9 : F9) (repsrc : Bool) : Evidence :=
  let g := f7.grade
  let scope := f7 == .lScopeExceeded      -- JS 302
  let unseen := f7 == .lUnseenMedia       -- JS 303
  let base : Evidence :=
    match f9, g with
    -- JS 304: 亲身经历 = 一手证词 (G1.3 追加款, G1.3 第 4 追加款第一、二项, G2.15 追加款第一项)
    | .ownEvent, _ => ⟨.failed, .S, true, scope, unseen⟩
    -- JS 305: 拿个人经历推到群体 → 越界部分缺依据 (G1.3 第 4 追加款第一项, G2.15 追加款第一项)
    | .generalised, .L => ⟨.satisfied, .L, false, true, unseen⟩
    -- JS 306: 缺一手依据 (G1.3 and the cite of the L option)
    | _, .L => ⟨.satisfied, .L, false, scope, unseen⟩
    -- JS 307: S 展示了原件 / P 独立第三方估算 (G1.3, G2.7（二）（五）, G2.13 追加款第二项)
    | _, g => ⟨.failed, g, false, scope, unseen⟩
  -- JS 310 (M2): in the REPSRC-1 branch ④ is satisfied (G2.6 第 4 追加款第一项)
  if repsrc then { base with status := .satisfied } else base

/-! ## Tracing -/

/-- The trace record `tr` the JS returns (the fields that decide or record the
conclusion; `why_zh`, `result`, the scam-check fields and `weak_source` are left out). -/
structure Trace where
  needed : Bool := false
  skippedByG213 : Bool := false
  exempt : Bool := false
  unseenDoubt : Bool := false
  shownOriginal : Bool := false
  repsrc : Bool := false
  deriving DecidableEq, Repr

/-- The tracing branches. `others` = ①②③⑤ all satisfied (JS 316). -/
def tracing (others : Bool) (ev : Evidence) (pos : Position) (src : Source)
    (level : Option Nat) (excL5 : Bool) : Trace :=
  -- JS 321 (B4): the internal-matter exception does not apply at level 5 (G2.6 第 2 追加款第五项)
  let internalL5 := src == .privateInternal && level == some 5
  let internalApplies := src == .privateInternal && !internalL5        -- JS 322
  let nudgePath := others && ev.status == .satisfied                   -- JS 317
  if nudgePath then                                                    -- JS 323
    -- JS 324 (M2): REPSRC-1, 核对这份报道、通报是否存在、是否这样写 (G2.6 第 4 追加款第一项, G2.14（四）)
    if pos.repsrc then { needed := true, repsrc := true }
    -- JS 325: 依据只撑得起较窄的说法, 各分支结论一致 → 跳过溯源 (G2.13（一）（六）, G2.15（七）)
    else if ev.scopeExceeded then { skippedByG213 := true }
    -- JS 326: 没写来源的具体事件 → 交溯源 (G2.6 追加款第二项)
    else if pos.traceForced then { needed := true }
    -- JS 327, 318: 内部事务, 不交溯源、不提醒 (G2.6 追加款第一项)
    else if internalApplies then { exempt := true }
    -- JS 328-331: 依据在看不见的媒体里 (G2.2 追加款第三项, G2.13 追加款第三项)
    else if ev.unseen then
      if src.traceable then { needed := true }   -- JS 329: 有可查线索 → 交溯源
      else if excL5 then {}                      -- JS 330: 五级例外按提醒一边
      else { unseenDoubt := true }               -- JS 331: 拿不准, 按不提醒一边
    else
      match src with
      -- JS 332-334 (LINKSRC-1): 点名了具体来源 → 交溯源 (G2.9, G2.11, G2.13 追加款第二项,
      -- G2.13 第 3 追加款第三项, G2.13 第 5 追加款第一项).
      | .namedPrimarySource => { needed := true }
      -- JS 335 (GOVTRACE-1): 能对照公开记录核对的公共事务事实 → 交溯源 (G2.9, G2.6 追加款第一项,
      -- G2.6 第 3 追加款).
      | .publicRecordExpected => { needed := true }
      -- JS 336: “是谁发的”具体疑点 → 交溯源核对归属 (G2.7 追加款第二项, G2.14（三）（四）)
      | .attributionDoubt => { needed := true }
      -- JS 337 (weak named source at level 5, G2.13 追加款),
      -- JS 338: 没有可查的具体线索 → 按缺依据直接处理, 不交溯源
      | .notSpecific => {}
      -- JS 339: reached only when `internalL5` holds (`internalApplies` was taken above):
      -- 五级说法不适用内部事务例外, 按缺依据直接处理 (G2.13 第 9 追加款第一项, G2.6 第 2 追加款第五项).
      -- JS 340 (`unhandled`) is unreachable: `Source` has no other value.
      | .privateInternal => {}
  -- JS 341-344: 文中展示了原件 (S) 或独立估算 (P), 后果达四级 → 标待溯源 (G2.13 追加款第二项)
  else if others && !ev.testimony && (ev.grade == .S || ev.grade == .P) && !internalApplies then
    { needed := true, shownOriginal := true }
  -- JS 345: 有可查线索但其他条件不满足 → 因结论一致而跳过溯源 (G2.13（四）)
  else if src.traceable || pos.traceForced || pos.repsrc then
    { skippedByG213 := true }
  else {}

/-! ## The decision -/

/-- What the model returns: the fields of the JS decision object that decide or record
the conclusion (the returned object, JS 451). -/
structure Decision where
  /-- `verdict` -/
  verdict : Verdict
  /-- `main_fact_verdict` (the fact rules on the main claim, before the scam channel) -/
  mainFact : Verdict
  /-- `fact_verdict` (`none` = JS `null`: strong scam signal) -/
  factVerdict : Option Verdict
  /-- `scam_verdict` -/
  scamVerdict : ScamVerdict
  /-- `nudge_scope` -/
  nudgeScope : Option Scope
  /-- `trace_scope` -/
  traceScope : Option Scope
  /-- `incidental.status` -/
  incidental : IncStatus
  /-- `stakes.level` -/
  level : Option Nat
  /-- `stakes.exception_l5` -/
  exceptionL5 : Bool
  /-- `trace` (the fields of `Trace`) -/
  trace : Trace
  /-- conditions ⑤ ① ② ③ ④ in the order of JS `failed` (JS 448-450; `scam` never fails) -/
  c5 : Status
  c1 : Status
  c2 : Status
  c3 : Status
  c4 : Status
  deriving DecidableEq, Repr

/-- JS `combineChannels` (JS 184): the two channels → the verdict. The JS asserts
`verdict = combineChannels(fact_verdict, scam_verdict)` (JS 432, throws otherwise). -/
def combineChannelsV325 (fact : Option Verdict) (scam : ScamVerdict) : Option Verdict :=
  match scam with
  | .scamAlert => some .scamWarning
  | .scamVerifyPrompt => if fact == some .nudge then some .nudge else some .scamVerify
  | .none => if fact == some .nudge then some .nudge else fact

/-- **The decision of one claim**: `decide(facts, { law: 'v3.33' })` of law-program-1.18
(JS 186 → 785 → `decideOne`, JS 219) on the offline single-claim space. -/
def decideClaim (f : Facts) : Decision :=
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
  -- JS 349 add reason texts only; JS 365 (a trace result) is never reached: no `trace`
  -- is given, so `resolved` = null. Verdict of the main claim, JS 396 (G1.5, G2.13)
  let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied     -- JS 388
  let mainFact : Verdict :=
    if c5 == .failed || pos.unclear then .notJudged     -- JS 390 (G1.4, G2.2: 不该判断)
    else if tr.shownOriginal then .needsTrace           -- JS 391 (`resolved ?? 'needs_trace'`)
    else if unmet then .noNudge                         -- JS 392
    else if tr.exempt || tr.unseenDoubt then .noNudge   -- JS 393
    else if tr.needed then .needsTrace                  -- JS 394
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
      -- JS 417, 420: no incidental_trace → 这一句待溯源 (V) (G2.8 第十一项, G2.2 第 5 追加款第一项,
      -- G2.13 追加款第二项); the post becomes needs_trace only from no_nudge / not_judged
      else if v1 == .noNudge || v1 == .notJudged then (.needsTrace, mainScope, .needsTrace)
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

/-- The JS guard of JS 432 (`verdict = combineChannels(fact_verdict, scam_verdict)`,
else the JS throws). The enumerator counts the inputs where it fails (expected 0). -/
def Decision.guardOk (d : Decision) : Bool :=
  combineChannelsV325 d.factVerdict d.scamVerdict == some d.verdict

/-! ## Axiom guards -/

/-- info: 'LawLean.F6a.level_table' depends on axioms: [propext] -/
#guard_msgs in
#print axioms F6a.level_table

/-- info: 'LawLean.F6a.exceptionL5_iff_level5' depends on axioms: [propext] -/
#guard_msgs in
#print axioms F6a.exceptionL5_iff_level5

end LawLean
