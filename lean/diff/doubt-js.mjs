#!/usr/bin/env node
// doubt-js.mjs — the JS side of the doubt-layer differential test (law-lean).
//
//   node diff/doubt-js.mjs gen N SEED     N random answers with runner-ups (input lines) to stdout
//   node diff/doubt-js.mjs eval < inputs  one code per line: the app's doubt rule on the REAL law program (read-only)
//
// Input line (= LawLean/DoubtMain.lean): <F1 F2 F3 F5 F6a F7 F8 F9 F10>:<R1 R2 R3 R6a R7 R8 R9 R10>; facts as base-36 positions in the
// facts-schema.v2.9.4 option order (F10 0 = not asked, else position + 1); runner-ups '-' (head not near the edge) or the position of the
// runner-up answer (never the chosen one). The rule (doubt-cut-1, the app's doubt marks with
// DOUBT = { unsure_needs_verdict_change: true, never_unsure: ['F5'] }): a near head is unsure only when replacing its answer by the runner-up
// changes the verdict class (vcls: N nudge / T needs_trace / S scam_warning / X the rest) of lp.decide; then
// lp.decideUnsure(facts, { unsure, law: 'v3.33' }) (the flat form = the per-claim call of decideUnsureClaims for a one-claim post).
// Output: verdict, fact_verdict ('-' null), main_fact_verdict, nudge_scope ('-' null), incidental_withdrawn ('w' / '-'), the 8 marks (0/1).
// stderr also reports the "no reading nudges" audit: answers whose doubt-rule verdict is nudge while neither the top reading nor any
// combination of top / runner-up values of the unsure heads gives a nudge under lp.decide.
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
const S = lp.LATE_SCHEMAS[lp.LATE_MODES[LAW].guide];
for (const [id, want] of Object.entries(ORDER)) if (JSON.stringify(S.facts.find((f) => f.id === id)?.options?.map((o) => o.value)) !== JSON.stringify(want)) { process.stderr.write(`refused: ${id}\n`); process.exit(3); }
const D36 = '0123456789abcdefghijklmnopqrstuvwxyz';
const FACT_KEYS = ['F1', 'F2', 'F3', 'F5', 'F6a', 'F7', 'F8', 'F9'];
const DOUBT_KEYS = ['F1', 'F2', 'F3', 'F6a', 'F7', 'F8', 'F9', 'F10'];
const V = { nudge: 'n', no_nudge: 'x', not_judged: 'j', needs_trace: 't', scam_warning: 'w', scam_verify: 'v' };
const SCOPE = { main_claim: 'm', incidental_sentence: 'i' };
let unexpected = 0, throws = 0;
const pick = (t, v, nc = null) => { if (v === null && nc !== null) return nc; if (typeof v === 'string' && Object.hasOwn(t, v)) return t[v]; unexpected++; return '?'; };
const vcls = (v) => (v === 'nudge' ? 'N' : v === 'needs_trace' ? 'T' : v === 'scam_warning' ? 'S' : 'X');
const verdictOf = (f) => lp.decide(f, { law: LAW }).verdict;

let audit = { nudge: 0, nudgeTop: 0, nudgeOtherReading: 0, nudgeNoReading: 0, examples: [] };
function evalLine(line) {
  const [a, b] = line.split(':');
  const facts = {};
  FACT_KEYS.forEach((k, j) => { facts[k] = ORDER[k][D36.indexOf(a[j])]; });
  const f10 = D36.indexOf(a[8]); if (f10 > 0) facts.F10 = ORDER.F10[f10 - 1];
  const runner = {};
  DOUBT_KEYS.forEach((k, j) => { if (b[j] !== '-') runner[k] = ORDER[k][D36.indexOf(b[j])]; });
  try {
    const base = vcls(verdictOf(facts));
    const marked = DOUBT_KEYS.filter((k) => k in runner && vcls(verdictOf({ ...facts, [k]: runner[k] })) !== base);
    const unsure = Object.fromEntries(marked.map((k) => [k, true]));
    const o = marked.length ? lp.decideUnsure(facts, { unsure, law: LAW }) : (() => { const d = lp.decide(facts, { law: LAW }); return { verdict: d.verdict, fact_verdict: d.fact_verdict, main_fact_verdict: d.main_fact_verdict, nudge_scope: d.nudge_scope, incidental_withdrawn: false }; })();
    if (o.verdict === 'nudge') {
      audit.nudge++;
      if (verdictOf(facts) === 'nudge') audit.nudgeTop++;
      else {
        let found = false;
        for (let m = 1; m < (1 << marked.length) && !found; m++) {
          const g = { ...facts }; marked.forEach((k, j) => { if (m & (1 << j)) g[k] = runner[k]; });
          if (verdictOf(g) === 'nudge') found = true;
        }
        if (found) audit.nudgeOtherReading++; else { audit.nudgeNoReading++; if (audit.examples.length < 5) audit.examples.push(line); }
      }
    }
    return pick(V, o.verdict) + pick(V, o.fact_verdict, '-') + pick(V, o.main_fact_verdict) + pick(SCOPE, o.nudge_scope, '-') + (o.incidental_withdrawn ? 'w' : '-')
      + DOUBT_KEYS.map((k) => (marked.includes(k) ? '1' : '0')).join('');
  } catch (e) { throws++; return '!'; }
}

function rng(seed) { let a = seed >>> 0; return () => { a = (a + 0x6D2B79F5) >>> 0; let t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }
let outBuf = [];
async function out(s) { outBuf.push(s); if (outBuf.length >= 4096) { const c = outBuf.join(''); outBuf = []; if (!process.stdout.write(c)) await once(process.stdout, 'drain'); } }
async function flushOut() { const c = outBuf.join(''); outBuf = []; if (c && !process.stdout.write(c)) await once(process.stdout, 'drain'); }

const [cmd, ...rest] = process.argv.slice(2);
if (cmd === 'gen') {
  const N = Number(rest[0]), r = rng(Number(rest[1])), R = (n) => Math.floor(r() * n);
  for (let i = 0; i < N; i++) {
    const ix = FACT_KEYS.map((k) => R(ORDER[k].length)); const f10 = R(7);
    // each doubt head near the edge with probability 0.35; the runner-up is a different answer
    const rs = DOUBT_KEYS.map((k, j) => {
      if (r() >= 0.35) return '-';
      const n = ORDER[k].length, top = k === 'F10' ? f10 - 1 : ix[FACT_KEYS.indexOf(k)];
      let v = R(n); if (v === top) v = (v + 1 + R(n - 1)) % n;
      return D36[v];
    });
    await out(ix.map((x) => D36[x]).join('') + D36[f10] + ':' + rs.join('') + '\n');
  }
} else if (cmd === 'eval') {
  let n = 0;
  const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of rl) { if (!line) continue; await out(evalLine(line) + '\n'); n++; }
  process.stderr.write(`js: answers=${n} throws=${throws} unexpected=${unexpected}\n`);
  process.stderr.write(`js: audit doubt-rule nudges=${audit.nudge}: top reading nudges ${audit.nudgeTop}, only another top/runner-up reading nudges ${audit.nudgeOtherReading}, NO reading nudges ${audit.nudgeNoReading}${audit.examples.length ? ` e.g. ${audit.examples.join(' ')}` : ''}\n`);
} else { process.stderr.write('usage: doubt-js.mjs gen N SEED | eval\n'); process.exit(2); }
await flushOut();
