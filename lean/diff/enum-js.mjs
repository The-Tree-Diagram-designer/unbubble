#!/usr/bin/env node
// enum-js.mjs — the JS side of the Lean ↔ JS comparison (law-lean).
//
// Calls the REAL JS law program (law-program-1.18, mode v3.33) READ-ONLY on every input of the offline single-claim space
// (12,640,320 inputs) in the fixed order of LawLean/Facts.lean `Facts.all`, and prints the same bytes as `lake exe enumerate`:
// one line per (F1, F2, F3, F5, F7, F8, F9, F10) combination (665,280 lines), each the codes of its 19 F6a values, then "\n".
//
//   node diff/enum-js.mjs [--fields full|verdict] [--rows N] [--at I[,I...]]
//
//   --fields full (default): 10 characters per input; --fields verdict: 1 character (the verdict letter)
//   --rows N: only the first N lines;  --at I,J,...: one line per input index "I <facts JSON> <full code>" instead
//
// stderr: the program pins (version, sha256 of law-program.mjs and of the guide file), then the line
//   summary inputs=... rows=... nudge=... no_nudge=... not_judged=... needs_trace=... scam_warning=... scam_verify=...
// (byte-identical to the Lean summary line when the two agree), then "js: throws=N unexpected=M".
//
// Loading: the module $LAW_PROGRAM_DIR/law-program.mjs, LAW_PROGRAM_DIR defaulting to ../law-program of this repository;
// refused unless LAW_PROGRAM_VERSION is law-program-1.18. The option tables
// are the ones the program itself reads for mode v3.33 (lp.LATE_SCHEMAS[lp.LATE_MODES['v3.33'].guide] = facts-schema.v2.9.4);
// the script refuses to run unless their order equals ORDER below (= the Lean Enum.all lists). Nothing is written to disk.
//
// The input object: { F1, F2, F3, F5, F6a, F7, F8, F9 } plus F10 when asked (F10 "not asked" = the key is absent), exactly as
// the feasibility study's enumerator builds it; the call: lp.decide(facts, { law: 'v3.33' }) (no trace, scam_trace, incidental_trace; default rules).
//
// The code (LawLean/Code.lean has the same table):
//   1 verdict  2 main_fact_verdict  3 fact_verdict ('-' null): n nudge, x no_nudge, j not_judged, t needs_trace, w scam_warning,
//     v scam_verify
//   4 nudge_scope  5 trace_scope: m main_claim, i incidental_sentence, - null
//   6 incidental.status: a not_applicable, s satisfied, t needs_trace
//   7 stakes.level: 0-5, u null      8 stakes.exception_l5: e true, - false
//   9 B64[trace: needed 1, skipped_by_g213 2, exempt 4, unseen_doubt 8, shown_original 16, repsrc 32]
//  10 B64[failed: scam 1, ⑤ 2, ① 4, ② 8, ③ 16, ④ 32]
//   B64 = 0-9 a-z A-Z + / (index -> char). Any value not in these tables -> '?'; a throw -> '!' x 10 (never expected).
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { pathToFileURL, fileURLToPath } from 'node:url';

const LAW = 'v3.33';
const LP_DIR = process.env.LAW_PROGRAM_DIR || fileURLToPath(new URL('../../law-program', import.meta.url)); // public edition: the law program of this repository (../law-program)
const LP_FILE = `${LP_DIR}/law-program.mjs`;
const PIN_LP_SHA = 'f2e64ef4fc3ff28742fe983a8017d2dcc9cfa0ba341c99c18bc578feb3016930'; // law-program-1.18 as modelled

// ------------------------------------------------------------------ the fixed order (= LawLean/Facts.lean Enum.all)
const ORDER = {
  F1: ['yes', 'missing_media', 'cut_off', 'unreadable'],
  F2: ['asserts_own', 'stance_by_selection', 'reports_no_stance', 'reports_named_report', 'both_sides', 'unsourced_news', 'doubting_forward', 'unclear'],
  F3: ['fact', 'opinion', 'no_claim', 'satire', 'question_only'],
  F5: ['strong', 'check', 'none'],
  F6a: ['med_drugs', 'refuse_medicine', 'first_aid_escape', 'physical_danger', 'drop_precautions', 'own_money', 'act_on_rules_or_vote', 'hostility', 'govt_misdeed',
    'expose_person', 'health_habits', 'panic_or_target', 'extra_care', 'health_safe_side', 'view_public_affairs', 'ordinary_choice', 'one_person', 'nothing', 'none_fits'],
  F7: ['S', 'P', 'L_none', 'L_self_citation', 'L_speaker_only', 'L_media_relay', 'L_hearsay', 'L_vague_study', 'L_self_serving', 'L_scope_exceeded', 'L_unseen_media'],
  F8: ['named_primary_source', 'named_weak_source', 'public_record_expected', 'private_internal', 'not_specific', 'attribution_doubt'],
  F9: ['own_event', 'generalised', 'none'],
  F10: ['none', 'yes_unsupported', 'yes_supported', 'yes_reported', 'yes_relayed_named', 'yes_opinion'],
};
const F10S = [undefined, ...ORDER.F10]; // "not asked" first
// loop order, outermost first; F6a innermost
const LOOP = [['F1', ORDER.F1], ['F2', ORDER.F2], ['F3', ORDER.F3], ['F5', ORDER.F5], ['F7', ORDER.F7], ['F8', ORDER.F8], ['F9', ORDER.F9], ['F10', F10S], ['F6a', ORDER.F6a]];
const TOTAL = LOOP.reduce((n, [, vs]) => n * vs.length, 1);
const ROWS_ALL = TOTAL / ORDER.F6a.length;

// ------------------------------------------------------------------ arguments
const args = process.argv.slice(2);
let fields = 'full', rowsLimit = ROWS_ALL, at = null;
for (let i = 0; i < args.length; i++) {
  const a = args[i], v = args[i + 1];
  if (a === '--fields' && (v === 'full' || v === 'verdict')) { fields = v; i++; }
  else if (a === '--rows' && /^\d+$/.test(v ?? '')) { rowsLimit = Number(v); i++; }
  else if (a === '--at' && /^\d+(,\d+)*$/.test(v ?? '')) { at = v.split(',').map(Number); i++; }
  else { process.stderr.write(`unknown argument ${a} (usage: enum-js.mjs [--fields full|verdict] [--rows N] [--at I,J,...])\n`); process.exit(2); }
}

// ------------------------------------------------------------------ load the law program read-only
const lp = await import(pathToFileURL(LP_FILE).href);
if (lp.LAW_PROGRAM_VERSION !== 'law-program-1.18') { process.stderr.write(`refused: law program ${lp.LAW_PROGRAM_VERSION}, the model is of law-program-1.18\n`); process.exit(3); }
const sha = (p) => createHash('sha256').update(readFileSync(p)).digest('hex');
const lpSha = sha(LP_FILE);
const guide = lp.LATE_MODES[LAW];
const S = lp.LATE_SCHEMAS[guide.guide];
const guideFile = new URL(guide.guide_file, pathToFileURL(LP_FILE)).pathname;
for (const [id, want] of Object.entries(ORDER)) {
  const got = S.facts.find((f) => f.id === id)?.options?.map((o) => o.value);
  if (JSON.stringify(got) !== JSON.stringify(want)) { process.stderr.write(`refused: ${guide.guide} ${id} options ${JSON.stringify(got)} differ from the fixed order ${JSON.stringify(want)}\n`); process.exit(3); }
}
process.stderr.write(`js: ${lp.LAW_PROGRAM_VERSION} mode ${LAW} ${LP_FILE} sha256 ${lpSha}${lpSha === PIN_LP_SHA ? ' (= pin)' : ` (PIN WAS ${PIN_LP_SHA}: the program changed since the model was written)`}\n`);
process.stderr.write(`js: option tables ${guide.guide} ${guideFile} sha256 ${sha(guideFile)}\n`);

// ------------------------------------------------------------------ the code of one decision
const V = { nudge: 'n', no_nudge: 'x', not_judged: 'j', needs_trace: 't', scam_warning: 'w', scam_verify: 'v' };
const SCOPE = { main_claim: 'm', incidental_sentence: 'i' };
const INC = { not_applicable: 'a', satisfied: 's', needs_trace: 't' };
const B64 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/';
const FAILED_BIT = { scam: 1, '⑤': 2, '①': 4, '②': 8, '③': 16, '④': 32 };
let unexpected = 0;
const pick = (table, v, nullChar = null) => {
  if (v === null && nullChar !== null) return nullChar;
  if (typeof v === 'string' && Object.hasOwn(table, v)) return table[v];
  unexpected++; return '?';
};
const flag = (v) => (v === true ? 1 : v === false ? 0 : (unexpected++, 64)); // 64 -> '?' below
const b64 = (n) => (n >= 0 && n < 64 ? B64[n] : (unexpected++, '?'));
function codeOf(d) {
  const t = d.trace ?? {};
  const tbits = flag(t.needed) * 1 + flag(t.skipped_by_g213) * 2 + flag(t.exempt) * 4 + flag(t.unseen_doubt) * 8 + flag(t.shown_original) * 16 + flag(t.repsrc) * 32;
  let fbits = 0;
  for (const id of d.failed ?? []) { if (Object.hasOwn(FAILED_BIT, id)) fbits += FAILED_BIT[id]; else { unexpected++; fbits = 64; break; } }
  const L = d.stakes?.level;
  const level = L === null ? 'u' : Number.isInteger(L) && L >= 0 && L <= 9 ? String(L) : (unexpected++, '?');
  const exc = d.stakes?.exception_l5 === true ? 'e' : d.stakes?.exception_l5 === false ? '-' : (unexpected++, '?');
  return pick(V, d.verdict) + pick(V, d.main_fact_verdict) + pick(V, d.fact_verdict, '-') + pick(SCOPE, d.nudge_scope, '-') + pick(SCOPE, d.trace_scope, '-')
    + pick(INC, d.incidental?.status) + level + exc + b64(tbits) + b64(fbits);
}
const factsOf = (F1, F2, F3, F5, F6a, F7, F8, F9, F10) => { const f = { F1, F2, F3, F5, F6a, F7, F8, F9 }; if (F10 !== undefined) f.F10 = F10; return f; };
let throws = 0;
const run = (f) => { try { return { d: lp.decide(f, { law: LAW }) }; } catch (e) { throws++; return { d: null, err: e }; } };

// ------------------------------------------------------------------ --at: single inputs
function atInputs(idxs) {
  for (const i of idxs) {
    if (i >= TOTAL) { process.stderr.write(`--at ${i}: outside 0..${TOTAL - 1}\n`); process.exitCode = 2; return; }
    let r = i; const pos = {};
    for (let k = LOOP.length - 1; k >= 0; k--) { const [id, vs] = LOOP[k]; pos[id] = vs[r % vs.length]; r = Math.floor(r / vs.length); }
    const f = factsOf(pos.F1, pos.F2, pos.F3, pos.F5, pos.F6a, pos.F7, pos.F8, pos.F9, pos.F10);
    const { d, err } = run(f);
    process.stdout.write(`${i} ${JSON.stringify(f)} ${d ? codeOf(d) : '!'.repeat(10)}${err ? ` ${String(err.message).slice(0, 200)}` : ''}\n`);
  }
}

// ------------------------------------------------------------------ the whole space in the fixed order
async function wholeSpace() {
  const counts = Object.fromEntries(Object.keys(V).map((k) => [k, 0]));
  let rows = 0, inputs = 0, buf = [], bufLen = 0;
  const flush = async (force = false) => {
    if (!force && bufLen < (1 << 20)) return;
    const chunk = buf.join(''); buf = []; bufLen = 0;
    if (chunk && !process.stdout.write(chunk)) await once(process.stdout, 'drain');
  };
  outer:
  for (const F1 of ORDER.F1) for (const F2 of ORDER.F2) for (const F3 of ORDER.F3) for (const F5 of ORDER.F5) for (const F7 of ORDER.F7) for (const F8 of ORDER.F8) for (const F9 of ORDER.F9) for (const F10 of F10S) {
    if (rows >= rowsLimit) break outer;
    let line = '';
    for (const F6a of ORDER.F6a) {
      const { d } = run(factsOf(F1, F2, F3, F5, F6a, F7, F8, F9, F10));
      inputs++;
      if (!d) { line += fields === 'full' ? '!'.repeat(10) : '!'; continue; }
      if (Object.hasOwn(counts, d.verdict)) counts[d.verdict]++;
      line += fields === 'full' ? codeOf(d) : pick(V, d.verdict);
    }
    buf.push(line + '\n'); bufLen += line.length + 1; rows++;
    await flush();
  }
  await flush(true);
  process.stderr.write(`summary inputs=${inputs} rows=${rows} ${Object.entries(counts).map(([k, n]) => `${k}=${n}`).join(' ')}\n`);
  process.stderr.write(`js: throws=${throws} unexpected=${unexpected}\n`);
}

if (at) atInputs(at); else await wholeSpace();
