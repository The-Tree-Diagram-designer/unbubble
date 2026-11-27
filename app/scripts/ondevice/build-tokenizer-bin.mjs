// Compact on-device form of the mmBERT-small tokenizer (jhu-clsp/mmBERT-small tokenizer.json, Gemma-2 BPE, MIT licence)
// for freetier/text/MmBertTokenizer.kt. Only what ENCODING needs is kept: single-code-point token ids, the 256 byte-fallback
// ids, the merges (rank order, as left id / right id / result id) and the added tokens. Token strings are not kept (no
// decoding on device), so the file is ~7 MB instead of 17.5 MB and loads without JSON parsing.
//   node build-tokenizer-bin.mjs <tokenizer.json> <out.bin>
// Refuses any tokenizer.json whose pipeline differs from the one MmBertTokenizer.kt implements (see EXPECTED below).
// Format (little-endian int32 unless noted): "CFTK" magic, version (1), sha256 of the source tokenizer.json (32 bytes),
// vocabSize, unkId (-1 none), fuseUnk (0/1), byteFallback (0/1), byteIds[256] (-1 when absent),
// nSingle, then nSingle (codePoint, id) pairs sorted by code point,
// nMerges, left[nMerges], right[nMerges], result[nMerges]   (index = rank; a later duplicate pair overrides, as in tokenizers)
// nAdded, then per added token: id, utf8 byte length, utf8 bytes (all non-normalized, no strip / single-word options).
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';

const [src, dst] = process.argv.slice(2);
if (!src || !dst) { console.error('usage: node build-tokenizer-bin.mjs <tokenizer.json> <out.bin>'); process.exit(2); }
const raw = readFileSync(src);
const t = JSON.parse(raw.toString('utf8'));
const fail = (m) => { console.error('unsupported tokenizer.json: ' + m); process.exit(1); };

const EXPECTED = {
  normalizer: { type: 'Replace', pattern: { String: ' ' }, content: '▁' },
  pre_tokenizer: { type: 'Metaspace', replacement: '▁', add_prefix_space: true }, // legacy form = prepend_scheme always, split true
};
for (const k of Object.keys(EXPECTED)) if (JSON.stringify(t[k]) !== JSON.stringify(EXPECTED[k])) fail(`${k} = ${JSON.stringify(t[k])}`);
const m = t.model;
if (m.type !== 'BPE' || m.dropout != null || m.continuing_subword_prefix != null || m.end_of_word_suffix != null || m.ignore_merges) fail('model options');
const vocab = m.vocab;
const ids = Object.values(vocab);
const vocabSize = ids.reduce((a, b) => Math.max(a, b), -1) + 1;
if (vocabSize > (1 << 18)) fail('vocab larger than 2^18 (merge keys pack two ids into 36 bits)');
for (const a of t.added_tokens) {
  if (a.normalized || a.lstrip || a.rstrip || a.single_word) fail('added token options ' + JSON.stringify(a));
  if (vocab[a.content] !== a.id) fail('added token not in the model vocab ' + a.content);
}

const singles = [];
for (const [k, id] of Object.entries(vocab)) { const cps = [...k]; if (cps.length === 1) singles.push([cps[0].codePointAt(0), id]); }
singles.sort((a, b) => a[0] - b[0]);
const byteIds = Array.from({ length: 256 }, (_, b) => vocab[`<0x${b.toString(16).toUpperCase().padStart(2, '0')}>`] ?? -1);
const merges = m.merges.map((s) => {
  const p = Array.isArray(s) ? s : (() => { const i = s.indexOf(' '); if (i < 0 || s.indexOf(' ', i + 1) >= 0) fail('merge ' + s); return [s.slice(0, i), s.slice(i + 1)]; })();
  const l = vocab[p[0]], r = vocab[p[1]], res = vocab[p[0] + p[1]];
  if (l === undefined || r === undefined || res === undefined) fail('merge with a token outside the vocab ' + JSON.stringify(p));
  return [l, r, res];
});
const added = t.added_tokens.map((a) => ({ id: a.id, bytes: Buffer.from(a.content, 'utf8') }));

const size = 4 + 4 + 32 + 4 * 4 + 256 * 4 + 4 + singles.length * 8 + 4 + merges.length * 12 + 4 + added.reduce((s, a) => s + 8 + a.bytes.length, 0);
const buf = Buffer.alloc(size);
let o = 0;
const i32 = (v) => { buf.writeInt32LE(v, o); o += 4; };
buf.write('CFTK', 0, 'ascii'); o = 4;
i32(1);
createHash('sha256').update(raw).digest().copy(buf, o); o += 32;
i32(vocabSize); i32(m.unk_token != null ? vocab[m.unk_token] : -1); i32(m.fuse_unk ? 1 : 0); i32(m.byte_fallback ? 1 : 0);
for (const b of byteIds) i32(b);
i32(singles.length); for (const [cp, id] of singles) { i32(cp); i32(id); }
i32(merges.length);
for (const x of merges) i32(x[0]);
for (const x of merges) i32(x[1]);
for (const x of merges) i32(x[2]);
i32(added.length); for (const a of added) { i32(a.id); i32(a.bytes.length); a.bytes.copy(buf, o); o += a.bytes.length; }
if (o !== size) fail('size mismatch');
writeFileSync(dst, buf);
console.log(`wrote ${dst}: ${size} bytes; vocab ${vocabSize}, single ${singles.length}, merges ${merges.length}, added ${added.length}, byte ids ${byteIds.filter((x) => x >= 0).length}/256; source sha256 ${createHash('sha256').update(raw).digest('hex')}`);
