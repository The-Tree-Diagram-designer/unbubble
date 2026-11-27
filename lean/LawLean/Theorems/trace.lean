import LawLean.TraceIn
import LawLean.Theorems.total
import LawLean.Theorems.stakes

/-!
# Trace results (G2.14, REPSRC-1): what a trace result can and cannot change

About `decideClaimT` (`LawLean/TraceIn.lean`: `decide(facts, { law: 'v3.33', trace,
incidental_trace })`, JS 365-384 and 415-420), over every single-claim input and every
pair of trace results (12,640,320 · 7 · 7):

1. **溯源结果只处理“待溯源”的主要说法，按 G2.14 定结论** — `mainFact_trace`: the main claim's
   verdict with a trace result is the offline one, except that an offline `needs_trace`
   becomes `no_nudge` (supported, unverified), `nudge` (not_supported,
   expected_record_missing) or stays `needs_trace` (partly_supported, conflict_unresolved).
2. **事实通道只有“待溯源”会被溯源结果改变** — `factVerdict_trace_only_resolves`.
3. **溯源结果不撤提醒** — `trace_keeps_nudge`; **只有“原件不支持 / 该有记录却查不到”能带来新的
   提醒** — `support_never_creates_nudge`.
4. **后果升级不撤提醒：有溯源结果时只差一个角落** — `main_nudge_monotone_in_stakes_trace`,
   `nudge_monotone_in_stakes_trace`: a higher consequence keeps a nudge, except level 4 → 5
   with F1 = yes, F2 = `reports_named_report`, F3 = fact, F9 = `own_event` and a trace
   result not_supported / expected_record_missing. `trace_corner_iff` characterises the
   post's drop `nudge` → not nudge exactly (with no incidental trace: 11 · 6 · 2 · 6 = 792
   combinations of the other facts per trace result and pair of impacts, the number found
   by the JS scan recorded in `LAW_KNOWN_ISSUES_zh.md`), and `trace_corner_example` is the
   concrete counterexample.

Proof method: bridge lemmas by `rfl` (the kernel unfolds `decideClaimT` / `decideClaim`),
an invariant of `tracing` by structural case analysis, then kernel `decide` on small
spaces (the main-claim chain over statuses × trace flags × trace result; the tail over
F1 × F5 × Option F10 × incidental result × main verdict).
-/

namespace LawLean
namespace TraceThm

open Total Stakes

/-! ## The main-claim chain, with and without a trace result -/

/-- JS 395 over the conditions and the trace flags (offline: `resolved` = null). -/
def m0 (c1 c2 c3 c4 c5 : Status) (unclear : Bool) (tr : Trace) : Verdict :=
  let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied
  if c5 == .failed || unclear then .notJudged
  else if tr.shownOriginal then .needsTrace
  else if unmet then .noNudge
  else if tr.exempt || tr.unseenDoubt then .noNudge
  else if tr.needed then .needsTrace
  else .nudge

/-- JS 365-395 with a trace result (copied from `decideClaimT`). -/
def mT (c1 c2 c3 c4 c5 : Status) (unclear : Bool) (tr : Trace) (t : Option TraceResult) :
    Verdict :=
  let resolved : Option Verdict :=
    match t with
    | none => none
    | some r => if tr.needed then r.resolve else none
  let (c1, c4) : Status × Status :=
    match resolved with
    | none => (c1, c4)
    | some v =>
      if tr.repsrc then
        if v == .noNudge then (.failed, c4)
        else if v == .nudge then (.satisfied, .satisfied)
        else (c1, c4)
      else if tr.shownOriginal then
        if v == .nudge then (c1, .satisfied) else (c1, c4)
      else
        if v == .noNudge then (c1, .failed) else (c1, c4)
  let unmet := c1 != .satisfied || c2 != .satisfied || c3 != .satisfied ||
               c4 != .satisfied || c5 != .satisfied
  if c5 == .failed || unclear then .notJudged
  else if tr.shownOriginal then resolved.getD .needsTrace
  else if unmet then .noNudge
  else if tr.exempt || tr.unseenDoubt then .noNudge
  else if tr.needed then resolved.getD .needsTrace
  else .nudge

/-- The G2.14 resolution of an offline main-claim verdict by a trace result. -/
def resolveMain (m : Verdict) : Option TraceResult → Verdict
  | none => m
  | some r => if m == .needsTrace then r.resolve.getD .needsTrace else m

theorem mainFactT_eq (f : Facts) (t it : Option TraceResult) :
    (decideClaimT f t it).mainFact =
      (let level := f.f6a.level
       let excL5 := f.f6a.exceptionL5
       let src := f.f8.read level
       let c5 := cond5 f.f1
       let pos := position f.f1 f.f2 f.f3 level
       let c2 := cond2 f.f3
       let c3 := cond3 level
       let ev := evidence f.f7 f.f9 pos.repsrc
       let others := pos.status == .satisfied && c2 == .satisfied && c3 == .satisfied &&
                     c5 == .satisfied
       mT pos.status c2 c3 ev.status c5 pos.unclear (tracing others ev pos src level excL5) t) :=
  rfl

theorem mainFact0_eq (f : Facts) :
    (decideClaim f).mainFact =
      (let level := f.f6a.level
       let excL5 := f.f6a.exceptionL5
       let src := f.f8.read level
       let c5 := cond5 f.f1
       let pos := position f.f1 f.f2 f.f3 level
       let c2 := cond2 f.f3
       let c3 := cond3 level
       let ev := evidence f.f7 f.f9 pos.repsrc
       let others := pos.status == .satisfied && c2 == .satisfied && c3 == .satisfied &&
                     c5 == .satisfied
       m0 pos.status c2 c3 ev.status c5 pos.unclear (tracing others ev pos src level excL5)) :=
  rfl

instance trEnumStatus : Enum Status where
  all := [.satisfied, .failed]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance trEnumBool : Enum Bool where
  all := [false, true]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance trEnumGrade : Enum Grade where
  all := [.S, .P, .L]
  complete := by intro a; cases a <;> decide
  nodup := by decide

instance trEnumSource : Enum Source where
  all := [.namedPrimarySource, .publicRecordExpected, .privateInternal, .notSpecific,
          .attributionDoubt]
  complete := by intro a; cases a <;> decide
  nodup := by decide

/-- `tracing` reads the level only through “is it level 5” (JS 321). -/
theorem tracing_lvl (o : Bool) (ev : Evidence) (pos : Position) (src : Source)
    (lvl : Option Nat) (exc : Bool) :
    tracing o ev pos src lvl exc =
      tracing o ev pos src (if lvl == some 5 then some 5 else none) exc := by
  cases h : (lvl == some 5)
  · show tracing o ev pos src lvl exc = tracing o ev pos src none exc
    have e : (lvl == some 5) = (none == some 5) := h
    unfold tracing
    rw [e]
  · cases lvl with
    | none => cases h
    | some n =>
      have : n = 5 := Nat.eq_of_beq_eq_true h
      subst this
      rfl

/-- `tracing` reads only `repsrc` and `traceForced` of the position record (as
`EvidenceThm.tracing_pos`). -/
theorem tracing_pos (o : Bool) (ev : Evidence) (pos : Position) (src : Source)
    (lvl : Option Nat) (exc : Bool) :
    tracing o ev pos src lvl exc =
      tracing o ⟨ev.status, ev.grade, ev.testimony, ev.scopeExceeded, ev.unseen⟩
        ⟨.satisfied, false, pos.repsrc, pos.traceForced⟩ src lvl exc := by
  cases ev; cases pos; rfl

set_option synthInstance.maxSize 4096 in
set_option synthInstance.maxHeartbeats 400000 in
/-- The invariant over the small space (kernel `decide`, 2 · 2 · 3 · 2³ · 2² · 5 · 2 · 2). -/
theorem tracing_inv_small : ∀ (o : Bool) (st : Status) (g : Grade) (t sc un rp tf : Bool)
    (src : Source) (l5 exc : Bool),
    let tr := tracing o ⟨st, g, t, sc, un⟩ ⟨.satisfied, false, rp, tf⟩ src
      (if l5 then some 5 else none) exc
    (tr.needed = true → tr.shownOriginal = true ∨ (o = true ∧ st = .satisfied)) ∧
    (tr.needed = true → tr.exempt = false ∧ tr.unseenDoubt = false) ∧
    (tr.shownOriginal = true → tr.needed = true ∧ o = true) := by
  decide

/-- The invariant of the trace record (JS 317): a claim is sent to trace only in the
nudge path (①②③⑤ and ④ satisfied) or with a shown original, never together with the
internal-matter exemption or the unseen-media doubt; a shown original always needs a trace
and needs ①②③⑤. -/
theorem tracing_inv (o : Bool) (ev : Evidence) (pos : Position) (src : Source)
    (lvl : Option Nat) (exc : Bool) :
    let tr := tracing o ev pos src lvl exc
    (tr.needed = true → tr.shownOriginal = true ∨ (o = true ∧ ev.status = .satisfied)) ∧
    (tr.needed = true → tr.exempt = false ∧ tr.unseenDoubt = false) ∧
    (tr.shownOriginal = true → tr.needed = true ∧ o = true) := by
  have h := tracing_inv_small o ev.status ev.grade ev.testimony ev.scopeExceeded ev.unseen
    pos.repsrc pos.traceForced src (lvl == some 5) exc
  have e : tracing o ev pos src lvl exc =
      tracing o ⟨ev.status, ev.grade, ev.testimony, ev.scopeExceeded, ev.unseen⟩
        ⟨.satisfied, false, pos.repsrc, pos.traceForced⟩ src
        (if (lvl == some 5) then some 5 else none) exc := by
    rw [tracing_lvl, tracing_pos]
  simp only at h ⊢
  rw [e]
  exact h

/-- The trace flags the chain reads, as plain Booleans (for `decide`). -/
def mkTr (needed shown exempt unseen repsrc : Bool) : Trace :=
  { needed, skippedByG213 := false, exempt, unseenDoubt := unseen, shownOriginal := shown,
    repsrc }

theorem m0_mk (c1 c2 c3 c4 c5 : Status) (u : Bool) (tr : Trace) :
    m0 c1 c2 c3 c4 c5 u tr =
      m0 c1 c2 c3 c4 c5 u (mkTr tr.needed tr.shownOriginal tr.exempt tr.unseenDoubt tr.repsrc) := by
  cases tr; rfl

theorem mT_mk (c1 c2 c3 c4 c5 : Status) (u : Bool) (tr : Trace) (t : Option TraceResult) :
    mT c1 c2 c3 c4 c5 u tr t =
      mT c1 c2 c3 c4 c5 u (mkTr tr.needed tr.shownOriginal tr.exempt tr.unseenDoubt tr.repsrc) t := by
  cases tr; rfl

set_option synthInstance.maxSize 4096 in
set_option synthInstance.maxHeartbeats 400000 in
/-- The core step (kernel `decide`, 2⁵ statuses · 2⁶ flags · 7 results): under the
invariant, the chain with a trace result is the G2.14 resolution of the offline chain. -/
theorem mT_resolve : ∀ (t : Option TraceResult) (c1 c2 c3 c4 c5 : Status)
    (u needed shown exempt unseen repsrc : Bool),
    (needed = true → shown = true ∨
      (c1 = .satisfied ∧ c2 = .satisfied ∧ c3 = .satisfied ∧ c4 = .satisfied ∧ c5 = .satisfied)) →
    (needed = true → exempt = false ∧ unseen = false) →
    (shown = true → needed = true ∧ c1 = .satisfied ∧ c2 = .satisfied ∧ c3 = .satisfied ∧
      c5 = .satisfied) →
    mT c1 c2 c3 c4 c5 u (mkTr needed shown exempt unseen repsrc) t =
      resolveMain (m0 c1 c2 c3 c4 c5 u (mkTr needed shown exempt unseen repsrc)) t := by
  intro t
  cases t with
  | none => intros; rfl
  | some r =>
    intro c1 c2 c3 c4 c5
    cases r <;> cases c1 <;> cases c2 <;> cases c3 <;> cases c4 <;> cases c5 <;> decide

/-- **溯源结果只处理“待溯源”的主要说法，并按 G2.14 定结论。**
For every input and trace result: the main-claim verdict is the offline one, except that an
offline `needs_trace` becomes `no_nudge` (supported, unverified: G2.14 追加款第一项,
G2.14 第 2 追加款), `nudge` (not_supported,
expected_record_missing: G2.14（六）, 追加款第二项, G2.6 第 4 追加款第一项) or stays
`needs_trace` (partly_supported, conflict_unresolved: G2.14（七）, 追加款第二项). The
incidental trace result does not touch the main claim. -/
theorem mainFact_trace (f : Facts) (t it : Option TraceResult) :
    (decideClaimT f t it).mainFact = resolveMain (decideClaim f).mainFact t := by
  rw [mainFactT_eq, mainFact0_eq]
  simp only
  rw [mT_mk, m0_mk]
  generalize hp : position f.f1 f.f2 f.f3 f.f6a.level = pos
  generalize evidence f.f7 f.f9 pos.repsrc = ev
  generalize hc5 : cond5 f.f1 = c5
  generalize hc2 : cond2 f.f3 = c2
  generalize hc3 : cond3 f.f6a.level = c3
  have hi := tracing_inv (pos.status == .satisfied && c2 == .satisfied && c3 == .satisfied &&
    c5 == .satisfied) ev pos (f.f8.read f.f6a.level) f.f6a.level f.f6a.exceptionL5
  generalize tracing _ ev pos _ _ _ = tr at hi ⊢
  obtain ⟨h1, h2, h3⟩ := hi
  apply mT_resolve
  · intro hn
    rcases h1 hn with h | ⟨ho, he⟩
    · exact Or.inl h
    · simp only [Bool.and_eq_true, beq_iff_eq] at ho
      exact Or.inr ⟨ho.1.1.1, ho.1.1.2, ho.1.2, he, ho.2⟩
  · exact h2
  · intro hs
    obtain ⟨hn, ho⟩ := h3 hs
    simp only [Bool.and_eq_true, beq_iff_eq] at ho
    exact ⟨hn, ho.1.1.1, ho.1.1.2, ho.1.2, ho.2⟩


/-! ## The tail: scam channel, incidental sentence (with its trace result), two channels -/

/-- JS 397-429 with the incidental trace result, copied from `decideClaimT`; returns
(`verdict`, `fact_verdict`). `tailT_eq` ties it to the model by `rfl`. -/
def tailT (f1 : F1) (f5 : F5) (f10 : Option F10) (it : Option TraceResult) (mainFact : Verdict) :
    Verdict × Option Verdict :=
  let v1 : Verdict :=
    match f5 with
    | .strong => .scamWarning
    | .check => if mainFact == .nudge then .nudge else .scamVerify
    | .none => mainFact
  let mainScope : Option Scope := if v1 == .nudge then some .mainClaim else none
  let (verdict, _nudgeScope, inc) : Verdict × Option Scope × IncStatus :=
    match f10 with
    | none => (v1, mainScope, .notApplicable)
    | some .yesUnsupported =>
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)
      else if f1 != .yes then (v1, mainScope, .notApplicable)
      else if v1 == .nudge then (v1, mainScope, .satisfied)
      else (.nudge, some .incidentalSentence, .satisfied)
    | some .yesRelayedNamed =>
      if v1 == .scamWarning then (v1, mainScope, .notApplicable)
      else if f1 != .yes then (v1, mainScope, .notApplicable)
      else
        match it.bind TraceResult.resolveIncidental with
        | some true => if v1 == .nudge then (v1, mainScope, .satisfied)
                       else (.nudge, some .incidentalSentence, .satisfied)
        | some false => (v1, mainScope, .notApplicable)
        | none =>
          if v1 == .noNudge || v1 == .notJudged then (.needsTrace, mainScope, .needsTrace)
          else (v1, mainScope, .needsTrace)
    | some .yesReported | some .none | some .yesSupported | some .yesOpinion =>
      (v1, mainScope, .notApplicable)
  let factVerdict : Option Verdict :=
    if f5 == .strong then none
    else if mainFact == .nudge || inc == .satisfied then some .nudge
    else if inc == .needsTrace && mainFact != .needsTrace then some .needsTrace
    else some mainFact
  (verdict, factVerdict)

theorem tailT_eq (f : Facts) (t it : Option TraceResult) :
    ((decideClaimT f t it).verdict, (decideClaimT f t it).factVerdict) =
      tailT f.f1 f.f5 f.f10 it (decideClaimT f t it).mainFact := by
  obtain ⟨f1, f2, f3, f5, f6a, f7, f8, f9, f10⟩ := f
  cases f5 <;> (cases f10 with | none => rfl | some x => cases x <;> rfl)

theorem verdictT_eq (f : Facts) (t it : Option TraceResult) :
    (decideClaimT f t it).verdict =
      (tailT f.f1 f.f5 f.f10 it (resolveMain (decideClaim f).mainFact t)).1 := by
  have h := congrArg Prod.fst (tailT_eq f t it)
  rw [mainFact_trace] at h; exact h

theorem factVerdictT_eq (f : Facts) (t it : Option TraceResult) :
    (decideClaimT f t it).factVerdict =
      (tailT f.f1 f.f5 f.f10 it (resolveMain (decideClaim f).mainFact t)).2 := by
  have h := congrArg Prod.snd (tailT_eq f t it)
  rw [mainFact_trace] at h; exact h

theorem verdict0_eq (f : Facts) :
    (decideClaim f).verdict = (tailT f.f1 f.f5 f.f10 none (decideClaim f).mainFact).1 := by
  have h := verdictT_eq f none none
  rw [decideClaimT_none] at h
  exact h

theorem factVerdict0_eq (f : Facts) :
    (decideClaim f).factVerdict = (tailT f.f1 f.f5 f.f10 none (decideClaim f).mainFact).2 := by
  have h := factVerdictT_eq f none none
  rw [decideClaimT_none] at h
  exact h

instance trEnumVerdict : Enum Verdict where
  all := [.nudge, .noNudge, .notJudged, .needsTrace, .scamWarning, .scamVerify]
  complete := by intro a; cases a <;> decide
  nodup := by decide

theorem resolveMain_mem : ∀ m ∈ factVerdicts, ∀ t : Option TraceResult,
    resolveMain m t ∈ factVerdicts := by
  decide

/-! ### Small-space facts about the tail (kernel `decide`) -/

/-- The fact channel moves only from `needs_trace` (F1 × F5 × F10 × incidental result ×
main verdict before / after). -/
theorem tail_fv_only_trace : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (it : Option TraceResult),
    ∀ m ∈ factVerdicts, ∀ t : Option TraceResult,
      (tailT f1 f5 f10 it (resolveMain m t)).2 ≠ (tailT f1 f5 f10 none m).2 →
      (tailT f1 f5 f10 none m).2 = some .needsTrace := by
  intro f1 f5
  cases f5 <;> cases f1 <;> decide

/-- A nudge stays a nudge whatever the trace results. -/
theorem tail_keeps_nudge : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (it : Option TraceResult),
    ∀ m ∈ factVerdicts, ∀ t : Option TraceResult,
      (tailT f1 f5 f10 none m).1 = .nudge → (tailT f1 f5 f10 it (resolveMain m t)).1 = .nudge := by
  intro f1 f5
  cases f5 <;> cases f1 <;> decide

/-- A trace result that is not "contrary original / record missing" never creates a nudge. -/
theorem tail_support_no_new_nudge : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (it : Option TraceResult),
    ∀ m ∈ factVerdicts, ∀ t : Option TraceResult,
      t.bind TraceResult.resolve ≠ some .nudge → it.bind TraceResult.resolveIncidental ≠ some true →
      (tailT f1 f5 f10 it (resolveMain m t)).1 = .nudge → (tailT f1 f5 f10 none m).1 = .nudge := by
  intro f1 f5
  cases f5 <;> cases f1 <;> decide

/-! ## The theorems -/

/-- **事实通道只有“待溯源”会被溯源结果改变。** For every input and trace results, if the fact
channel with trace results differs from the offline one, the offline one was
`needs_trace`. (A post that is nudged, not nudged or not judged offline keeps it.) -/
theorem factVerdict_trace_only_resolves (f : Facts) (t it : Option TraceResult)
    (h : (decideClaimT f t it).factVerdict ≠ (decideClaim f).factVerdict) :
    (decideClaim f).factVerdict = some .needsTrace := by
  rw [factVerdictT_eq] at h
  rw [factVerdict0_eq] at h ⊢
  exact tail_fv_only_trace f.f1 f.f5 f.f10 it _ (mainFact_mem f) t h

/-- **溯源结果不撤提醒。** A post nudged offline is nudged whatever the trace results. -/
theorem trace_keeps_nudge (f : Facts) (t it : Option TraceResult)
    (h : (decideClaim f).verdict = .nudge) : (decideClaimT f t it).verdict = .nudge := by
  rw [verdict0_eq] at h
  rw [verdictT_eq]
  exact tail_keeps_nudge f.f1 f.f5 f.f10 it _ (mainFact_mem f) t h

/-- **只有“原件不支持 / 该有记录却查不到”能带来新的提醒。** With trace results that are
supported, unverified, partly_supported or conflict_unresolved (or none), a post is nudged
only if it is nudged offline. -/
theorem support_never_creates_nudge (f : Facts) (t it : Option TraceResult)
    (ht : t.bind TraceResult.resolve ≠ some .nudge)
    (hit : it.bind TraceResult.resolveIncidental ≠ some true)
    (h : (decideClaimT f t it).verdict = .nudge) : (decideClaim f).verdict = .nudge := by
  rw [verdictT_eq] at h
  rw [verdict0_eq]
  exact tail_support_no_new_nudge f.f1 f.f5 f.f10 it _ (mainFact_mem f) t ht hit h

/-! ## Stakes with trace results: the 4 → 5 corner -/

/-- `resolveMain` keeps the rank order (kernel `decide`). -/
theorem resolveMain_memV : ∀ m ∈ mainVals, ∀ t : Option TraceResult,
    resolveMain m t ∈ mainVals := by
  decide

theorem resolve_sev_mono : ∀ m₁ ∈ mainVals, ∀ m₂ ∈ mainVals, ∀ t : Option TraceResult,
    sev m₁ ≤ sev m₂ → sev (resolveMain m₁ t) ≤ sev (resolveMain m₂ t) := by
  decide

/-- The tail keeps a nudge when the main verdict rises in rank, and an incidental nudge
does not depend on the main verdict (kernel `decide`). -/
theorem tail_nudge_sev_mono : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (it : Option TraceResult),
    ∀ x ∈ mainVals, ∀ y ∈ mainVals,
      (sev x ≤ sev y ∨ (x ≠ .nudge ∧ y ≠ .nudge)) →
      (tailT f1 f5 f10 it x).1 = .nudge → (tailT f1 f5 f10 it y).1 = .nudge := by
  intro f1 f5
  cases f5 <;> cases f1 <;> decide

/-- **主要说法：有溯源结果时，后果升级只在一个角落撤掉提醒。** For impacts `a`, `b` with
`level a ≤ level b`: if the main claim is nudged with `a` and the trace result `t`, it is
nudged with `b` and `t`, unless level 4 → 5, F1 = yes, F2 = `reports_named_report`,
F3 = fact, F9 = `own_event` and `t` is not_supported / expected_record_missing. -/
theorem main_nudge_monotone_in_stakes_trace (f : Facts) (a b : F6a) (t it : Option TraceResult)
    (hle : levelLe a.level b.level = true)
    (h : (decideClaimT { f with f6a := a } t it).mainFact = .nudge) :
    (decideClaimT { f with f6a := b } t it).mainFact = .nudge ∨
    (a.level = some 4 ∧ b.level = some 5 ∧ f.f1 = .yes ∧ f.f2 = .reportsNamedReport ∧
      f.f3 = .fact ∧ f.f9 = .ownEvent ∧ t.bind TraceResult.resolve = some .nudge) := by
  rw [mainFact_trace, mainFact_upd] at h ⊢
  have hma := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level
  have hmb := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 b.level
  rcases main_sev_mono f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level b.level (level_in a) (level_in b)
      hle with hs | ⟨ha, hb, h4, h5⟩
  · left
    have := resolve_sev_mono _ hma _ hmb t hs
    rw [h] at this
    exact nudge_of_two_le_sev _ this
  · right
    have hr := (row45 f.f1 f.f2 f.f3 f.f7 f.f8 f.f9).2
    rw [← ha, ← hb] at hr
    obtain ⟨h1, h2, h3, h9⟩ := hr.mp ⟨h4, h5⟩
    refine ⟨ha, hb, h1, h2, h3, h9, ?_⟩
    rw [h4] at h
    cases t with
    | none => cases h
    | some r => cases r <;> first | rfl | cases h

/-- **整篇结论：有溯源结果时，后果升级只在同一个角落撤掉提醒。** -/
theorem nudge_monotone_in_stakes_trace (f : Facts) (a b : F6a) (t it : Option TraceResult)
    (hle : levelLe a.level b.level = true)
    (h : (decideClaimT { f with f6a := a } t it).verdict = .nudge) :
    (decideClaimT { f with f6a := b } t it).verdict = .nudge ∨
    (a.level = some 4 ∧ b.level = some 5 ∧ f.f1 = .yes ∧ f.f2 = .reportsNamedReport ∧
      f.f3 = .fact ∧ f.f9 = .ownEvent ∧ t.bind TraceResult.resolve = some .nudge) := by
  rw [verdictT_eq, mainFact_upd] at h ⊢
  have hma := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level
  have hmb := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 b.level
  have hra := resolveMain_memV _ hma t
  have hrb := resolveMain_memV _ hmb t
  rcases main_sev_mono f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 a.level b.level (level_in a) (level_in b)
      hle with hs | ⟨ha, hb, h4, h5⟩
  · left
    exact tail_nudge_sev_mono f.f1 f.f5 f.f10 it _ hra _ hrb
      (Or.inl (resolve_sev_mono _ hma _ hmb t hs)) h
  · have hr := (row45 f.f1 f.f2 f.f3 f.f7 f.f8 f.f9).2
    rw [← ha, ← hb] at hr
    obtain ⟨h1, h2, h3, h9⟩ := hr.mp ⟨h4, h5⟩
    rw [h4] at h
    rw [h5]
    cases t with
    | none =>
      left; exact tail_nudge_sev_mono f.f1 f.f5 f.f10 it _ (by decide) _ (by decide)
        (Or.inr ⟨by decide, by decide⟩) h
    | some r =>
      cases r
      case notSupported | expectedRecordMissing =>
        exact Or.inr ⟨ha, hb, h1, h2, h3, h9, rfl⟩
      all_goals
        left; exact tail_nudge_sev_mono f.f1 f.f5 f.f10 it _ (by decide) _ (by decide)
          (Or.inr ⟨by decide, by decide⟩) h

/-- The corner on the small space: offline `needs_trace` at level 4 and `no_nudge` at level
5; with a contrary trace result and no incidental trace the post drops from `nudge` exactly
when F5 ≠ strong and the incidental sentence does not nudge by itself (kernel `decide`). -/
theorem tail_corner_iff : ∀ (f1 : F1) (f5 : F5) (f10 : Option F10) (r : TraceResult),
    r.resolve = some .nudge →
    ((tailT f1 f5 f10 none (resolveMain .needsTrace (some r))).1 = .nudge ∧
      (tailT f1 f5 f10 none (resolveMain .noNudge (some r))).1 ≠ .nudge ↔
      (f5 ≠ .strong ∧ (f1 ≠ .yes ∨ f10 ≠ some .yesUnsupported))) := by
  decide

/-- **角落的确切范围（有溯源结果）。** For a level-4 impact `a`, a level-5 impact `b` and a trace
result not_supported / expected_record_missing (no incidental trace): the post is nudged
with `a` and not nudged with `b` exactly when F1 = yes, F2 = `reports_named_report`,
F3 = fact, F9 = `own_event`, F5 ≠ strong and F10 ≠ `yes_unsupported` — F7, F8 free:
11 · 6 · 2 · 6 = 792 combinations of the other facts (the count of an
independent JS scan). -/
theorem trace_corner_iff (f : Facts) (a b : F6a) (r : TraceResult)
    (ha : a.level = some 4) (hb : b.level = some 5) (hr : r.resolve = some .nudge) :
    ((decideClaimT { f with f6a := a } (some r) none).verdict = .nudge ∧
     (decideClaimT { f with f6a := b } (some r) none).verdict ≠ .nudge) ↔
    (f.f1 = .yes ∧ f.f2 = .reportsNamedReport ∧ f.f3 = .fact ∧ f.f9 = .ownEvent ∧
      f.f5 ≠ .strong ∧ f.f10 ≠ some .yesUnsupported) := by
  rw [verdictT_eq, verdictT_eq, mainFact_upd, mainFact_upd, ha, hb]
  have hma := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 (some 4)
  have hmb := mainAt_mem f.f1 f.f2 f.f3 f.f7 f.f8 f.f9 (some 5)
  have h45 := row45 f.f1 f.f2 f.f3 f.f7 f.f8 f.f9
  constructor
  · rintro ⟨hn, hnn⟩
    rcases h45.1 with hs | ⟨h4, h5⟩
    · exact absurd (tail_nudge_sev_mono f.f1 f.f5 f.f10 none _ (resolveMain_memV _ hma _) _
        (resolveMain_memV _ hmb _) (Or.inl (resolve_sev_mono _ hma _ hmb _ hs)) hn) hnn
    · obtain ⟨h1, h2, h3, h9⟩ := h45.2.mp ⟨h4, h5⟩
      rw [h4] at hn
      rw [h5] at hnn
      obtain ⟨h5', h10⟩ := (tail_corner_iff f.f1 f.f5 f.f10 r hr).mp ⟨hn, hnn⟩
      refine ⟨h1, h2, h3, h9, h5', ?_⟩
      rcases h10 with h | h
      · exact absurd h1 h
      · exact h
  · rintro ⟨h1, h2, h3, h9, h5', h10⟩
    obtain ⟨h4, h5⟩ := h45.2.mpr ⟨h1, h2, h3, h9⟩
    rw [h4, h5]
    exact (tail_corner_iff f.f1 f.f5 f.f10 r hr).mpr ⟨h5', Or.inr h10⟩

/-- The concrete corner: F1 yes, F2 `reports_named_report`, F3 fact, F5 none, F7 S,
F8 `named_primary_source`, F9 `own_event`, F10 not asked; trace result not_supported:
`nudge` with `own_money` (level 4), `no_nudge` with `med_drugs` (level 5). -/
theorem trace_corner_example :
    (decideClaimT cornerFacts (some .notSupported) none).verdict = .nudge ∧
    (decideClaimT { cornerFacts with f6a := .medDrugs } (some .notSupported) none).verdict =
      .noNudge := by
  decide

/-! ## Axiom guards -/

/-- info: 'LawLean.TraceThm.mainFact_trace' depends on axioms: [propext] -/
#guard_msgs in
#print axioms mainFact_trace

/-- info: 'LawLean.TraceThm.factVerdict_trace_only_resolves' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms factVerdict_trace_only_resolves

/-- info: 'LawLean.TraceThm.trace_keeps_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms trace_keeps_nudge

/-- info: 'LawLean.TraceThm.support_never_creates_nudge' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms support_never_creates_nudge

/-- info: 'LawLean.TraceThm.main_nudge_monotone_in_stakes_trace' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms main_nudge_monotone_in_stakes_trace

/-- info: 'LawLean.TraceThm.nudge_monotone_in_stakes_trace' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms nudge_monotone_in_stakes_trace

/-- info: 'LawLean.TraceThm.trace_corner_iff' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms trace_corner_iff

/-- info: 'LawLean.TraceThm.trace_corner_example' depends on axioms: [propext] -/
#guard_msgs in
#print axioms trace_corner_example

end TraceThm
end LawLean
