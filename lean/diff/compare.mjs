#!/usr/bin/env node
// compare.mjs — the comparison step of diff/run-diff.sh (law-lean).
//
// Compares two outputs of the enumerators (`lake exe enumerate` and `node diff/enum-js.mjs`) over the whole single-claim
// space in the fixed order (README "Comparing with the JS law program"): 665,280 rows of 19 inputs each, every input one
// 10-character code (--fields full) or one verdict letter (--fields verdict), each row ending in "\n".
// Pure file comparison: this script does not load the law program and does not use the Lean code; the only things it shares
// with the enumerators are the fixed order (sizes below) and the code alphabet (README table).
//
//   node diff/compare.mjs streams --fields full|verdict LEAN JS [--chunks-out FILE] [--first N] [--lean-bin BIN --js-enum MJS]
//       Total count, SHA-256 of each stream, format check of every input, verdict recount, per-chunk SHA-256 (chunk = one
//       (F1, F2, F3) block = 4,158 rows = 79,002 inputs; 160 chunks), and on a mismatch the number of differing inputs and the
//       first N (default 20). With --lean-bin and --js-enum the first N are looked up with `--at` on both enumerators (fact
//       values as JSON; synthetic inputs, no post text exists) and printed with both codes and both verdicts.
//       Exit 0 identical and well-formed, 1 different or malformed, 2 usage or I/O error.
//   node diff/compare.mjs project FULL VERDICT
//       Checks that a --fields verdict stream is the first character of every code of a --fields full stream (same side).
//   node diff/compare.mjs selftest FULL TMPDIR [--lean-bin BIN --js-enum MJS]
//       Copies FULL to TMPDIR, changes 25 chosen inputs (one character each, every code position used), runs the stream
//       comparison of FULL against the copy and checks that it finds exactly those 25, the first 20 in order, in the right
//       chunks; deletes the copy. Exit 0 pass, 1 fail.
import { openSync, readSync, closeSync, fstatSync, copyFileSync, writeFileSync, unlinkSync, writeSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { join } from 'node:path';

// ------------------------------------------------------------------ the fixed order (sizes only) and the code alphabet
const DIMS = [['F1', 4], ['F2', 8], ['F3', 5], ['F5', 3], ['F7', 11], ['F8', 6], ['F9', 3], ['F10', 7], ['F6a', 19]];
const TOTAL = DIMS.reduce((n, [, k]) => n * k, 1); // 12,640,320
const PER_ROW = 19; // F6a values per row
const ROWS = TOTAL / PER_ROW; // 665,280
const CHUNK_ROWS = 3 * 11 * 6 * 3 * 7; // F5 F7 F8 F9 F10: one (F1, F2, F3) block = 4,158 rows
const CHUNKS = ROWS / CHUNK_ROWS; // 160
const CHUNK_INPUTS = CHUNK_ROWS * PER_ROW; // 79,002
const B64 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/';
const POS = ['nxjtwv', 'nxjtwv', 'nxjtwv-', 'mi-', 'mi-', 'ast', '012345u', 'e-', B64, B64];
const FIELD = ['verdict', 'main_fact_verdict', 'fact_verdict', 'nudge_scope', 'trace_scope', 'incidental.status', 'stakes.level',
  'stakes.exception_l5', 'trace flags', 'failed'];
const VERDICT = { n: 'nudge', x: 'no_nudge', j: 'not_judged', t: 'needs_trace', w: 'scam_warning', v: 'scam_verify' };
const VORDER = ['n', 'x', 'j', 't', 'w', 'v']; // order of the enumerators' summary line
const NL = 10;

const widthOf = (fields) => (fields === 'full' ? 10 : 1);
const rowBytesOf = (w) => PER_ROW * w + 1;
const allowedTables = (w) => POS.slice(0, w).map((s) => { const t = new Uint8Array(256); for (const c of s) t[c.charCodeAt(0)] = 1; return t; });
/** positions of input index i in the fixed order: { F1: 0..3, ..., F6a: 0..18 } */
function positionsOf(i) {
  const p = {};
  for (let k = DIMS.length - 1; k >= 0; k--) { const [id, n] = DIMS[k]; p[id] = i % n; i = Math.floor(i / n); }
  return p;
}
const chunkLabel = (k) => { const p = positionsOf(k * CHUNK_INPUTS); return `F1#${p.F1} F2#${p.F2} F3#${p.F3}`; };
const verdictName = (code) => VERDICT[code?.[0]] ?? `?(${JSON.stringify(code?.[0] ?? '')})`;

function readFull(fd, buf, len, pos) {
  let n = 0;
  while (n < len) { const r = readSync(fd, buf, n, len - n, pos + n); if (r === 0) break; n += r; }
  return n;
}

// ------------------------------------------------------------------ one side of the comparison
function openSide(name, path, w) {
  const fd = openSync(path, 'r');
  return { name, path, fd, size: fstatSync(fd).size, hash: createHash('sha256'), rows: 0, formatErrors: 0, firstFormatError: null,
    counts: Object.fromEntries(VORDER.map((c) => [c, 0])), chunkSha: [], allowed: allowedTables(w), trailing: 0 };
}
/** format check + verdict recount of one chunk buffer (rows starting at row `row0`) */
function scan(side, buf, row0, w) {
  const rb = rowBytesOf(w);
  const full = Math.floor(buf.length / rb);
  const bad = (row, col, what) => { side.formatErrors++; if (!side.firstFormatError) side.firstFormatError = `row ${row0 + row}${col === null ? '' : ` input ${(row0 + row) * PER_ROW + col}`}: ${what}`; };
  for (let r = 0; r < full; r++) {
    const o = r * rb;
    if (buf[o + rb - 1] !== NL) bad(r, null, 'no newline at the end of the row');
    for (let j = 0; j < PER_ROW; j++) {
      const q = o + j * w;
      let ok = true;
      for (let p = 0; p < w; p++) if (!side.allowed[p][buf[q + p]]) { ok = false; break; }
      if (!ok) { bad(r, j, `code ${JSON.stringify(buf.toString('latin1', q, q + w))} outside the alphabet`); continue; }
      const c = String.fromCharCode(buf[q]);
      side.counts[c]++;
    }
    side.rows++;
  }
  if (buf.length % rb) bad(full, null, `stream ends inside a row (${buf.length % rb} bytes)`);
}

/** The stream comparison. Returns a result object; prints nothing. */
function compareStreams(leanPath, jsPath, fields, firstN = 20) {
  const w = widthOf(fields), rb = rowBytesOf(w), chunkBytes = CHUNK_ROWS * rb;
  const A = openSide('lean', leanPath, w), B = openSide('js', jsPath, w);
  const bufA = Buffer.allocUnsafe(chunkBytes), bufB = Buffer.allocUnsafe(chunkBytes);
  const chunks = [];
  let diffInputs = 0;
  const first = [], byVerdict = new Map(), byPos = new Array(w).fill(0);
  for (let k = 0; k < CHUNKS; k++) {
    const nA = readFull(A.fd, bufA, chunkBytes, k * chunkBytes), nB = readFull(B.fd, bufB, chunkBytes, k * chunkBytes);
    const a = bufA.subarray(0, nA), b = bufB.subarray(0, nB);
    A.hash.update(a); B.hash.update(b);
    const shaA = createHash('sha256').update(a).digest('hex'), shaB = createHash('sha256').update(b).digest('hex');
    scan(A, a, k * CHUNK_ROWS, w); scan(B, b, k * CHUNK_ROWS, w);
    let nDiff = 0;
    if (!a.equals(b)) {
      for (let r = 0; r < CHUNK_ROWS; r++) {
        const o = r * rb;
        const ra = a.subarray(Math.min(o, nA), Math.min(o + rb, nA)), rbuf = b.subarray(Math.min(o, nB), Math.min(o + rb, nB));
        if (ra.equals(rbuf)) continue;
        for (let j = 0; j < PER_ROW; j++) {
          const q = o + j * w;
          const ca = a.toString('latin1', Math.min(q, nA), Math.min(q + w, nA)), cb = b.toString('latin1', Math.min(q, nB), Math.min(q + w, nB));
          if (ca === cb) continue;
          nDiff++;
          const vp = `${verdictName(ca)} -> ${verdictName(cb)}`;
          byVerdict.set(vp, (byVerdict.get(vp) ?? 0) + 1);
          for (let p = 0; p < w; p++) if (ca[p] !== cb[p]) byPos[p]++;
          if (first.length < firstN) first.push({ index: (k * CHUNK_ROWS + r) * PER_ROW + j, lean: ca, js: cb });
        }
        // a differing newline byte alone is a format error (counted by scan), not a differing input
      }
    }
    diffInputs += nDiff;
    chunks.push({ k, label: chunkLabel(k), firstInput: k * CHUNK_INPUTS, lastInput: (k + 1) * CHUNK_INPUTS - 1, shaA, shaB,
      same: shaA === shaB && nA === nB, nDiff });
  }
  // bytes past the expected end
  for (const S of [A, B]) {
    let pos = CHUNKS * chunkBytes;
    for (;;) { const n = readFull(S.fd, bufA, chunkBytes, pos); if (!n) break; S.hash.update(bufA.subarray(0, n)); S.trailing += n; pos += n; }
    if (S.trailing) { S.formatErrors++; S.firstFormatError ??= `${S.trailing} bytes past the expected end`; }
    closeSync(S.fd);
  }
  const sides = [A, B].map((S) => ({ name: S.name, path: S.path, size: S.size, sha256: S.hash.digest('hex'), rows: S.rows,
    inputs: Object.values(S.counts).reduce((x, y) => x + y, 0), counts: S.counts, formatErrors: S.formatErrors,
    firstFormatError: S.firstFormatError, trailing: S.trailing }));
  const identical = sides[0].sha256 === sides[1].sha256 && sides[0].size === sides[1].size;
  const wellFormed = sides.every((s) => s.formatErrors === 0 && s.size === ROWS * rb && s.rows === ROWS && s.inputs === TOTAL);
  return { fields, width: w, expected: { bytes: ROWS * rb, rows: ROWS, inputs: TOTAL }, sides, chunks, diffInputs, first,
    byVerdict: [...byVerdict].sort((x, y) => y[1] - x[1]), byPos, identical, wellFormed, ok: identical && wellFormed && diffInputs === 0 };
}

const summaryLine = (s) => `summary inputs=${s.inputs} rows=${s.rows} ${VORDER.map((c) => `${VERDICT[c]}=${s.counts[c]}`).join(' ')}`;

function printResult(R, out = console.log) {
  out(`compare --fields ${R.fields}: expected bytes=${R.expected.bytes} rows=${R.expected.rows} inputs=${R.expected.inputs}`);
  for (const s of R.sides) {
    out(`  ${s.name.padEnd(4)} bytes=${s.size} rows=${s.rows} inputs=${s.inputs} sha256=${s.sha256} format_errors=${s.formatErrors}`
      + (s.firstFormatError ? ` (first: ${s.firstFormatError})` : ''));
    out(`  ${s.name.padEnd(4)} recount: ${summaryLine(s)}`);
  }
  const nSame = R.chunks.filter((c) => c.same).length;
  out(`  chunks: ${R.chunks.length} of ${CHUNK_ROWS} rows (${CHUNK_INPUTS} inputs, one F1·F2·F3 block each): identical ${nSame}, differing ${R.chunks.length - nSame}`);
  const lst = createHash('sha256').update(R.chunks.map((c) => c.shaA).join('\n')).digest('hex');
  const lstB = createHash('sha256').update(R.chunks.map((c) => c.shaB).join('\n')).digest('hex');
  out(`  chunk-hash list sha256: lean ${lst}  js ${lstB}`);
  for (const c of R.chunks.filter((c) => !c.same)) {
    out(`  DIFF chunk ${String(c.k).padStart(3)} (${c.label}, inputs ${c.firstInput}..${c.lastInput}): ${c.nDiff} differing inputs; lean ${c.shaA.slice(0, 16)}… js ${c.shaB.slice(0, 16)}…`);
  }
  if (R.ok) out(`  RESULT: IDENTICAL (${R.expected.inputs} inputs, sha256 ${R.sides[0].sha256})`);
  else {
    out(`  RESULT: ${R.identical ? 'IDENTICAL BUT MALFORMED' : 'DIFFERENT'}: ${R.diffInputs} differing inputs in ${R.chunks.filter((c) => !c.same).length} chunks`
      + (R.wellFormed ? '' : '; format/count check failed (see format_errors and counts above)'));
    if (R.diffInputs) {
      out(`  differing inputs by verdict (lean -> js): ${R.byVerdict.map(([k, n]) => `${k} ${n}`).join('; ')}`);
      out(`  differing inputs by code position: ${R.byPos.map((n, p) => (n ? `${p + 1} ${FIELD[p]} ${n}` : null)).filter(Boolean).join('; ')}`);
    }
    if (R.first.length) out(`  first differing inputs (${R.first.length}): ${R.first.map((d) => d.index).join(',')}`);
  }
}
function writeChunks(R, file) {
  const head = 'chunk\tblock\tfirst_input\tlast_input\tlean_sha256\tjs_sha256\tstatus\tdiffering_inputs\n';
  writeFileSync(file, head + R.chunks.map((c) => [c.k, c.label, c.firstInput, c.lastInput, c.shaA, c.shaB, c.same ? 'same' : 'DIFF', c.nDiff].join('\t')).join('\n') + '\n');
}

// ------------------------------------------------------------------ details of differing inputs (--at on both sides)
const canon = (o) => JSON.stringify(Object.keys(o).sort().map((k) => [k, o[k]]));
function lookupAt(cmd, args, idxs) {
  const txt = execFileSync(cmd, [...args, '--at', idxs.join(',')], { encoding: 'utf8', maxBuffer: 1 << 26, stdio: ['ignore', 'pipe', 'pipe'] });
  const m = new Map();
  for (const line of txt.split('\n')) {
    const x = /^(\d+) (\{.*\}) (\S{10})(?: (.*))?$/.exec(line);
    if (x) m.set(Number(x[1]), { facts: JSON.parse(x[2]), code: x[3], err: x[4] ?? null });
  }
  return m;
}
function printDetails(R, leanBin, jsEnum, nShow = R.first.length, out = console.log) {
  if (!R.first.length) return;
  const idxs = R.first.slice(0, nShow).map((d) => d.index);
  let L, J;
  try { L = lookupAt(leanBin, [], idxs); J = lookupAt(process.execPath, [jsEnum], idxs); } catch (e) { out(`  (--at lookup failed: ${String(e.message).slice(0, 300)})`); return; }
  out(`  details of the first ${idxs.length} differing inputs (facts from --at on both sides; synthetic inputs):`);
  R.first.slice(0, nShow).forEach((d, n) => {
    const l = L.get(d.index), j = J.get(d.index);
    const factsAgree = l && j && canon(l.facts) === canon(j.facts);
    out(`  #${n + 1} input ${d.index}  facts ${JSON.stringify(j?.facts ?? l?.facts ?? null)}${factsAgree ? '' : '  (FACTS DIFFER between --at lookups: lean ' + JSON.stringify(l?.facts ?? null) + ')'}`);
    const fl = (stream, at) => `stream ${JSON.stringify(stream)} verdict=${verdictName(stream)}; --at ${at ? at.code : 'n/a'} verdict=${at ? verdictName(at.code) : 'n/a'}${at?.err ? ` error: ${at.err}` : ''}`;
    out(`      lean: ${fl(d.lean, l)}`);
    out(`      js:   ${fl(d.js, j)}`);
    const a = R.width === 10 ? d.lean : l?.code ?? '', b = R.width === 10 ? d.js : j?.code ?? '';
    const pos = [];
    for (let p = 0; p < 10; p++) if (a[p] !== b[p]) pos.push(`${p + 1} ${FIELD[p]} (${a[p] ?? '∅'} vs ${b[p] ?? '∅'})`);
    out(`      differing positions: ${pos.length ? pos.join('; ') : 'none in the full codes (verdict-only stream differs)'}`);
  });
}

// ------------------------------------------------------------------ project: verdict stream = first character of the full stream
function project(fullPath, verdictPath) {
  const fF = openSync(fullPath, 'r'), fV = openSync(verdictPath, 'r');
  const rbF = rowBytesOf(10), rbV = rowBytesOf(1);
  const bF = Buffer.allocUnsafe(CHUNK_ROWS * rbF), bV = Buffer.allocUnsafe(CHUNK_ROWS * rbV);
  let bad = 0, firstBad = null;
  for (let k = 0; k < CHUNKS; k++) {
    const nF = readFull(fF, bF, bF.length, k * bF.length), nV = readFull(fV, bV, bV.length, k * bV.length);
    if (nF !== bF.length || nV !== bV.length) { bad++; firstBad ??= `chunk ${k}: short read (${nF}, ${nV})`; continue; }
    for (let r = 0; r < CHUNK_ROWS; r++) {
      for (let j = 0; j < PER_ROW; j++) if (bV[r * rbV + j] !== bF[r * rbF + j * 10]) { bad++; firstBad ??= `input ${(k * CHUNK_ROWS + r) * PER_ROW + j}`; }
      if (bV[r * rbV + PER_ROW] !== NL) { bad++; firstBad ??= `row ${k * CHUNK_ROWS + r}: no newline`; }
    }
  }
  const sizes = [fstatSync(fF).size, fstatSync(fV).size];
  closeSync(fF); closeSync(fV);
  if (sizes[0] !== ROWS * rbF || sizes[1] !== ROWS * rbV) { bad++; firstBad ??= `sizes ${sizes.join(', ')}`; }
  return { bad, firstBad };
}

// ------------------------------------------------------------------ selftest: does the comparison find planted differences?
function selftest(fullPath, tmp, leanBin, jsEnum) {
  const copy = join(tmp, 'selftest-mutated.txt');
  copyFileSync(fullPath, copy);
  // 25 inputs: both ends, two in one row, two in one chunk, the rest spread over the space; position p = n mod 10
  const picks = [0, TOTAL - 1, 19, 20, 5 * CHUNK_INPUTS + 7, 5 * CHUNK_INPUTS + 70000];
  for (let n = 0; picks.length < 25; n++) picks.push((n * 505247 + 1234567) % TOTAL);
  const uniq = [...new Set(picks)];
  if (uniq.length !== 25) throw new Error('selftest picks not unique');
  const fd = openSync(copy, 'r+');
  const rb = rowBytesOf(10), one = Buffer.alloc(1);
  uniq.forEach((i, n) => {
    const p = n % 10, off = Math.floor(i / PER_ROW) * rb + (i % PER_ROW) * 10 + p;
    readSync(fd, one, 0, 1, off);
    const alpha = POS[p], c = String.fromCharCode(one[0]);
    const repl = alpha[(alpha.indexOf(c) + 1) % alpha.length]; // another valid character at this position
    writeSync(fd, Buffer.from(repl, 'latin1'), 0, 1, off);
  });
  closeSync(fd);
  const R = compareStreams(fullPath, copy, 'full', 20);
  unlinkSync(copy);
  const sorted = [...uniq].sort((x, y) => x - y);
  const wantChunks = [...new Set(sorted.map((i) => Math.floor(i / CHUNK_INPUTS)))];
  const gotChunks = R.chunks.filter((c) => !c.same).map((c) => c.k);
  const checks = [
    ['finds 25 differing inputs', R.diffInputs === 25],
    ['reports the first 20 in index order', JSON.stringify(R.first.map((d) => d.index)) === JSON.stringify(sorted.slice(0, 20))],
    ['flags exactly the chunks that hold them', JSON.stringify(gotChunks) === JSON.stringify(wantChunks)],
    ['stream hashes differ', R.sides[0].sha256 !== R.sides[1].sha256],
    ['both sides still well-formed', R.wellFormed],
    ['result is not IDENTICAL', !R.ok],
  ];
  console.log(`selftest: planted 25 one-character changes (code positions 1-10) in a copy of ${fullPath}`);
  console.log(`  compare found ${R.diffInputs} differing inputs in chunks ${gotChunks.join(',')}; first: ${R.first.slice(0, 5).map((d) => `${d.index} ${d.lean}->${d.js}`).join(', ')} …`);
  if (leanBin && jsEnum) printDetails(R, leanBin, jsEnum, 3);
  for (const [what, ok] of checks) console.log(`  ${ok ? 'pass' : 'FAIL'}: ${what}`);
  return checks.every(([, ok]) => ok);
}

// ------------------------------------------------------------------ CLI
function main(argv) {
  const opt = (name) => { const i = argv.indexOf(name); if (i < 0) return null; const v = argv[i + 1]; argv.splice(i, 2); return v; };
  const sub = argv.shift();
  const leanBin = opt('--lean-bin'), jsEnum = opt('--js-enum');
  if (sub === 'streams') {
    const fields = opt('--fields') ?? 'full', chunksOut = opt('--chunks-out'), firstN = Number(opt('--first') ?? 20);
    if (!['full', 'verdict'].includes(fields) || argv.length !== 2 || !(firstN >= 0)) return usage();
    const R = compareStreams(argv[0], argv[1], fields, firstN);
    printResult(R);
    if (chunksOut) writeChunks(R, chunksOut);
    if (!R.ok && leanBin && jsEnum) printDetails(R, leanBin, jsEnum);
    return R.ok ? 0 : 1;
  }
  if (sub === 'project') {
    if (argv.length !== 2) return usage();
    const { bad, firstBad } = project(argv[0], argv[1]);
    console.log(`project ${argv[1]} vs first characters of ${argv[0]}: ${bad === 0 ? 'consistent' : `INCONSISTENT (${bad}; first ${firstBad})`}`);
    return bad === 0 ? 0 : 1;
  }
  if (sub === 'selftest') {
    if (argv.length !== 2) return usage();
    return selftest(argv[0], argv[1], leanBin, jsEnum) ? 0 : 1;
  }
  return usage();
}
function usage() {
  process.stderr.write('usage: compare.mjs streams --fields full|verdict LEAN JS [--chunks-out FILE] [--first N] [--lean-bin BIN --js-enum MJS]\n'
    + '       compare.mjs project FULL VERDICT\n       compare.mjs selftest FULL TMPDIR [--lean-bin BIN --js-enum MJS]\n');
  return 2;
}
try { process.exitCode = main(process.argv.slice(2)); } catch (e) { process.stderr.write(`compare.mjs: ${e.stack ?? e}\n`); process.exitCode = 2; }
