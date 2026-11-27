#!/usr/bin/env node
// spot.mjs — an independent anchor for diff/run-diff.sh (law-lean).
//
// The byte-for-byte comparison checks that the Lean and JS enumerators print the same stream, but both were written with the
// same fixed order and the same code table, so a shared slip there (wrong loop order, a field mapped the same wrong way on both
// sides) would not show. This script shares no code with either enumerator: it takes the option order from the guide's schema
// FILE (facts-schema.v2.9.4.json, read as JSON, not from enum-js.mjs or lp.LATE_SCHEMAS), decodes input indices with the
// documented formula, calls the real law program itself (read-only), encodes each
// decision with its own encoder written from the README table, and checks the 10 characters at that index in both streams.
//
//   node diff/spot.mjs LEAN_FULL JS_FULL [--n 20000] [--seed 20261125]
//
// Inputs checked: index 0 and the last index, the first and last input of each of the 160 chunks, and N pseudo-random indices
// (mulberry32, fixed seed). Exit 0 when every checked code matches in both streams, 1 otherwise, 2 on a usage / load error.
import { readFileSync, openSync, readSync, closeSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { pathToFileURL, fileURLToPath } from 'node:url';

const LAW = 'v3.33';
const argv = process.argv.slice(2);
const opt = (name, dflt) => { const i = argv.indexOf(name); if (i < 0) return dflt; const v = argv[i + 1]; argv.splice(i, 2); return v; };
const N = Number(opt('--n', '20000')), SEED = Number(opt('--seed', '20261125'));
if (argv.length !== 2 || !Number.isInteger(N) || N < 0 || !Number.isInteger(SEED)) {
  process.stderr.write('usage: spot.mjs LEAN_FULL JS_FULL [--n 20000] [--seed 20261125]\n'); process.exit(2);
}
const [LEAN_FILE, JS_FILE] = argv;

// ------------------------------------------------------------------ the law program and its option tables (read-only)
const LP_DIR = process.env.LAW_PROGRAM_DIR || fileURLToPath(new URL('../../law-program', import.meta.url)); // public edition: the law program of this repository (../law-program)
const LP_FILE = `${LP_DIR}/law-program.mjs`;
const lp = await import(pathToFileURL(LP_FILE).href);
if (lp.LAW_PROGRAM_VERSION !== 'law-program-1.18') { process.stderr.write(`spot: refused, law program ${lp.LAW_PROGRAM_VERSION}\n`); process.exit(2); }
const schemaFile = fileURLToPath(new URL(lp.LATE_MODES[LAW].guide_file, pathToFileURL(LP_FILE)));
const schemaBytes = readFileSync(schemaFile);
const O = Object.fromEntries(JSON.parse(schemaBytes.toString('utf8')).facts.filter((f) => Array.isArray(f.options)).map((f) => [f.id, f.options.map((o) => o.value)]));
const sha = (b) => createHash('sha256').update(b).digest('hex');
console.log(`spot: ${lp.LAW_PROGRAM_VERSION} sha256 ${sha(readFileSync(LP_FILE))}; options from ${schemaFile} sha256 ${sha(schemaBytes)}`);

// the documented order: F1 > F2 > F3 > F5 > F7 > F8 > F9 > F10 > F6a, schema order, F10 "not asked" first
const DIMS = [['F1', O.F1], ['F2', O.F2], ['F3', O.F3], ['F5', O.F5], ['F7', O.F7], ['F8', O.F8], ['F9', O.F9], ['F10', [undefined, ...O.F10]], ['F6a', O.F6a]];
const TOTAL = DIMS.reduce((n, [, vs]) => n * vs.length, 1);
if (TOTAL !== 12640320) { process.stderr.write(`spot: the schema gives ${TOTAL} inputs, not 12,640,320\n`); process.exit(2); }
function factsAt(i) {
  const f = {};
  for (let k = DIMS.length - 1; k >= 0; k--) { const [id, vs] = DIMS[k]; const v = vs[i % vs.length]; if (v !== undefined) f[id] = v; i = Math.floor(i / vs.length); }
  return f;
}

// ------------------------------------------------------------------ an encoder of its own (README "The code of one input")
const B64 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/';
const VL = new Map([['nudge', 'n'], ['no_nudge', 'x'], ['not_judged', 'j'], ['needs_trace', 't'], ['scam_warning', 'w'], ['scam_verify', 'v']]);
const verdictCh = (v, nullable) => (nullable && v === null ? '-' : VL.get(v) ?? '?');
const scopeCh = (s) => (s === null ? '-' : s === 'main_claim' ? 'm' : s === 'incidental_sentence' ? 'i' : '?');
const incCh = (s) => ({ not_applicable: 'a', satisfied: 's', needs_trace: 't' })[s] ?? '?';
const levelCh = (l) => (l === null ? 'u' : Number.isInteger(l) && l >= 0 && l <= 5 ? String(l) : '?');
function encode(d) {
  const t = d.trace;
  let tb = 0;
  for (const [k, w] of [['needed', 1], ['skipped_by_g213', 2], ['exempt', 4], ['unseen_doubt', 8], ['shown_original', 16], ['repsrc', 32]]) {
    if (typeof t?.[k] !== 'boolean') return null;
    if (t[k]) tb += w;
  }
  const FB = { scam: 1, '⑤': 2, '①': 4, '②': 8, '③': 16, '④': 32 };
  let fb = 0;
  for (const id of d.failed) { if (!(id in FB)) return null; fb |= FB[id]; }
  const exc = d.stakes.exception_l5 === true ? 'e' : d.stakes.exception_l5 === false ? '-' : '?';
  return verdictCh(d.verdict) + verdictCh(d.main_fact_verdict) + verdictCh(d.fact_verdict, true) + scopeCh(d.nudge_scope)
    + scopeCh(d.trace_scope) + incCh(d.incidental?.status) + levelCh(d.stakes.level) + exc + B64[tb] + B64[fb];
}

// ------------------------------------------------------------------ the inputs to check
function mulberry32(a) { return () => { a |= 0; a = (a + 0x6D2B79F5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }
const rnd = mulberry32(SEED);
const CHUNK_INPUTS = 79002;
const picks = new Set([0, TOTAL - 1]);
for (let k = 0; k < TOTAL / CHUNK_INPUTS; k++) { picks.add(k * CHUNK_INPUTS); picks.add((k + 1) * CHUNK_INPUTS - 1); }
while (picks.size < N + 2 + 2 * (TOTAL / CHUNK_INPUTS)) picks.add(Math.floor(rnd() * TOTAL));
const idxs = [...picks].sort((a, b) => a - b);

// ------------------------------------------------------------------ check both streams
const fds = [['lean', openSync(LEAN_FILE, 'r')], ['js', openSync(JS_FILE, 'r')]];
const buf = Buffer.alloc(10);
const seen = { F1: new Set(), F2: new Set(), F3: new Set(), F5: new Set(), F6a: new Set(), F7: new Set(), F8: new Set(), F9: new Set(), F10: new Set() };
let checked = 0, encodeFail = 0, throws = 0;
const miss = { lean: 0, js: 0 }, examples = [];
for (const i of idxs) {
  const f = factsAt(i);
  for (const [id, s] of Object.entries(seen)) s.add(f[id] ?? '(not asked)');
  let d;
  try { d = lp.decide(f, { law: LAW }); } catch (e) { throws++; if (examples.length < 10) examples.push(`input ${i} ${JSON.stringify(f)}: decide threw ${String(e.message).slice(0, 120)}`); continue; }
  const want = encode(d);
  if (want === null || want.includes('?')) { encodeFail++; if (examples.length < 10) examples.push(`input ${i} ${JSON.stringify(f)}: decision outside the code table`); continue; }
  const off = Math.floor(i / 19) * 191 + (i % 19) * 10;
  for (const [name, fd] of fds) {
    const n = readSync(fd, buf, 0, 10, off);
    const got = buf.toString('latin1', 0, n);
    if (got !== want) { miss[name]++; if (examples.length < 10) examples.push(`input ${i} ${JSON.stringify(f)}: ${name} stream ${JSON.stringify(got)}, law program ${want}`); }
  }
  checked++;
}
for (const [, fd] of fds) closeSync(fd);
const coverage = Object.entries(seen).map(([id, s]) => `${id} ${s.size}/${(id === 'F10' ? O.F10.length + 1 : O[id].length)}`).join(' ');
console.log(`spot: ${idxs.length} inputs (seed ${SEED}: index 0, the last index, first and last input of every chunk, ${N} random); value coverage ${coverage}`);
console.log(`spot: decided ${checked}, decide throws ${throws}, outside the code table ${encodeFail}; mismatches lean ${miss.lean}, js ${miss.js}`);
for (const e of examples) console.log(`  ${e}`);
const ok = throws === 0 && encodeFail === 0 && miss.lean === 0 && miss.js === 0 && checked === idxs.length;
console.log(`spot: ${ok ? 'PASS (both streams match the law program at every checked index)' : 'FAIL'}`);
process.exitCode = ok ? 0 : 1;
