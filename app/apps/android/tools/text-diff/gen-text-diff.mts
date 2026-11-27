// Differential corpus for the Kotlin port of packages/risk-core/src/text (dev tool, not shipped; all data fake/generated).
// Runs the TypeScript reference read-only and writes inputs + reference outputs for TextDifferentialTest.
// Usage (repo root): node_modules/.bin/tsx apps/android/tools/text-diff/gen-text-diff.mts . apps/android/app/build/cf-text-diff/text-diff.json [cases]
import { mkdirSync, readFileSync, writeFileSync, existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { pathToFileURL } from 'node:url';

const [repo, outFile, nArg] = process.argv.slice(2);
const T = await import(pathToFileURL(join(repo, 'packages/risk-core/src/text/index.ts')).href);
const PROBES = await import(pathToFileURL(join(repo, 'packages/risk-core/src/text/claim-likeness-probes.ts')).href);
const N = Number(nArg ?? 20000);

let seed = 0x9e3779b9;
function rnd(): number {
  seed |= 0;
  seed = (seed + 0x6d2b79f5) | 0;
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
const pick = <T,>(a: readonly T[]): T => a[Math.floor(rnd() * a.length)] as T;
const digits = (n: number) => Array.from({ length: n }, () => String(Math.floor(rnd() * 10))).join('');
const alnum = (n: number) => Array.from({ length: n }, () => pick('ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz0123456789'.split(''))).join('');

const KEYWORDS = [
  'code', 'Code is ', 'code: ', 'Your verification code is ', 'OTP ', '2FA code: ', 'passcode ', '验证码', '验证码：', '验 证 码', '驗證碼', '动态码 ',
  'password: ', 'Password is ', 'pw-', 'pwd->', 'P/W: ', 'PIN ', 'PIN: ', '密码', '密 码：', '支付密码是', 'api key: ', 'Bearer ', 'private key: ',
  'account ', 'Account number: ', 'acct #', 'card ending in ', 'Card number ', '卡号', '尾号', '账户', '帳戶：', 'QQ号', 'Routing number ',
  'balance ', 'Available balance: ', '余额', '可用余额 ', '账户余额为', 'available ', 'IBAN ', 'iban ', 'SSN ', 'social security ', '身份证号', '身份证号：',
  'passport no. ', 'ID number ', '身分證字號 ', 'call ', 'Call ', 'phone ', '电话', '手机', '微信', 'WhatsApp ', 'tel ', 'seed phrase: ', 'recovery phrase ',
  '助记词：', 'CVV ', '安全码：', 'https://example.com/reset/', 'https://example.com/a?token=', '&api-key=', '?code=', '#access_token=', 'www.example.com/',
  'https://admin:', '@', ' @ ', '[at]', '(at)', '0x', '0X', 'bc1', 'T', '1', '3', '+1 ', '+44 ', '+86 ', '0086 ', '(555) ', '555-', '138 ', '09', '(02) ',
  '010-', 'x204', ' ext. ', 'version ', 'v', '版本', 'Enter ', 'Use ', '请输入', 'promo code ', 'Send ', '转账', 'is your code', '是您的验证码', ' is your login code',
  'Expiry ', 'Cardholder ', 'Confirm transfer ', 'Recent transactions', '转账成功 ', '收款人', 'Enter your app PIN', '请输入6位交易密码', '••••', '○○○○○○', '****',
];
const VALUES = [
  () => digits(1 + Math.floor(rnd() * 20)), () => '4111 1111 1111 1111', () => '4111-1111-1111-1111', () => '4111.1111.1111.1111', () => '5555555555554444',
  () => '482913', () => '482 913', () => '4 8 2 9 1 3', () => '4829', () => 'A7K9Q2', () => '6222 0000 0000 0000', () => '11010519491231002X',
  () => '110105-19491231-002X', () => '110105491231002', () => 'GB82 WEST 1234 5698 7654 32', () => 'GB82-WEST-1234-5698-7654-32', () => 'DE89370400440532013000',
  () => '203.0.113.5', () => '1.2.3.4', () => '10.0.0.1234', () => '$500', () => '$2,500.00', () => '¥8,888.00', () => '5000元', () => '8,888.00元', () => '24 hours',
  () => '10 minutes', () => '2026', () => '2026-10-15', () => '12/28', () => '10:30', () => '123-45-6789', () => '987654321', () => '555-555-0123', () => '13800000000',
  () => '0912 345 678', () => '2345-6789', () => 'jane.doe@example.com', () => 'josé@exämple.com', () => 'example.com', () => 'hunter2-FAKE', () => 'Fake#Pass2026',
  () => '0x1234567890abcdef1234567890abcdef12345678', () => 'bc1qtestfaketestfaketestfaketestfake0000', () => '1FakeBtcAddressForTestsXyz12345678',
  () => 'TFakeTronAddressForTestsXyz1234567', () => '550e8400-e29b-41d4-a716-446655440000', () => 'FAKE0TOKEN0123456789abcdefXYZ', () => alnum(4 + Math.floor(rnd() * 40)),
  () => '1. apple 2. banana 3. cherry 4. delta 5. eagle 6. falcon 7. grape 8. hotel 9. india 10. juliet 11. kilo 12. lima',
  () => 'apple banana cherry delta eagle falcon grape hotel india juliet kilo lima', () => '-4.50', () => '+3,000.00', () => '10/12', () => '****1234', () => '•• 5678',
];
const SEPS = [' ', ' ', ' ', '\n', ', ', '、', '.', '. ', '!', '?', '。', ':', '：', '-', '/', '=', '#', '->', ' is ', '是', '为', ' - ', '\r\n', '\t', '', '', ')', '(', '"', '「', '」'];
const WORDS = ['apple', 'banana', 'your', 'the', 'Send', 'now', '转账', '立即', 'Example', 'Bank', 'to', 'verify', 'and', 'or', '和', 'Like', 'Share', '3h', '点赞', '1.2万', 'Dr.', 'U.S.', 'J.', 'etc.', '马上', '今天'];
const TRICKY = [
  '\u200B', '\u00A0', '\u3000', '٤٨٢٩١٣', '४८२', '๔๘๒', '4\u03328\u03322\u0332', '5\u20E35\u20E3', 'Раssword', 'соdе', 'Код', '😂', '🫠', '𠀀', '\uD83D', '\uDE00', '\u{E0020}', '\uFFF9',
  'Ｈｅｌｌｏ', '１２３', '…', '—', '–', '−', 'ſ', 'İ', 'ß', '×', '\u0085', '\u2028', '\u00AD', '\u202E', '\u0007', '\u007F', '①', '™', '½', '\uFE0F', 'é', 'ǅ', 'Σ',
];

function fragment(): string {
  const r = rnd();
  if (r < 0.3) return pick(KEYWORDS);
  if (r < 0.6) return pick(VALUES)();
  if (r < 0.8) return pick(SEPS);
  if (r < 0.92) return pick(WORDS);
  return pick(TRICKY);
}

const SOUP = '0123456789     --..,@:#/*xX•aAbBcCpPiInN验证码密卡号余额\n';
function soup(): string {
  const n = 3 + Math.floor(rnd() * 70);
  let s = '';
  for (let i = 0; i < n; i++) s += SOUP.charAt(Math.floor(rnd() * SOUP.length));
  return s;
}

const inputs: string[] = [];
const vectors = JSON.parse(readFileSync(join(repo, 'packages/contracts/vectors/redaction.v1.json'), 'utf8'));
for (const c of vectors.cases) inputs.push(c.input);
for (const lang of ['en', 'zh']) {
  const f = join(repo, 'tests/fixtures', lang, 'claims.jsonl');
  if (!existsSync(f)) continue;
  for (const line of readFileSync(f, 'utf8').split(/\r?\n/)) if (line.trim()) inputs.push(JSON.parse(line).text);
}
// String literals from the TS text tests.
for (const t of ['redact.test.ts', 'redact-bypass.test.ts', 'segment.test.ts', 'normalize.test.ts', 'captions.test.ts']) {
  const src = readFileSync(join(repo, 'packages/risk-core/src/text', t), 'utf8');
  for (const m of src.matchAll(/'((?:[^'\\\n]|\\.)*)'/g)) {
    try {
      inputs.push(JSON.parse(`"${(m[1] ?? '').replace(/\\'/g, "'").replace(/"/g, '\\"')}"`));
    } catch {
      /* skip */
    }
  }
}
// Claim prefilter (deny-list): the vector inputs, the adversarial probes, the other corpora and the claim test literals.
const claimVectors = JSON.parse(readFileSync(join(repo, 'packages/contracts/vectors/claim-likeness.v1.json'), 'utf8'));
for (const c of claimVectors.cases) inputs.push(c.input);
for (const p of [...PROBES.CLAIM_PROBES, ...PROBES.DENY_PROBES, ...PROBES.KNOWN_LIMIT_PROBES]) inputs.push(p.text);
const CORPORA: [string, string[]][] = [
  ['tests/fixtures/en', ['holdout-a.jsonl', 'holdout-b.jsonl']],
  ['tests/fixtures/zh', ['holdout-a.jsonl', 'holdout-b.jsonl']],
  ['tests/fixtures/challenge', ['en-negatives.jsonl', 'en-positives.jsonl', 'zh-negatives.jsonl', 'zh-positives.jsonl']],
  ['tests/fixtures/challenge-holdout', ['en.jsonl', 'zh.jsonl']],
  ['tests/fixtures/post-time-holdout', ['en.jsonl', 'zh.jsonl']],
];
for (const [dir, names] of CORPORA) {
  for (const name of names) {
    const f = join(repo, dir, name);
    if (!existsSync(f)) continue;
    for (const line of readFileSync(f, 'utf8').split(/\r?\n/)) if (line.trim()) inputs.push(JSON.parse(line).text);
  }
}
{
  const src = readFileSync(join(repo, 'packages/risk-core/src/text/claim-likeness.test.ts'), 'utf8');
  for (const m of src.matchAll(/'((?:[^'\\\n]|\\.)*)'/g)) {
    try {
      inputs.push(JSON.parse(`"${(m[1] ?? '').replace(/\\'/g, "'").replace(/"/g, '\\"')}"`));
    } catch {
      /* skip */
    }
  }
}
for (let i = 0; i < N; i++) {
  const k = 1 + Math.floor(rnd() * 22);
  let s = '';
  for (let j = 0; j < k; j++) s += fragment();
  inputs.push(s);
}
for (let i = 0; i < N / 2; i++) inputs.push(soup());

// Claim-prefilter fuzz (own PRNG, so the sequences above stay as they were): greetings, handles, stamps, counts, UI labels,
// hashtags, questions, negation, cue words, redaction tokens and separators in random order, case and spacing.
let claimSeed = 0x2545f491;
function crnd(): number {
  claimSeed |= 0;
  claimSeed = (claimSeed + 0x6d2b79f5) | 0;
  let t = Math.imul(claimSeed ^ (claimSeed >>> 15), 1 | claimSeed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
const cpick = <T,>(a: readonly T[]): T => a[Math.floor(crnd() * a.length)] as T;
const CLAIM_BITS = [
  '@lina_w', '@Lina.W', '@晨曦日报', '@晨曦日报称', 'u/fake_user_42', 'r/velmora', 'user_48213', 'guest1234', '用户123', '网友_ab12', '匿名用户', 'lina_w',
  'Liked by lina_w and 1,234 others', 'liked by a and 3k others', '3h', '12m', '2mo', '3 hours ago', '5 min ago', '10:30 PM', 'at 3:45 p.m.', '14:32',
  'Oct 16, 2026', '16 Oct', 'Sept. 3rd', '2026-10-16', '10/16/2026', '10-16', '2026年10月16日', '10月16日', '下午3点半', '3小时前', '发布于', '编辑于',
  'IP属地：北京', 'IP属地', '来自 iPhone 15 Pro', '来自微博weibo.com', '来自北京', '数据来自NASA', 'Posted', 'edited', 'Streamed live on', '1.2K views',
  '15K upvotes', '10万+阅读', '999+ 条评论', '3.4万赞', '#疫苗安全#', '#satire', '#BrennickDam', '#业主群段子', '#a#', '#', '##', 'Show this thread',
  'See more', 'Add a comment…', 'Tap to unmute', 'load more replies', 'you re all caught up', '正在直播', '猜你喜欢', '上滑查看更多', '打开App，阅读全文', '查看更多',
  'Like', 'Share', 'Reply', '点赞', '转发', 'hi', 'Hi', 'HELLO', 'thanks', 'Thanks so much', 'thx', 'lol', 'LMAOOO', 'hahaha', 'yesss', 'ok', 'k', 'gg',
  'good night', 'see you tomorrow', 'Same here', "Let's go", 'just kidding', "It's true", "It's not true", "I don't agree", 'I agree', 'true', 'fake',
  '哈哈哈', '好的', '收到', '谢谢', '谢谢大家', '明天见', '对不起', '好久不见', '都是真的', '都不是真的', '不', '没有', '没有证据', '有证据', '我不喜欢', '喜欢',
  'Is it true that', 'is this really true', 'Why does the council keep', 'why is', 'why', 'What time is it', 'are you coming', '为什么', '为什么还不睡',
  '是真的吗', '这是真的吗', '真的假的', '吗', '难道', 'Did you know', '?', '？', '?!', '??', 'not', "don't", "doesn't", 'does not', "isn't", "can't",
  'because', 'always', 'never', 'studies show', 'experts say', 'I heard', 'according to', 'the best', 'cancer', 'vaccines', 'money', 'share this',
  'I think', 'should', '据说', '导致', '研究表明', '专家称', '网传', '最', '必须', '转发', '100%', '80%', '$500', '¥999', '+20%', '3 days', '三天', '一半',
  '[OTP]', '[CRYPTO_ADDRESS]', '[PHONE]', '[CARD]', 'Masks work', "Masks don't work", '能治癌', '不能治癌', 'Vaccines kill', '疫苗好', 'Lies', '假',
  'The bridge reopens on Friday', '青岚地铁3号线全线停运检修', 'the', 'a', 'it', 'is', 'was', 'Velmora', 'Lantern Party', '灯塔党', '😂', '😂😂😂', '🫠',
  '!!!', '。。。', '…', '·', '|', '~', '～', '、', '，', '：', ':', ';', ',', '.', '. ', '! ', '。', '！', ' ', ' ', ' ', '  ', '\n', '\n', '\t',
  'Ｈｅｌｌｏ', '１２３', 'ſ', 'İ', 'é', 'こんにちは', '안녕', '𠀀', '​', '_', '__', '@', '/', '[', ']', '#tag.', 'x_y]', '[a_b]', 'n’t', '’',
];
function claimFuzz(): string {
  const k = 1 + Math.floor(crnd() * 9);
  let s = '';
  for (let j = 0; j < k; j++) {
    let bit = cpick(CLAIM_BITS);
    const r = crnd();
    if (r < 0.08) bit = bit.toUpperCase();
    else if (r < 0.14) bit = bit.charAt(0).toUpperCase() + bit.slice(1);
    s += bit + (crnd() < 0.55 ? ' ' : '');
  }
  return s;
}
for (let i = 0; i < N; i++) inputs.push(claimFuzz());

// Regex-flavour fuzz (own PRNG, appended so every sequence above is unchanged): where JS (non-`u`) regexes and
// java.util.regex / ICU can read the same pattern differently. Latin keyword boundaries next to Han, kana, Hangul,
// accented letters, digits, `_`, combining marks and emoji; case folding (ASCII mixed case, ß/ẞ, İ/ı, ſ, the Kelvin sign,
// ligatures, title-case digraphs, math alphanumerics, full-width letters before NFKC); surrogates in counted classes
// (hashtags of 40 code units ending in a split pair, Han ext B-J in Han ranges, lone surrogates); full-width and other
// question marks and separators; line terminators and invisible characters; Unicode digits and letter numbers.
let regexSeed = 0x1b873593;
function rrnd(): number {
  regexSeed |= 0;
  regexSeed = (regexSeed + 0x6d2b79f5) | 0;
  let t = Math.imul(regexSeed ^ (regexSeed >>> 15), 1 | regexSeed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
const rpick = <T,>(a: readonly T[]): T => a[Math.floor(rrnd() * a.length)] as T;
const cp = (...cps: number[]) => String.fromCodePoint(...cps);
const REGEX_KEYWORDS = [
  'always', 'never', 'because', 'studies show', 'according to', 'experts say', 'press release', 'percent', 'proven', 'cures',
  'does nothing for', 'has no effect', 'confirmed', 'denied', 'is it true that the', "isn't it true that the", 'is it false that the',
  'why does the council keep lying', 'why is the vaccine not safe', 'did you know', 'gross', 'kills', 'the WHO', 'The UN', 'CDC',
  'Dr. Velm', 'Prof Quell', '“Rates fall,” the minister said', 'insisted: "', 'I heard', 'rumor has it', 'share this', 'the best',
  'should', 'I think', 'satire', "don't", "doesn’t", 'not', "isn't", "can't", 'cannot lose', '100%', '100 %', 'half of', 'twice as',
  'three cyclists', 'lol', 'thanks', 'hi', 'ok', 'hahaha', 'yesss', 'xD', 'jajaja', '666', '233',
  '因为', '研究表明', '据说', '专家称', '网传', '绝对', '百分之', '三天', '一半', '比去年更', '降了', '否认', '辟谣', '证实', '是真的吗', '为什么新疫苗不安全',
  '难道', '谢谢', '哈哈', '好的', '收到', '不', '没有', '证据', '表示：“', '称“',
];
const REGEX_EDGES = [
  '', '', '', ' ', ' ', '疫苗', '是', 'こんにちは', 'ア', '안녕', 'é', 'É', 'ñ', '1', '9', '_', '-', "'", '’', '\u0301', '\u0307', '\u200D',
  '\u200B', '\u00AD', '\uFE0F', '😂', '👍🏻', '🇺🇸', '👨\u200D👩\u200D👧', '❤\uFE0F', '🫠', cp(0x1fa89), '𠀀', cp(0x31350), cp(0x2ebf0), cp(0x323b0), '\uD83D', '\uDE00',
  'Ａ', 'ａ', '＿', '＇', '．', '，', '：', '；', '？', '！', '＃', '＠', '％', '。', '、', '｡', '﹖', '⁇', '‼', '؟', '‽', '…', '·', '\u00A0', '\u3000',
  '\u2028', '\u0085', '\u000B', '\t', '\n', '\r\n', '“', '”', '「', '」', '【', '】', '(', ')', '[', ']', '#', '@', '/', ':', ',', '.', '?', '!',
];
// Characters whose (full) case folding reaches ASCII, or that NFKC folds to ASCII letters.
const CASE_TRAPS = [
  'ß', 'ẞ', 'İ', 'ı', 'ſ', '\u212A', '\u212B', 'ﬁ', 'ﬀ', 'ﬆ', 'ǅ', 'ǈ', 'ǋ', 'ŉ', 'ǰ', 'ẖ', 'ẗ', 'ẘ', 'ẙ', 'ẚ', 'µ', 'Σ', 'ς', 'ǲ', 'Ⅻ', 'ⅻ',
  '𝐚𝐥𝐰𝐚𝐲𝐬', '𝟙𝟘𝟘', 'ＡＬＷＡＹＳ', 'ａｌｗａｙｓ', 'ｓｔｕｄｉｅｓ ｓｈｏｗ', '１００％', '٣٠٪', '१००', '①②', '½', '²', '鿽鿾鿿', cp(0x2a6de, 0x2a6df),
  cp(0x31350, 0x31351, 0x31352), cp(0x2ebf0, 0x2ebf1, 0x2ebf2), cp(0x323b0, 0x323b1, 0x323b2), cp(0x30000, 0x30001, 0x30002), '𠀀𠀁𠀂',
];
/** Applies one case-folding trap to a keyword: mixed case, ß for ss, İ/ı for i, ſ for s, the Kelvin sign for k, … */
function caseTrap(k: string): string {
  const r = rrnd();
  if (r < 0.15) return k.toUpperCase();
  if (r < 0.3) return [...k].map((ch) => (rrnd() < 0.5 ? ch.toUpperCase() : ch)).join('');
  if (r < 0.4) return k.replace(/ss/g, rpick(['ß', 'ẞ', 'SS', 'sS']));
  if (r < 0.5) return k.replace(/i/g, rpick(['İ', 'ı', 'I']));
  if (r < 0.58) return k.replace(/s/g, rpick(['ſ', 'S']));
  if (r < 0.64) return k.replace(/k/gi, '\u212A');
  if (r < 0.7) return k.replace(/fi/g, 'ﬁ').replace(/st/g, 'ﬆ');
  if (r < 0.78) return [...k].map((ch) => (/[a-z]/.test(ch) ? String.fromCodePoint(0xff41 + ch.charCodeAt(0) - 0x61) : ch)).join('');
  if (r < 0.84) return [...k].map((ch) => (/[a-z]/.test(ch) ? String.fromCodePoint(0x1d41a + ch.charCodeAt(0) - 0x61) : ch)).join('');
  return k;
}
for (const k of REGEX_KEYWORDS) {
  for (const e of REGEX_EDGES) {
    inputs.push(`${e}${k}${e}`);
    inputs.push(`The bridge ${k}${e} reopens on Friday${e}?`);
    inputs.push(`青岚${e}${k}${e}大桥周五重新开放？`);
  }
  for (const t of CASE_TRAPS) inputs.push(`${t} ${k} ${t}`, `${caseTrap(k)} the bridge reopens`);
}
// Counted classes over surrogates: hashtags of exactly 40 code units ending in (or splitting) a pair, zh handles and
// IP 属地 provinces in Han ext B, the two-character 谁…谁 span, 吗 behind emoji and astral Han.
for (const pad of [38, 39, 40, 41]) {
  for (const tail of ['😂', '𠀀', 'a', '\uD83D', '#', ' 塌了！', '#疫苗']) {
    inputs.push(`#${'a'.repeat(pad)}${tail}`, `#${'疫'.repeat(pad)}${tail}#`, `塌了！#${'b'.repeat(pad)}${tail}`, `#${'😂'.repeat(pad >> 1)}${tail}`);
  }
}
for (const h of ['@晨曦😂日报', '@𠀀𠀁 ', '@晨曦日报😂', '@😂', '@lina😂', '@lina_w😂', '@' + 'x'.repeat(12) + '😂', '@' + '晨'.repeat(12) + ':', '@' + '晨'.repeat(13)]) {
  inputs.push(h, `${h} 大桥周五重新开放`, `${h}: the bridge reopens Friday`);
}
for (const s of ['IP属地：𠀀𠀁', 'IP属地：北京😂', 'IP属地:𠀀北京', '来自😂iPhone', '来自 iPhone 15 Pro😂', '谁😂谁', '谁𠀀谁后悔', '谁买😂谁知道', '真的吗😂', '是真的吗𠀀', '吗\uD83D', '这是真的吗？😂😂']) {
  inputs.push(s, `${s} 疫苗导致癌症`);
}
function regexFuzz(): string {
  const k = 1 + Math.floor(rrnd() * 7);
  let s = '';
  for (let j = 0; j < k; j++) {
    const r = rrnd();
    if (r < 0.45) s += caseTrap(rpick(REGEX_KEYWORDS));
    else if (r < 0.6) s += rpick(CASE_TRAPS);
    else if (r < 0.75) s += rpick(CLAIM_BITS);
    else s += rpick(REGEX_EDGES);
    s += rpick(['', ' ', ' ', '?', '. ', '，', '。', '\n', rpick(REGEX_EDGES)]);
  }
  return s;
}
for (let i = 0; i < N; i++) inputs.push(regexFuzz());

const SALT = 'fake-install-salt-0001';
const likeness = (l: { score: number; likelyClaim: boolean; cues: readonly string[] }) => [l.score, l.likelyClaim, ...l.cues];
/** Claim prefilter outputs (deny-list): gate, selection, per-sentence reasons and the helpers. */
function claimFields(input: string, redacted: string, lang: string, i: number) {
  const nt = T.normalizeText(input);
  const strip = T.stripClaimMetadata(nt);
  const tags = T.stripHashtags(strip.core);
  const max = i % 7 === 0 ? 1 + (i % 3) : 5;
  return {
    cl: likeness(T.claimLikeness(redacted, lang)),
    clRaw: likeness(T.claimLikeness(input, 'und')),
    sel: T.selectClaimSentences(redacted, lang),
    selRaw: T.selectClaimSentences(input, i % 2 ? 'en' : 'zh', max, { maxChars: 40 + (i % 60) }),
    selMax: max,
    deny: T.splitSentences(nt).map((s: string) => T.sentenceDenyReason(s, lang) ?? ''),
    greet: T.isGreetingOnly(strip.core),
    uiOnly: T.isUiLabelOnly(tags.rest),
    cw: T.claimWeight(nt),
    meta: [strip.core, strip.kind ?? ''],
    tags: [tags.rest, tags.found],
    hctx: T.isHashtagContext(input),
    // Direct pattern parity on the normalized input, denied or not: the positive cues whose patterns match, whether a
    // rhetorical-question pattern matches, and the question test.
    pc: T.POSITIVE_CLAIM_CUES.filter((cue: string) => T.CLAIM_CUE_PATTERNS[cue].some((re: RegExp) => re.test(nt))),
    rq: T.RHETORICAL_QUESTION_PATTERNS.some((re: RegExp) => re.test(nt)),
    q: T.isQuestionSentence(nt),
  };
}
const cases = inputs
  .filter((s) => s.length > 0)
  .map((input, i) => {
    const r = T.redactSensitive(input);
    const lang = i % 3 === 0 ? 'und' : i % 3 === 1 ? 'en' : 'zh';
    return {
      input,
      text: r.text,
      count: r.count,
      kinds: r.kinds,
      screen: r.sensitiveScreenLikely,
      signals: r.sensitiveSignals,
      nt: T.normalizeText(input),
      ntk: T.normalizeText(input, { keepLineBreaks: true }),
      key: T.normalizeForKey(input),
      lang: T.detectLanguage(input),
      claimsLang: lang,
      claims: T.splitClaims(r.text, lang),
      rawClaims: T.splitClaims(input, 'und', { maxChars: 40 + (i % 60) }),
      sentences: T.splitSentences(T.normalizeText(input)),
      chrome: T.normalizeText(input, { keepLineBreaks: true }).split('\n').map((l: string) => T.isUiChrome(l)),
      cid: T.contentIdFor(input, SALT),
      dk: T.dedupeKey({ normalizedClaim: input, appId: i % 2 ? 'com.example.app' : undefined, captureSessionId: i % 5 ? `s${i % 7}` : undefined }, i % 4 ? undefined : SALT),
      secret: T.containsLikelySecret(input),
      ...claimFields(input, r.text, lang, i),
    };
  });

// Caption sequences.
const BASES = [
  'Send money to this account now.', 'If you invest 1000 dollars today you will get 10000 back next week.', '今天投资一万元下周就能赚十万！机会难得？',
  'Act now. Your account is locked.', 'They paid me 1.5 million.', 'we need you to send the money today before noon.', 'Click the link below. It is free.',
  'one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty',
  '专家说这个药三天治好癌症。马上购买！', 'Your account is locked', 'Wow. This is an amazing investment. Act now!',
];
function jitter(s: string): string {
  if (s.length < 4 || rnd() < 0.6) return s;
  const i = Math.floor(rnd() * s.length);
  return s.slice(0, i) + pick(['r', 'n', 'm', 'c', '0', 'O', ' ', '']) + s.slice(i + 1);
}
const captions = [] as unknown[];
for (let q = 0; q < N / 10; q++) {
  const base = pick(BASES);
  const opts = { silenceGapMs: pick([2500, 1000, 4000]), maxClaimChars: pick([280, 40, 60]), jitterRatio: pick([0.2, 0.1, 0.3]) };
  let now = Math.floor(rnd() * 100000);
  const asm = new T.CaptionAssembler({ clock: () => now, ...opts });
  const steps = [] as unknown[];
  const n = 2 + Math.floor(rnd() * 12);
  let pos = 0;
  for (let k = 0; k < n; k++) {
    now += Math.floor(rnd() * 3500);
    const action = rnd();
    let op: string;
    let text: string | undefined;
    let at: number | undefined;
    let quality: number | undefined;
    if (action < 0.08) op = 'tick';
    else if (action < 0.12) op = 'flush';
    else if (action < 0.14) op = 'reset';
    else {
      op = 'push';
      const r = rnd();
      if (r < 0.5) pos = Math.min(base.length, pos + 1 + Math.floor(rnd() * 12));
      const start = r < 0.15 ? Math.max(0, pos - 15 - Math.floor(rnd() * 10)) : 0;
      text = r < 0.08 ? pick(BASES) : jitter(base.slice(start, pos || 1));
      at = rnd() < 0.2 ? undefined : now - Math.floor(rnd() * 200);
      quality = rnd() < 0.3 ? undefined : pick([0.5, 0.6, 0.9, 0.95, 1, 1.2, -1]);
    }
    let out: { text: string; startedAt: number; endedAt: number; fragmentCount: number; qualitySignal: number; finalizedBy: string }[] = [];
    if (op === 'tick') out = asm.tick();
    else if (op === 'flush') out = asm.flush();
    else if (op === 'reset') asm.reset();
    else out = asm.push({ text: text ?? '', at, quality });
    steps.push({ op, now, text, at, quality, hasPending: asm.hasPending, out: out.map((c) => [c.text, c.startedAt, c.endedAt, c.fragmentCount, c.qualitySignal, c.finalizedBy]) });
  }
  captions.push({ opts, start: steps.length, steps });
}

mkdirSync(dirname(outFile), { recursive: true });
writeFileSync(outFile, JSON.stringify({ salt: SALT, cases, captions }));
console.log(`wrote ${cases.length} cases, ${captions.length} caption sequences to ${outFile}`);
