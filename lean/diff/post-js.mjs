#!/usr/bin/env node
// post-js.mjs — the JS side of the multi-claim / trace-result differential test (law-lean).
//
//   node diff/post-js.mjs gen N SEED [--claims 1-3] [--trace]   N random posts (input lines) to stdout
//   node diff/post-js.mjs pairs [--trace]                          every ordered pair of per-claim classes (see below) to stdout
//   node diff/post-js.mjs singles-trace                            every single claim x trace x incidental_trace (input lines)
//   node diff/post-js.mjs eval [--flat] < inputs                   one code per input line (the REAL law program, read-only);
//                                                                  --flat: one-claim lines in the flat form, the 10-character code only
//   singles-trace: (F1, F5, claim) x trace (7) x incidental_trace (7 when F10 = yes_relayed_named, else not given): 164,324,160 lines
//
// Input line (= LawLean/PostMain.lean): <F1><F5>:<claim>[,<claim>...]; every fact a base-36 digit = its position in the
// option order of facts-schema.v2.9.4 (= the Lean Enum.all lists); a claim = 9 digits F2 F3 F6a F7 F8 F9 F10 T IT, F10 0 = not asked
// (else position + 1), T / IT = trace / incidental_trace (0 = none, else position + 1 in TRACE_RESULTS).
// The call: lp.decide({ F1, F5, claims: [{F2, F3, F6a, F7, F8, F9, F10?}, ...] }, { law: 'v3.33', trace: [...], incidental_trace: [...] })
// (the trace arrays only when a value is given; perClaim, JS 524). Output: the 10-character code of the returned object
// (diff/enum-js.mjs table) + multi.deciding_claim (digit) + B64 masks of multi.nudge_claims and multi.trace_claims; '!' on a throw.
//
// pairs: for each (F1, F5), every claim of the claim space (8*5*19*11*6*3*7 = 1,053,360; with --trace x 7 x 7 trace values) is decided
// alone; claims are grouped by the full code of their single-claim decision (the merge, JS 531-548, reads a claim only through
// fields in that code), one representative per group (the first in order), and every ordered pair of representatives is printed.
import { createInterface } from 'node:readline';
import { pathToFileURL, fileURLToPath } from 'node:url';
import { once } from 'node:events';

const LAW = 'v3.33';
const LP_DIR = process.env.LAW_PROGRAM_DIR || fileURLToPath(new URL('../../law-program', import.meta.url)); // public edition: ../law-program
const lp = await import(pathToFileURL(`${LP_DIR}/law-program.mjs`).href);
if (lp.LAW_PROGRAM_VERSION !== 'law-program-1.18') { process.stderr.write(`refused: ${lp.LAW_PROGRAM_VERSION}\n`); process.exit(3); }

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
const TR = ['supported', 'partly_supported', 'not_supported', 'expected_record_missing', 'unverified', 'conflict_unresolved'];
if (JSON.stringify(lp.TRACE_RESULTS) !== JSON.stringify(TR)) { process.stderr.write(`refused: TRACE_RESULTS ${JSON.stringify(lp.TRACE_RESULTS)}\n`); process.exit(3); }
const S = lp.LATE_SCHEMAS[lp.LATE_MODES[LAW].guide];
for (const [id, want] of Object.entries(ORDER)) {
  const got = S.facts.find((f) => f.id === id)?.options?.map((o) => o.value);
  if (JSON.stringify(got) !== JSON.stringify(want)) { process.stderr.write(`refused: ${id} order differs\n`); process.exit(3); }
}
const D36 = '0123456789abcdefghijklmnopqrstuvwxyz';
const CLAIM_KEYS = ['F2', 'F3', 'F6a', 'F7', 'F8', 'F9'];

// ------------------------------------------------------------------ code (= diff/enum-js.mjs)
const V = { nudge: 'n', no_nudge: 'x', not_judged: 'j', needs_trace: 't', scam_warning: 'w', scam_verify: 'v' };
const SCOPE = { main_claim: 'm', incidental_sentence: 'i' };
const INC = { not_applicable: 'a', satisfied: 's', needs_trace: 't' };
const B64 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/';
const FAILED_BIT = { scam: 1, '⑤': 2, '①': 4, '②': 8, '③': 16, '④': 32 };
let unexpected = 0, throws = 0;
const pick = (table, v, nullChar = null) => { if (v === null && nullChar !== null) return nullChar; if (typeof v === 'string' && Object.hasOwn(table, v)) return table[v]; unexpected++; return '?'; };
const flag = (v) => (v === true ? 1 : v === false ? 0 : (unexpected++, 64));
const b64 = (n) => (n >= 0 && n < 64 ? B64[n] : (unexpected++, '?'));
export function codeOf(d) {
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
const mask = (is) => b64(is.reduce((m, i) => m + 2 ** i, 0));

// ------------------------------------------------------------------ input lines
function parse(line) {
  const [h, cs] = line.split(':');
  const F1 = ORDER.F1[D36.indexOf(h[0])], F5 = ORDER.F5[D36.indexOf(h[1])];
  const claims = [], trace = [], itrace = [];
  for (const s of cs.split(',')) {
    const c = {};
    CLAIM_KEYS.forEach((k, j) => { c[k] = ORDER[k][D36.indexOf(s[j])]; });
    const f10 = D36.indexOf(s[6]); if (f10 > 0) c.F10 = ORDER.F10[f10 - 1];
    const t = D36.indexOf(s[7]), it = D36.indexOf(s[8]);
    claims.push(c); trace.push(t > 0 ? TR[t - 1] : null); itrace.push(it > 0 ? TR[it - 1] : null);
  }
  return { facts: { F1, F5, claims }, trace, itrace };
}
const FLAT = process.argv.includes('--flat');
export function postCode(line) {
  const { facts, trace, itrace } = parse(line);
  if (FLAT) { // one claim, the flat form: decide({F1, F2, ..., F10?}, { law, trace, incidental_trace }) -> the 10-character code only
    if (facts.claims.length !== 1) return '!';
    let d;
    try { d = lp.decide({ F1: facts.F1, F5: facts.F5, ...facts.claims[0] }, { law: LAW, trace: trace[0], incidental_trace: itrace[0] }); } catch (e) { throws++; return '!'; }
    return codeOf(d);
  }
  const opts = { law: LAW };
  if (trace.some((x) => x !== null)) opts.trace = trace;
  if (itrace.some((x) => x !== null)) opts.incidental_trace = itrace;
  let d;
  try { d = lp.decide(facts, opts); } catch (e) { throws++; return '!'; }
  return codeOf(d) + String(d.multi.deciding_claim) + mask(d.multi.nudge_claims) + mask(d.multi.trace_claims);
}
const claimStr = (ix, t = 0, it = 0) => ix.map((i) => D36[i]).join('') + D36[t] + D36[it];

// ------------------------------------------------------------------ seeded PRNG (mulberry32)
function rng(seed) { let a = seed >>> 0; return () => { a = (a + 0x6D2B79F5) >>> 0; let t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }
const SIZES = [ORDER.F2.length, ORDER.F3.length, ORDER.F6a.length, ORDER.F7.length, ORDER.F8.length, ORDER.F9.length, ORDER.F10.length + 1];

let outBuf = [];
async function out(s) { outBuf.push(s); if (outBuf.length >= 4096) { const c = outBuf.join(''); outBuf = []; if (!process.stdout.write(c)) await once(process.stdout, 'drain'); } }
async function flushOut() { const c = outBuf.join(''); outBuf = []; if (c && !process.stdout.write(c)) await once(process.stdout, 'drain'); }

const [cmd, ...rest] = process.argv.slice(2);
const withTrace = rest.includes('--trace');
if (cmd === 'gen') {
  const N = Number(rest[0]), r = rng(Number(rest[1]));
  const cl = rest.includes('--claims') ? rest[rest.indexOf('--claims') + 1].split('-').map(Number) : [1, 3];
  const R = (n) => Math.floor(r() * n);
  for (let i = 0; i < N; i++) {
    const n = cl[0] + R(cl[1] - cl[0] + 1);
    const cs = [];
    for (let j = 0; j < n; j++) cs.push(claimStr(SIZES.map(R), withTrace ? R(7) : 0, withTrace ? R(7) : 0));
    await out(`${D36[R(4)]}${D36[R(3)]}:${cs.join(',')}\n`);
  }
} else if (cmd === 'pairs' || cmd === 'singles-trace') {
  let reps = 0, pairs = 0;
  for (let f1 = 0; f1 < 4; f1++) for (let f5 = 0; f5 < 3; f5++) {
    const seen = new Map();
    const tvals = withTrace || cmd === 'singles-trace' ? 7 : 1;
    const ix = new Array(7).fill(0);
    const rec = async (k) => {
      if (k === 7) {
        // singles-trace: incidental_trace only where JS reads it (F10 = yes_relayed_named, JS 411-420), else not given
        const itvals = cmd === 'singles-trace' && ix[6] !== 5 ? 1 : tvals;
        for (let t = 0; t < tvals; t++) for (let it = 0; it < itvals; it++) {
          const s = claimStr(ix, t, it), line = `${D36[f1]}${D36[f5]}:${s}`;
          if (cmd === 'singles-trace') { await out(line + '\n'); continue; }
          const c = postCode(line).slice(0, 10);
          if (!seen.has(c)) seen.set(c, s);
        }
        return;
      }
      for (let v = 0; v < SIZES[k]; v++) { ix[k] = v; await rec(k + 1); }
    };
    await rec(0);
    if (cmd === 'pairs') {
      const R = [...seen.values()]; reps += R.length;
      for (const a of R) for (const b of R) { await out(`${D36[f1]}${D36[f5]}:${a},${b}\n`); pairs++; }
      process.stderr.write(`js: F1=${ORDER.F1[f1]} F5=${ORDER.F5[f5]} classes=${R.length}\n`);
    }
  }
  if (cmd === 'pairs') process.stderr.write(`js: classes=${reps} pairs=${pairs}\n`);
} else if (cmd === 'eval') {
  let n = 0;
  const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of rl) { if (!line) continue; await out(postCode(line) + '\n'); n++; }
  process.stderr.write(`js: posts=${n} throws=${throws} unexpected=${unexpected}\n`);
} else { process.stderr.write('usage: post-js.mjs gen N SEED [--claims a-b] [--trace] | pairs [--trace] | singles-trace | eval\n'); process.exit(2); }
await flushOut();
