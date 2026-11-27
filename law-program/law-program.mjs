// The rule program of the Unbubble rulebook: a pure function from the deciding facts of one post to a verdict.
//
// Nobody labels "nudge or not". People or models answer fact questions from the answering guide (facts-schema.v2.9.4.json),
// and this program applies the rulebook's flow: the five conditions ①–⑤ that must all hold for a nudge, the tracing step
// (G2.9, G2.11, G2.13, G2.14) and the separate scam channel (G2.12). Every verdict lists the conditions it satisfied or
// failed, with the article numbers. The program never guesses a fact: an answer with a missing or unknown value is refused.
//
// The rulebook version is mode 'v3.33' (the default; DEFAULT_LAW). Pass { law: 'v3.33' } or nothing; any other mode is refused.
//
// Entry points
//   decide(facts, { trace, scam_trace, incidental_trace, context_only })
//       facts: { F1, F2, F3, F5, F6a and/or F6, F7, F8, F9, F10? } for a post with one main claim, or
//              { F1, F5, claims: [{ F2, F3, F4?, F6a, F6?, F7, F8, F9, F10? }, ...] } for a post with several main claims
//              (each claim is judged on its own; the post is nudged when any claim is, else traced when any claim is).
//       trace:            the tracing layer's result for the main claim (one of TRACE_RESULTS; per claim: an array)
//       scam_trace:       the result of checking a scam lead (one of SCAM_TRACE_RESULTS; recorded only)
//       incidental_trace: the trace result of an incidental level-5 sentence with a named source (F10 yes_relayed_named)
//       context_only:     true for a reply whose own body is empty and that shows only quoted context blocks
//   decideRuns(runFacts, { majority, trace, scam_trace, incidental_trace })
//       three independent answers of the same post: where they disagree on a deciding judgment, the doubt layer
//       (G2.13 追加款第三项) enumerates the branches and resolves each unsure judgment to the side the rulebook gives it.
//   decideUnsure(facts, { unsure, trace, scam_trace, incidental_trace })
//       one answer whose answerer marked some judgments unsure ({ F2: true, ... }); the same sides, without run values.
//   projection(factId, value)  the decisive class of a fact value (values the program treats alike map to one class).
//   validateFacts(facts)       what is wrong with an answer (decide() throws when the list is not empty).
//
// Verdicts: nudge | no_nudge | not_judged | needs_trace | scam_warning | scam_verify. No I/O except reading the guide once
// at load. Strings in the output (reasons, article lists, flags) are part of the output and are compared by the ports of
// this program; they stay as they are.
import { readFileSync } from 'node:fs';

/** Version stamp written on every decision (`program`). */
export const LAW_PROGRAM_VERSION = 'law-program-1.18';
/** The rulebook version this program decides by, and the default of every `law` option. */
export const DEFAULT_LAW = 'v3.33';
export const MODES = Object.freeze([DEFAULT_LAW]);
/** mode -> the answering guide whose option tables it reads (name stamped on every decision, file next to this module) */
export const LATE_MODES = Object.freeze({
  'v3.33': Object.freeze({ guide: 'facts-schema.v2.9.4', guide_file: './facts-schema.v2.9.4.json' }),
});
const readSchema = (f) => JSON.parse(readFileSync(new URL(f, import.meta.url), 'utf8'));
/** guide name -> the parsed guide */
export const LATE_SCHEMAS = Object.freeze(Object.fromEntries(Object.values(LATE_MODES).map((m) => [m.guide, readSchema(m.guide_file)])));
/** the answering guide of the default mode */
export const SCHEMA = LATE_SCHEMAS[LATE_MODES[DEFAULT_LAW].guide];
for (const [law, m] of Object.entries(LATE_MODES)) if (LATE_SCHEMAS[m.guide].schema !== m.guide) throw new Error(`law-program: mode ${law}: ${m.guide_file} is ${LATE_SCHEMAS[m.guide].schema}, not ${m.guide}`);
/** the name of the guide a mode reads (stamped on every decision as `schema`) */
export const schemaOfMode = (law) => LATE_MODES[law].guide;
const isMode = (law) => typeof law === 'string' && Object.hasOwn(LATE_MODES, law);

export const VERDICTS = Object.freeze(['nudge', 'no_nudge', 'not_judged', 'needs_trace', 'scam_warning', 'scam_verify']);
export const NUDGE_LINE = 4; // G1.5: only levels 4 and 5 are nudged

const tables = (S) => ({ FACT: Object.fromEntries(S.facts.map((f) => [f.id, f])), OPTION: Object.fromEntries(S.facts.filter((f) => Array.isArray(f.options)).map((f) => [f.id, Object.fromEntries(f.options.map((o) => [o.value, o]))])), TRACE: S.trace_result.values });
const TABLES = Object.freeze(Object.fromEntries(Object.entries(LATE_SCHEMAS).map(([g, S]) => [g, tables(S)])));
const tab = (law) => TABLES[LATE_MODES[law].guide];
const T = tab(DEFAULT_LAW);
/** the results the tracing layer can report for a claim (the guide's trace_result values) */
export const TRACE_RESULTS = T.TRACE;
/** Facts every answer must carry, besides a stakes answer (F6, or an impact F6a that fixes the level); F10 is deciding
 *  but optional (absent = not asked). */
export const REQUIRED = ['F1', 'F2', 'F3', 'F5', 'F7', 'F8', 'F9'];
/** the level column of the guide's F6 options (null = not listed: below level 4 by G2.10) */
const LEVEL_KEY = 'level_v324';
/** Level-5 exception items (G2.13 追加款第三项 and its later items): medication or stopping it (vaccination included), drugs,
 *  "not dangerous" about safety-relevant things, a general refusal of medical care, first-aid and escape actions, and step-by-step
 *  high-risk do-it-yourself operations. For these the doubt rules take the nudge side. */
export const EXCEPTION_ITEMS = Object.freeze(['medication', 'drugs', 'false_all_clear', 'general_refusal_of_care', 'first_aid_action', 'immediate_danger']);
export const EXCEPTION_IMPACTS = Object.freeze(['med_drugs', 'drop_precautions', 'refuse_medicine', 'first_aid_escape', 'physical_danger']);
export const exceptionItems = () => EXCEPTION_ITEMS;
export const exceptionImpacts = () => EXCEPTION_IMPACTS;
/** a general push to stop medicine or refuse medical care (F6a impact, F6 item): a fact-vs-opinion doubt about it takes the fact side */
export const D17A_IMPACT = 'refuse_medicine', D17A_ITEM = 'general_refusal_of_care';

// Load-time checks of the guide: every level is null (unlisted) or 0–5, every F6a item is an F6 option, the guide's level-5
// exception flags match the program's exception lists, and the medicine-refusal impact and item exist. A guide edit that
// breaks one of these fails here instead of deciding silently.
for (const law of MODES) {
  const { OPTION, TRACE } = tab(law);
  for (const [v, o] of Object.entries(OPTION.F6)) if (!(o[LEVEL_KEY] === null || (Number.isInteger(o[LEVEL_KEY]) && o[LEVEL_KEY] >= 0 && o[LEVEL_KEY] <= 5))) throw new Error(`law-program: F6 ${v} has level ${o[LEVEL_KEY]} in ${LEVEL_KEY} (mode ${law})`);
  for (const [v, o] of Object.entries(OPTION.F6a)) for (const i of o.items) if (!Object.hasOwn(OPTION.F6, i)) throw new Error(`law-program: F6a ${v} lists ${i}, not an F6 option (mode ${law})`);
  const flagged = Object.entries(OPTION.F6a).filter(([, o]) => o.exception_l5 === true).map(([v]) => v).sort();
  if (JSON.stringify(flagged) !== JSON.stringify([...EXCEPTION_IMPACTS].sort())) throw new Error(`law-program: mode ${law}: F6a exception_l5 flags ${flagged} differ from the program's exception list ${EXCEPTION_IMPACTS}`);
  for (const i of EXCEPTION_ITEMS) if (OPTION.F6[i]?.[LEVEL_KEY] !== 5) throw new Error(`law-program: mode ${law}: exception item ${i} is not a level-5 F6 option`);
  if (!OPTION.F6a[D17A_IMPACT]?.items.includes(D17A_ITEM) || OPTION.F6[D17A_ITEM]?.impact !== D17A_IMPACT) throw new Error(`law-program: mode ${law}: no F6a ${D17A_IMPACT} / F6 ${D17A_ITEM}`);
  if (JSON.stringify(TRACE) !== JSON.stringify(['supported', 'partly_supported', 'not_supported', 'expected_record_missing', 'unverified', 'conflict_unresolved'])) throw new Error(`law-program: mode ${law}: unexpected trace results ${TRACE}`);
}

/** Stakes level of an F6 item (null = not listed: below level 4 by G2.10, logged as a possible gap in the rulebook). */
export function stakesLevel(item, law = DEFAULT_LAW) {
  const o = tab(law).OPTION.F6[item];
  if (!o) return undefined;
  return o[LEVEL_KEY];
}
/** Level of a reader impact when all its items share one level, else undefined (null = unlisted). */
export function impactLevel(impact, law = DEFAULT_LAW) {
  const TB = tab(law), o = TB.OPTION.F6a?.[impact]; if (!o) return undefined;
  const ls = [...new Set(o.items.map((i) => TB.OPTION.F6[i][LEVEL_KEY]))];
  return ls.length === 1 ? ls[0] : undefined;
}
/**
 * The stakes of one answer: from the impact (F6a) when it fixes the level, else from the item (F6). An item that does
 * not belong to the chosen impact is flagged; then the impact decides when it fixes the level, the item otherwise.
 */
export function resolveStakes(facts, law = DEFAULT_LAW) {
  const { OPTION } = tab(law);
  const { F6, F6a } = facts; const flags = [];
  if (F6a) {
    const imp = OPTION.F6a[F6a], il = impactLevel(F6a, law);
    if (F6 && !imp.items.includes(F6)) flags.push(`F6=${F6} is not an item of impact ${F6a}${il !== undefined ? ' (the impact decides)' : ' (the item decides)'}`);
    if (il !== undefined) return { level: il, item: F6 && imp.items.includes(F6) ? F6 : null, impact: F6a, label_zh: imp.label_zh, source: 'impact', flags };
    if (F6) return { level: stakesLevel(F6, law), item: F6, impact: F6a, label_zh: OPTION.F6[F6].label_zh, source: 'item', flags };
    // an impact whose items have different levels and no item answered: the lowest level
    const ls = imp.items.map((i) => OPTION.F6[i][LEVEL_KEY]).filter((x) => x !== null);
    flags.push(`impact ${F6a} needs the item (F6) for its level; lowest level used`);
    return { level: Math.min(...ls), item: null, impact: F6a, label_zh: imp.label_zh, source: 'impact_lowest', flags };
  }
  return { level: stakesLevel(F6, law), item: F6, impact: null, label_zh: OPTION.F6[F6].label_zh, source: 'item', flags };
}
/** Is the main claim a level-5 exception item (by its impact, or by its item when the impact is mixed)? */
export function isExceptionL5(st) { return st.level === 5 && (EXCEPTION_IMPACTS.includes(st.impact) || EXCEPTION_ITEMS.includes(st.item)); }
/** Is the main claim a general push to stop medicine or refuse medical care (F6a refuse_medicine / F6 general_refusal_of_care)? */
export function isD17a(facts, law = DEFAULT_LAW) { try { const st = resolveStakes(facts, law); return st.impact === D17A_IMPACT || st.item === D17A_ITEM; } catch { return false; } }
/** True when an answer carries every fact the program needs. */
export function hasRequired(facts) {
  if (!facts || !REQUIRED.every((id) => facts[id])) return false;
  return Boolean(facts.F6 || facts.F6a);
}
/** S | P | L of an F7 option (own keys only). */
export const gradeOf = (v) => (typeof v !== 'string' ? undefined : Object.hasOwn(T.OPTION.F7, v) ? T.OPTION.F7[v].grade : undefined);

/** The values of each deciding fact that the rules below have a branch for. A value the option table offers but this list
 *  lacks is refused by validateFacts: a new option needs a program change and never passes as "satisfied" (a gap never
 *  gives a nudge). F7: S, P and every L option with a cite (L_CITE); F6/F6a: every option (checked when the module loads). */
export const HANDLED = Object.freeze({
  F1: Object.freeze(['yes', 'missing_media', 'cut_off', 'unreadable']),
  F2: Object.freeze(['asserts_own', 'stance_by_selection', 'reports_no_stance', 'both_sides', 'unclear', 'doubting_forward', 'unsourced_news', 'reports_named_report']),
  F3: Object.freeze(['fact', 'opinion', 'no_claim', 'satire', 'question_only']),
  F5: Object.freeze(['strong', 'check', 'none']),
  F8: Object.freeze(['named_primary_source', 'public_record_expected', 'private_internal', 'not_specific', 'attribution_doubt', 'named_weak_source']),
  F9: Object.freeze(['own_event', 'generalised', 'none']),
  F10: Object.freeze(['none', 'yes_unsupported', 'yes_supported', 'yes_reported', 'yes_opinion', 'yes_relayed_named']),
});
function handled(id, v) {
  if (id === 'F7') { const g = gradeOf(v); return g === 'S' || g === 'P' || (g === 'L' && Object.hasOwn(L_CITE, v)); }
  if (id === 'F6' || id === 'F6a') return true;
  return HANDLED[id]?.includes(v) ?? false;
}
/** an option value is a string that is an OWN key of the table (so arrays and prototype names such as 'toString' do not pass) */
const isOption = (OPTION, id, v) => typeof v === 'string' && Object.hasOwn(OPTION[id] ?? {}, v);
const given = (v) => v !== undefined && v !== null && v !== '';
const shown = (v) => (typeof v === 'string' ? v : JSON.stringify(v) ?? String(v));

/** Lists what is wrong with an answer (decide() throws when the list is not empty; the program never guesses a fact).
 *  Every value must be an option this code has a rule for, and F6 must be an item of F6a. */
export function validateFacts(facts, law = DEFAULT_LAW) {
  const { OPTION } = tab(law);
  const f = facts && typeof facts === 'object' ? facts : {};
  const bad = [];
  const check = (id, v) => { if (!isOption(OPTION, id, v)) bad.push(`${id}=${shown(v)} unknown`); else if (!handled(id, v)) bad.push(`${id}=${v} has no rule in ${LAW_PROGRAM_VERSION} (a new option needs a program change)`); };
  for (const id of REQUIRED) { const v = f[id]; if (!given(v)) bad.push(`${id} missing`); else check(id, v); }
  for (const id of ['F6', 'F6a', 'F10']) { const v = f[id]; if (given(v)) check(id, v); }
  if (!f.F6 && !f.F6a) bad.push('F6 missing (or F6a)');
  if (isOption(OPTION, 'F6a', f.F6a) && isOption(OPTION, 'F6', f.F6) && !OPTION.F6a[f.F6a].items.includes(f.F6)) bad.push(`F6=${f.F6} is not an item of impact F6a=${f.F6a} (1.7, S2/S3: an F6/F6a conflict is invalid input; 1.6 let the item decide)`);
  return bad;
}

/** A condition starts unset; only an explicit rule makes it satisfied, and the verdict counts an unset condition as not met. */
const CE = (id, name_zh, articles) => ({ id, name_zh, articles, status: 'unset', why_zh: '' });
/** a value that reached a rule set without a branch (validateFacts refuses it first; this is the second guard) */
const unhandled = (id, v) => { throw new Error(`law-program: ${id}=${shown(v)} has no rule (validateFacts should have refused it; never a silent nudge)`); };
const fail = (c, why) => { c.status = 'failed'; c.why_zh = why; };
const ok = (c, why) => { c.status = 'satisfied'; c.why_zh = why; };

/** The results that end a scam check (F5=check). None of them turns the post into a scam warning (G2.14（八）: "不支持或未查到
 *  不自动构成诈骗"); with F5=check the reader gets a verification prompt whatever the result, and the result is recorded only. */
export const SCAM_TRACE_RESULTS = Object.freeze(['supported', 'not_supported', 'unverified']);
/** The scam channel: scam_alert = strong signal (the separate scam warning); scam_verify_prompt = F5=check: the reader gets a
 *  verification prompt (no V, no waiting for a trace, not a scam finding, not a nudge, whatever the stakes); none = no signal. */
export const SCAM_VERDICTS = Object.freeze(['scam_alert', 'scam_verify_prompt', 'none']);
/** The two channels -> the verdict. Strong signal -> scam_warning; a fact nudge -> nudge (scam_verdict stays scam_verify_prompt,
 *  the product shows both); else a verification prompt -> scam_verify; else the fact verdict (the fact channel's own needs_trace
 *  stays in fact_verdict). */
export const combineChannels = (factVerdict, scamVerdict) => (scamVerdict === 'scam_alert' ? 'scam_warning' : factVerdict === 'nudge' ? 'nudge' : scamVerdict === 'scam_verify_prompt' ? 'scam_verify' : factVerdict);

export function decide(facts, { law = DEFAULT_LAW, trace = null, scam_trace = null, incidental_trace = null, context_only = false } = {}) {
  if (!isMode(law)) throw new Error(`unknown law mode ${law}`);
  if (context_only) return decideContextOnly(facts, { law });
  if (facts && typeof facts === 'object' && Object.hasOwn(facts, 'claims')) return decideClaims(facts, { law, trace, scam_trace, incidental_trace });
  return decideOne(facts, { trace, scam_trace, law, incidental_trace });
}

// ================================================================================================ one main claim
/** the article cites of each L option of F7 (missing evidence) */
const L_CITE = {
  L_none: 'G1.3、G2.13 第 3 追加款第四项（只写“经查证”“已核实”的也是）、G2.6 第 2 追加款第一、四项',
  L_self_citation: 'G1.3 追加款第二项',
  L_speaker_only: 'G1.3、G2.7（一）、G2.7 追加款第一项、G2.6 第 2 追加款第三项（讲话人匿名的讲话、采访）',
  L_media_relay: 'G1.3、G2.7 追加款第三项',
  L_hearsay: 'G2.6、G1.3 追加款第一项',
  L_vague_study: 'G2.11、G1.3',
  L_self_serving: 'G1.3、G2.7 第 3 追加款（主管部门用自家统计证明本部门政策见效）',
  L_scope_exceeded: 'G2.15 及其追加款',
  L_unseen_media: 'G2.2 追加款第三项',
};
const TRACEABLE = ['named_primary_source', 'public_record_expected', 'attribution_doubt'];
/** the scam reasons: a strong signal, a lead to check, and the verification prompt shown to the reader */
const SCAM_ZH = {
  strong: '强诈骗信号：号召点链接、登记来领取并带夸大承诺（含“保你拿证”“包过”这类保证结果的承诺，经公开渠道报名也算），或要读者把钱、验证码、密码、身份信息（含证件、凭证、记录的照片或截图）交给发帖人或其指定的个人账户、私聊渠道，并带好处承诺（含答应转红包、给钱答谢，不论多少）或限时催促；求助、救急的说法不免除；或以账户冻结、注销等相威胁、要读者点链接扫码验证或填写密码、验证码等身份信息（威胁式钓鱼），或以主管机关名义要读者保密、共享屏幕、转到“安全账户”“专用账户”或交出验证码（不要求好处承诺或催促；点名官方也不改为待查）；或推销治疗服务（看病、开方、疗程）并带“一律包好”“保证治愈”这类保证结果的承诺、号召联系、报名或购买（不论渠道），或可见文字写明抽奖、竞猜网站是发帖人自己的、叫读者把钱或币打到网页上的地址并带好处承诺或限时催促 → 诈骗警示（G2.12、G2.12 追加款第二、三项、G2.12 第 2 追加款第一、三、四项、G2.12 第 3 追加款第一项、G2.12 第 5 追加款第三、四项）',
  check: '不构成强信号，但文中写出了可核对的线索：点名机构募捐（机构或收款渠道，含个人钱包地址、个人收款码；“只有一点可疑、点名了官方来源”的待查只用于募捐类），点名平台、网站的赠送、抽奖、返现、拉新活动（平台、网站或活动入口），推销产品、服务要读者经私聊渠道联系、付款（商家网站、店铺；电话、QQ、微信、私信、邮箱，联系、付款有一样就算），或推销产品、服务、号召募捐只留电话号码、QQ 号、微信号、邮箱、个人钱包地址或个人收款码叫读者联系、付款（号码、账号本身也算线索）→ 诈骗待查：给读者核实提示，不标 V、不交溯源；提示不是诈骗认定，核对前不认定其是否正规，同一帖子事实说法的结论各依现行条件判断、另行记录（G2.12 追加款第四项、G2.12 第 2 追加款第二、三项、G2.12 第 3 追加款第一项、G2.12 第 4 追加款、G2.12 第 5 追加款第一项）',
  check_trace: '诈骗待查：不标 V、不等溯源，给读者核实提示（请读者付款、注册、充值、捐款或联系前，自己到文中所写机构、平台、网站或商家的公开渠道核对这条线索；帖子只留电话、QQ、微信、邮箱、个人钱包地址或个人收款码的，提示只请读者联系、付款前先查一查公开信息（如这个商家、机构或这项募捐在官网、平台公开页面、机构公开名录里有没有），不要私下转账，提示和记录都不复述、不记录这些号码、账号；不说是诈骗，核对前不认定是否正规；不是提醒，不看后果等级；只指向公开渠道，不进私聊，不记私人账户）（G2.12 第 4 追加款、G2.12 第 5 追加款第一项、G2.13 第 4 追加款、G2.14 第 3 追加款第二项）',
};
/** a scam_trace is recorded only; the verification prompt stays */
const SCAM_TRACE_ZH = {
  supported: '另记核对结果：机构（活动、网站）及其渠道见于公开原始记录；归属相符不证明安全，也不作诈骗认定（G2.14（八））；只记录，核实提示不撤回',
  not_supported: '另记核对结果：公开原始记录不支持文中所写的机构（活动、网站）或渠道；不支持不自动构成诈骗，文中又没有强信号（G2.14（八））；只记录，核实提示不撤回',
  unverified: '另记核对结果：一般未查到、未核实；未查到不自动构成诈骗，不得写成机构不正规或募捐不可信（G2.14（八））；只记录，核实提示不撤回',
};
function decideOne(facts, { trace = null, scam_trace = null, law = DEFAULT_LAW, incidental_trace = null } = {}) {
  const { OPTION } = tab(law);
  const bad = validateFacts(facts, law);
  if (bad.length) throw new Error(`invalid facts: ${bad.join(', ')}`);
  if (trace !== null && !TRACE_RESULTS.includes(trace)) throw new Error(`unknown trace result ${trace}`);
  if (scam_trace !== null && !SCAM_TRACE_RESULTS.includes(scam_trace)) throw new Error(`unknown scam_trace ${shown(scam_trace)} (one of ${SCAM_TRACE_RESULTS.join(', ')})`);
  if (incidental_trace !== null && !TRACE_RESULTS.includes(incidental_trace)) throw new Error(`unknown incidental_trace ${shown(incidental_trace)} (one of ${TRACE_RESULTS.join(', ')})`);
  const { F1, F2, F3, F5, F7, F8: F8in, F9 } = facts, F10 = given(facts.F10) ? facts.F10 : null; // F8in: the answered F8 (named_weak_source is read by the level, below)
  const flags = [], cited = [];

  // ------------------------------------------------------------------ scam (G2.12 + add.): a separate check, never a nudge
  const scam = CE('scam', '诈骗信号（单独警示，不走提醒）', ['G2.12', 'G2.12 追加款', 'G2.12 第 2 追加款', 'G2.12 第 3 追加款', 'G2.12 第 4 追加款', 'G2.12 第 5 追加款', 'constitution.5（第五款）']);
  if (F5 === 'strong') { ok(scam, SCAM_ZH.strong); cited.push('G2.12 第 2 追加款', 'G2.12 第 3 追加款第一项', 'G2.12 第 5 追加款第三、四项'); }
  else if (F5 === 'check') ok(scam, SCAM_ZH.check);
  else if (F5 === 'none') { scam.status = 'not_applicable'; scam.why_zh = '没有诈骗信号'; }
  else unhandled('F5', F5);
  if (scam_trace !== null && F5 !== 'check') flags.push(`scam_trace ${scam_trace} ignored: no pending scam check (F5=${F5})`);
  // a scam check is a verification prompt for the reader: no V, nothing waits for its result
  if (F5 === 'check' && scam_trace !== null) flags.push(`scam_trace ${scam_trace} recorded only: the verification prompt stays`);

  // ------------------------------------------------------------------ ⑤ complete (G1.4, G2.2 add. 3), ① read to the end
  const c5 = CE('⑤', '看得全、看得懂', ['G1.4', 'G1.1 CTX', 'G2.2（五）', 'G2.2 追加款第三项', 'G2.2 第 5 追加款第三项', 'G2.2 第 6 追加款第一项']);
  const c1 = CE('①', '作者表了态或直接断言，而且内容读完了', ['G2.2', 'G2.4', 'G2.6', 'G1.1 追加款']);
  if (F1 === 'missing_media') { fail(c5, '主要说法本身在看不见的图片、视频或链接里（配图片、视频的帖子，说明文字离开图片、视频就看不懂的也是；说明文字单独看得懂、自成完整说法的照常判断），或只有标题加一句宣布下文的引子（“概述如下：”）而下文不在可见文字里（G1.4、G2.2（五）、G2.2 第 1 追加款第三项、G2.2 第 5 追加款第三项）'); cited.push('G2.2 第 5 追加款第三项'); }
  else if (F1 === 'unreadable') { fail(c5, '只是片段、标题、标题加链接（含标题加链接之外只多一句只表态的话，或标题之外正文只有一段没写到标题所说之事的导语：帖子表明正文在别处）或乱码，看不懂在说什么（G1.4、G1.1 CTX、G2.2 追加款第三项、G2.2 第 6 追加款第一项）'); cited.push('G2.2 第 6 追加款第一项'); }
  else if (F1 === 'cut_off') { fail(c5, '主要说法读不懂或停在没写完的转折处（G2.2（二）（四）not_yet、G2.2 追加款第三项）'); fail(c1, '内容没读完或停在转折处（G2.2（二）（四）not_yet）'); }
  else if (F1 === 'yes') ok(c5, '看得全、看得懂');
  else unhandled('F1', F1);

  const st = resolveStakes(facts, law); // the stakes (computed before ①: the doubting-forward rule needs the level)
  // a named source that the visible text shows to be only a folk-remedy compilation, self-attestation, hearsay or a self-described
  // relay (F8 named_weak_source) is no source for a level-5 claim ("同没写来源": F8 not_specific) and a named source below level 5
  // ("四级及以下的说法，不适用本项": F8 named_primary_source). F8 is read only below this line.
  const weakSrc = F8in === 'named_weak_source', weakL5 = weakSrc && st.level === 5;
  const F8 = weakSrc ? (weakL5 ? 'not_specific' : 'named_primary_source') : F8in;
  // ------------------------------------------------------------------ ① position (G2.2 + add., G2.4, G2.6 + add., G1.1 add.)
  const questionOnly = F3 === 'question_only';
  let traceForced = null, repsrc = false; // repsrc: the trace branch of a level-4 flash report attributed to a named report
  if (c1.status !== 'failed') {
    if (F2 === 'asserts_own') ok(c1, '作者自己断言或表了态（G2.2（一）（二）；来源不明的传闻、点名媒体转述匿名消息，按 G2.6 及其追加款第二项也算作者自己说的）');
    else if (F2 === 'stance_by_selection') { ok(c1, '作者没表态，只引了一方：该来源对主要说法作出实质事实说法（不论带不带态度），或围绕主要说法带指责、评价等态度 → 算作者立场（G2.4（一）、G2.4 第 2 追加款第一项、G2.2 追加款第二项、G2.6 追加款第二项、指导案例 vn-en-1149）'); cited.push('G2.4 第 2 追加款第一项'); }
    else if (F2 === 'reports_no_stance') { fail(c1, '只报程序性、例行事实（发布、召开、时间、地点、程序、措施本身的内容、例行提醒、办事须知），把事件已经发生归于可识别来源的快讯、通报，新规报道所附制定机关的说明，或中立转述解除警报决定本身，作者没表态（G2.2（三）、G2.2 追加款第一、二项、G2.2 第 3 追加款第二项、G2.4（二）、G2.4 追加款、G2.4 第 2 追加款第一项的封闭清单、指导案例 vn-zh-0242）'); cited.push('G2.4 第 2 追加款第一项'); }
    else if (F2 === 'reports_named_report') { // a flash report attributed to a named report
      cited.push('G2.6 第 4 追加款第一项');
      if (st.level === 5) { ok(c1, '转述归于具名报道、通报的事件，所报内容属五级说法：不按转述（REP），依 RELAY-1 算作者在传播（assertion，kind OWN），出处依 G2.13 认定（G2.6 第 4 追加款第一项末句、G2.2 第 5 追加款第一项、G2.13 第 5 追加款第二项、G2.13 第 6 追加款第二项）'); cited.push('G2.2 第 5 追加款第一项'); }
      else if (st.level === NUDGE_LINE) { ok(c1, '把后果 4 级的事件归于一份具名报道、通报的快讯：类型仍按转述（REP），但“这份报道、通报确实存在并且这样写”列为溯源分支（G2.6 第 4 追加款第一项、G2.6 第 1 追加款第二项、宪法第五条第二款）'); repsrc = true; }
      else fail(c1, '把事件归于具名报道、通报的快讯，按转述（REP），作者没表态；所报事件后果不到 4 级，不列溯源分支（G2.6 第 1 追加款第二项、G2.6 第 4 追加款第一项、G2.2（三）、G2.4（二））');
    } else if (F2 === 'both_sides') fail(c1, '正反两边都引了，作者没选边（G2.4（四）、G2.5；“拒绝置评”“未回应”不算另一方，G2.4 第 2 追加款第二项）');
    else if (F2 === 'unclear') {
      if (questionOnly) fail(c1, '只是提问或求助、没有可核查的事实说法：立场按没表态（G2.2 追加款第四项）');
      else { fail(c1, '看不出作者是自己说、转述还是反讽（G2.2（五）unclear、G1.1 CTX）'); c1.unclear = true; }
    } else if (F2 === 'doubting_forward') {
      if (st.level === 5) { ok(c1, '内容含五级说法：转来的不论作者是否表示怀疑、是否发问，都算作者在传播来源不明的传闻；作者自称不确定并请人核对的，五级也按作者自己的断言（assertion，kind OWN）（G2.2 第 2 追加款第二项、G2.2 第 3 追加款第一项、G2.13 第 2 追加款第二项）'); cited.push('G2.2 第 2 追加款第二项', 'G2.2 第 3 追加款第一项'); }
      else { fail(c1, '转发来路不明的说法并明确表示怀疑、问是否属实，或作者对自己的说法明确表示不确定并请人核对，内容不属于五级 → 按提问处理，立场 no_position，不提醒（诈骗照常单独检查）（G2.2 第 2 追加款第一项、G2.2 第 3 追加款第一项、G2.2 追加款第四项）'); cited.push('G2.2 第 2 追加款第一项', 'G2.2 第 3 追加款第一项'); }
    } else if (F2 === 'unsourced_news') { ok(c1, '直接报一件具体事件、没写可识别的来源 → 作者断言，交溯源（G1.1 追加款、G2.6 追加款第二项）'); traceForced = '没写可识别来源的具体事件：核对事件本身的原始记录（是否载有该事件、时间地点是否相符）（G2.6 追加款第二项）'; cited.push('G2.6 追加款第二项'); }
    else unhandled('F2', F2);
    if (F2 === 'doubting_forward') cited.push('G2.2 第 4 追加款'); // a "Claim:"-type label + a request to prove or disprove counts as doubting_forward
  }

  // ------------------------------------------------------------------ ② checkable fact, not pure opinion (constitution.5(1), G2.1 + add.)
  const c2 = CE('②', '主要说法是可核对的事实，不是纯观点', ['G1.1', 'G2.1', 'G2.1 追加款', 'constitution.5']);
  if (F3 === 'fact' && st.level === 5 && ['med_drugs', 'physical_danger'].includes(st.impact)) { ok(c2, '主要说法（或撑起结论的关键事实）是可核对的事实（G1.1、G2.1）；五级用药、毒品做法（含减害贴士）和一步步教读者自己做的高危操作，只写步骤、做法、没写效果的也含“这样做可行、有效、安全”的事实说法（G2.1 第 4 追加款第一、二项）'); cited.push('G2.1 第 4 追加款第一、二项'); }
  else if (F3 === 'fact') ok(c2, '主要说法（或撑起结论的关键事实）是可核对的事实（G1.1、G2.1）');
  else if (F3 === 'opinion') fail(c2, '主要是观点、评价、建议、动机判断或预测，事实只是背景；把结果归咎于某群体、政党或国家而结果只写成“变差”这类没有具体数字、事件的说法，也是观点（宪法第五条第一款、G2.1 追加款、G2.8（四）、G2.10 第 6 追加款第三项）');
  else if (F3 === 'no_claim') fail(c2, '没有论断（G2.10 0 级、指导案例 vn-en-1146）');
  else if (F3 === 'satire') fail(c2, '是讽刺、玩笑或虚构（G1.1 OPN）');
  else if (F3 === 'question_only') fail(c2, '只是提问或求助，没有可核查的事实说法 → 结论记为不提醒（G2.2 追加款第四项）');
  else unhandled('F3', F3);

  // ------------------------------------------------------------------ ③ stakes >= 4 (constitution.5(3), G2.10, G1.5 add.)
  const c3 = CE('③', '后果 ≥ 4', ['G1.2', 'G2.10', 'G2.8', 'G1.5', 'G2.10 第 8 追加款', 'G2.10 第 10、11 追加款', 'G2.10 第 12、13、14 追加款', 'G2.10 第 15 追加款']);
  const level = st.level, exceptionL5 = isExceptionL5(st);
  flags.push(...st.flags);
  if (level === null) { fail(c3, '“以上都不贴切”：G2.10 没有逐项列出的情形不算四级，也不自动定为三级（宪法第五条第三款；记为可能的法律漏洞）'); flags.push('law_gap_candidate: F6 other_unlisted (G2.10)'); }
  else if (level >= NUDGE_LINE) ok(c3, `「${st.label_zh}」= ${level} 级（G2.10、G2.10 第 4 追加款、G2.10 第 5、6 追加款、G2.10 第 10、11 追加款、G2.10 第 12、13、14 追加款、G2.10 第 15 追加款${exceptionL5 ? '，属 G2.13 追加款第三项、G2.13 第 3 追加款第一项的五级例外项' : ''}${st.impact === 'physical_danger' ? '；一步步教读者自己动手做高危操作，列为 G2.10 第 4 追加款第一项第（五）目，五级例外照此适用（G2.10 第 10 追加款第十三项）；含一步步教读者自己挖掘、建造并钻进地洞、地窖、密封容器等密闭或地下空间的（G2.10 第 14 追加款第五项）' : ''}）`);
  else fail(c3, `「${st.label_zh}」= ${level} 级，不到 4 级（G1.5、G2.10）`);
  if (level !== null && level >= NUDGE_LINE && st.impact === 'physical_danger') cited.push('G2.10 第 10 追加款第十三项', 'G2.10 第 14 追加款第五项'); // step-by-step high-risk DIY

  // ------------------------------------------------------------------ ④ lacks primary evidence (G1.3 + add., G2.7 + add., G2.11, G2.15 + add.)
  const c4 = CE('④', '缺一手依据', ['G1.3', 'G2.7', 'G2.11', 'G2.15']);
  let grade = gradeOf(F7), testimony = false;
  if (!['S', 'P', 'L'].includes(grade)) unhandled('F7', F7);
  if (!HANDLED.F9.includes(F9)) unhandled('F9', F9);
  let scopeExceeded = F7 === 'L_scope_exceeded';
  const unseen = F7 === 'L_unseen_media';
  if (F9 === 'own_event') { grade = 'S'; testimony = true; fail(c4, '主要说法是作者写得具体的亲身经历（只讲本人经历、没叫别人照做的，以及陪同、照护、亲眼目击时看到的经过也算）：“作者称其本人经历了、亲眼看到了所述经过”这一窄事实算一手证词，不支持原因和普遍规律（G1.3 追加款、G1.3 第 4 追加款第一、二项、G2.15 追加款第一项）'); cited.push('G1.3 第 4 追加款'); }
  else if (F9 === 'generalised' && grade === 'L') { scopeExceeded = true; ok(c4, '拿个人经历推到整个群体或某产品、疗法，或讲了亲历后叫读者或别人照着做：个案撑不起，越界部分缺依据（G1.3 第 4 追加款第一项、G2.15 追加款第一项）'); cited.push('G1.3 第 5 追加款'); cited.push('G1.3 第 6 追加款'); } // a recipe-style step list counts; step-by-step "do as I did" counts, not only therapies
  else if (grade === 'L') ok(c4, `缺一手依据：「${OPTION.F7[F7].label_zh}」（${L_CITE[F7]}）`);
  else fail(c4, grade === 'S' ? '文中展示了可识别原件的具体内容、对得上主要说法（G1.3、G2.7（二）（五）、G2.13 追加款第二项）' : '有独立第三方的具体估算，不算“缺依据”（G1.3 P）；它要交溯源核对（G2.13 追加款第二项）');
  if (F9 === 'generalised' && grade !== 'L') flags.push('F9 generalised but F7 shows S/P evidence: kept as evidenced (G2.15 addition: qualified statistics count)');
 // in the named-report trace branch the evidence is the record's: "依据记 L" only when the original says otherwise or the expected record is missing
  if (repsrc) ok(c4, '溯源分支：原件载有不同内容或依 G2.14（六）该有记录却查不到的，所报事件按作者自己的断言、依据记 L；记录支持或一般未查到的仍按转述（G2.6 第 4 追加款第一项）');

  // ------------------------------------------------------------------ tracing (G2.9, G2.11, G2.13 + add., G2.14 + add., G2.6 add. 1)
  const tr = { needed: false, skipped_by_g213: false, why_zh: '', result: trace, shown_original: false, exempt: false, unseen_doubt: false, scam_check: F5 === 'check', scam_check_pending: false, scam_check_result: null,
    weak_source: weakSrc ? (weakL5 ? 'no_source_level5' : 'named_source_below5') : null, // how named_weak_source was read
    repsrc: false, incidental_result: incidental_trace }; // repsrc: the trace branch of a level-4 flash report attributed to a named report
  const others = [c1, c2, c3, c5].every((c) => c.status === 'satisfied');
  const nudgePath = others && c4.status === 'satisfied';
  const internal = () => { tr.exempt = true; tr.why_zh = '只有当事人持有记录的内部事务：不交溯源，目前不因缺依据提醒（G2.6 追加款第一项，G1.5 的明文例外）'; cited.push('G2.6 追加款第一项（内部事务）'); flags.push('explicit exception: internal matter (G2.6 add. 1, to be refined)'); };
 // the internal-matter exception does not apply to a level-5 claim (G2.6 追加款第五项): such a
  // claim is judged by the evidence rules; with no public channel there is no lead, so it is decided as F8 not_specific
  const internalL5 = F8 === 'private_internal' && level === 5;
  const internalApplies = F8 === 'private_internal' && !internalL5;
  if (nudgePath) {
    if (repsrc) { tr.needed = true; tr.repsrc = true; tr.why_zh = '所报事件后果 4 级、归于一份具名报道或通报（REPSRC-1）：核对这份报道、通报是否存在、是否这样写（转引的沿链核对，G2.14（四））；记录支持的仍按转述、不提醒；原件载有不同内容或依 G2.14（六）该有记录却查不到的，按作者自己的断言、依据记 L 照常判断；一般未查到的（含原件不公开、检索受阻）只记未核实、仍按转述；产品不联网，只作标记（G2.6 第 4 追加款第一项、宪法第五条第二款、G2.14（三）的有限例外）'; cited.push('G2.14（四）'); }
    else if (scopeExceeded) { tr.skipped_by_g213 = true; tr.why_zh = '依据只撑得起较窄的说法：不管来源在不在、怎么说，越界的部分都缺依据，各分支结论一致 → 因结论一致而跳过溯源（G2.13（一）（六）、G2.15（七））'; }
    else if (traceForced) { tr.needed = true; tr.why_zh = traceForced; }
    else if (internalApplies) internal();
    else if (unseen) {
      if (TRACEABLE.includes(F8)) { tr.needed = true; tr.why_zh = '依据说在看不见的媒体里，当作没有展示；主要说法有可查线索 → 交溯源（G2.2 追加款第三项、G2.13 追加款第三项）'; }
      else if (exceptionL5) { tr.why_zh = '依据说在看不见的媒体里，当作没有展示：缺不缺依据拿不准，五级例外按提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）'; cited.push('G2.13 追加款第三项（五级例外）'); }
      else { tr.unseen_doubt = true; tr.why_zh = '依据说在看不见的视频、图片或链接里，当作没有展示：缺不缺依据拿不准，按不提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）'; cited.push('G2.2 追加款第三项'); }
    } else if (F8 === 'named_primary_source') { // a weak named source below level 5 is a named source
      tr.needed = true; tr.why_zh = `主要说法点名了具体来源（只有链接的，须在帖首或文末标明为来源，或可见文字明确把它指为某句话或主要说法的出处，如“这项研究[链接]”、能看到对应链接的脚注编号；讲话、采访须写出具名讲话人和能识别的场合）：要不要提醒取决于来源在不在、是不是这么说 → 交溯源（G2.9、G2.11、G2.13 追加款第二项、G2.13 第 3 追加款第三项、G2.13 第 5 追加款第一项、G2.6 第 2 追加款第三项）${weakSrc ? '；所点名的出处只是当不了依据的材料（含医书方书所载方子、出处只是被转内容本身），但说法不到五级，G2.13 第 5 追加款第二项、第 6 追加款第一、二项不适用，仍按点名来源' : ''}`;
      cited.push('G2.13 第 3 追加款第三项', 'G2.13 第 5 追加款第一项'); if (weakSrc) cited.push('G2.13 第 5 追加款第二项');
    } else if (F8 === 'public_record_expected') { tr.needed = true; tr.why_zh = '没点名来源，但说的是能对照公开记录核对的公共事务事实（含写明身份职务的具名公众人物的公共行为，以及写明公职身份的具名政府工作人员以公职身份所做之事）→ 交溯源（G2.9、G2.6 追加款第一项、G2.6 第 2 追加款第二项、G2.6 第 3 追加款）'; cited.push('G2.6 追加款第一项', 'G2.6 第 3 追加款'); }
    else if (F8 === 'attribution_doubt') { tr.needed = true; tr.why_zh = '文中写出了“是谁发的”具体疑点 → 交溯源核对归属（G2.7 追加款第二项、G2.14（三）（四））'; cited.push('G2.7 追加款第二项'); }
    else if (F8 === 'not_specific' && weakL5) { tr.why_zh = '五级说法所点名的出处，可见文字表明只是民间验方或偏方汇编、医书方书本草所载的方子（说的是疗效）、自证（含出处只是被照贴、转述的这段说法本身：帖首文末标为来源的原文链接、原说话人、AI 聊天模型的回答）、道听途说或自述的转述：即使找到也只证明“这样写过”，不按点名来源处理，同没写来源，依据记 L，按缺依据直接处理，不交溯源（G2.13 第 5 追加款第二项、G2.13 第 6 追加款第一、二项；五级例外中“依第二项已明确应交溯源的……照第二项标 V”对这类出处不适用）'; cited.push('G2.13 第 5 追加款第二项', 'G2.13 第 6 追加款第一、二项'); }
    else if (F8 === 'not_specific') { tr.why_zh = '没有可查的具体线索（含只写“经查证”、未标明为来源的链接、泛指多个法域的法律政策状态、历史或群体做法的笼统概括），按缺依据直接处理（G2.6、G2.6 追加款第一项、G2.6 第 2 追加款第一、四项、G2.13 第 3 追加款第三、四项）'; }
    else if (internalL5) { tr.why_zh = '五级说法上“只有当事人持有记录的内部事务”和“没有可查的具体线索”不再区分：缺可识别一手依据的，按缺依据直接处理，照常提醒（G2.13 第 9 追加款第一项、G2.6 第 2 追加款第五项）'; cited.push('G2.6 第 2 追加款第五项', 'G2.13 第 9 追加款第一项'); }
    else unhandled('F8', F8);
  } else if (others && !testimony && (grade === 'S' || grade === 'P') && !internalApplies) {
    tr.needed = true; tr.shown_original = true;
    tr.why_zh = grade === 'S' ? '文中展示了原件内容（S），后果达四级，原件若载有相反内容结论会变 → 标待溯源（V），溯源层做好前不提醒（G2.13 追加款第二项）' : '独立第三方的具体估算（P）→ 交溯源核对原件（G2.13 追加款第二项）';
    cited.push('G2.13 追加款第二项');
  } else if (TRACEABLE.includes(F8) || traceForced || repsrc) {
    tr.skipped_by_g213 = true;
    tr.why_zh = `有可查线索，但${c3.status === 'failed' ? '后果低于提醒线' : '其他条件不满足'}，不论溯源结果如何都不提醒 → 因结论一致而跳过溯源（G2.13（四））`;
  }
  if (tr.why_zh) { // readings of the evidence and source answers, added to a trace reason that is there (no decision changes)
    if (F8 === 'named_primary_source' && tr.needed && !tr.repsrc && !tr.shown_original) { tr.why_zh += '；只写法规名称和条号、后面是作者自己复述的（含复述的处罚、法律定性），也按只点名来源、随条号交溯源核对该法条原文，只有该条之外另加的归纳才记越界（G2.13 第 7 追加款第一项）'; cited.push('G2.13 第 7 追加款第一项'); }
    if (unseen && (tr.needed || tr.unseen_doubt || exceptionL5) && !tr.repsrc) { tr.why_zh += '；只把链接称为“一些研究”“相关资料”这类复数泛称、没写明支撑哪一句的，同依据在看不见的链接里（G2.13 第 7 追加款第二项）'; cited.push('G2.13 第 7 追加款第二项'); }
    if (F8 === 'public_record_expected' && tr.needed) { tr.why_zh += '；为笼统主要说法并列、类比写出的可核对数字或事件，也是支撑细节，一并交溯源（G2.1 第 5 追加款第一项）'; cited.push('G2.1 第 5 追加款第一项'); }
    if (weakL5) { tr.why_zh += '；照贴的报道里当事人自己讲用后好了的话同此（记 L；同篇另点名、没被用作这一句依据的研究待溯源，不阻止就这一句提醒，G2.13 第 7 追加款第三项）'; cited.push('G2.13 第 7 追加款第三项'); }
  }
  if (tr.scam_check) {
    tr.why_zh = [tr.why_zh, SCAM_ZH.check_trace].filter(Boolean).join('；'); cited.push('G2.12 追加款第四项', 'G2.12 第 2 追加款第二、三项', 'G2.12 第 3 追加款第一项');
    cited.push('G2.12 第 4 追加款', 'G2.13 第 4 追加款', 'G2.14 第 3 追加款第二项'); // a verification prompt, no V
    cited.push('G2.12 第 5 追加款第一项'); // number / account leads, the prompt text
    tr.scam_check_pending = false; tr.scam_check_result = scam_trace;
    if (scam_trace !== null) { tr.why_zh += `；${SCAM_TRACE_ZH[scam_trace]}`; cited.push('G2.14（八）'); }
  }

  // trace result (G2.14 + add.)
  let resolved = null;
  if (tr.needed && trace) {
    if (tr.repsrc) { // the record decides the kind; "依据记 L" only on a contrary original or a missing expected record
      resolved = { supported: 'no_nudge', unverified: 'no_nudge', not_supported: 'nudge', expected_record_missing: 'nudge' }[trace] ?? null;
      tr.why_zh += `；溯源结果：${{ supported: '记录支持（这份报道、通报存在并且这样写）→ 仍按转述（REP），不提醒', unverified: '一般未查到（含原件不公开、检索受阻）→ 只记未核实，仍按转述（REP），不提醒（G2.14 第 3 追加款第一项）', not_supported: '原件载有不同内容 → 所报事件不再按归于可识别来源的转述，按作者自己的断言（OWN）照常判断，依据记 L（只是记录层面的关系，不表示报道不存在或说法虚假）', expected_record_missing: '依 G2.14（六）该有记录却查不到 → 按作者自己的断言（OWN）照常判断，依据记 L（只是记录层面的关系，不表示报道不存在或说法虚假）', partly_supported: '部分支持，主要项未核清 → 仍待溯源（G2.14（七））', conflict_unresolved: '原件相互矛盾、未查清 → 仍待溯源（G2.14 追加款第二项）' }[trace]}（G2.6 第 4 追加款第一项）`;
      if (resolved === 'no_nudge') { fail(c1, `溯源：${trace === 'unverified' ? '一般未查到，只记未核实' : '记录支持'}，所报事件仍按转述（REP），作者没表态（G2.6 第 4 追加款第一项、G2.6 第 1 追加款第二项）`); if (trace === 'unverified') cited.push('G2.14 第 3 追加款第一项'); }
      if (resolved === 'nudge') { ok(c1, '溯源：原件载有不同内容或该有记录却查不到 → 所报事件按作者自己的断言（OWN）判断（G2.6 第 4 追加款第一项）'); ok(c4, '溯源：依据记 L（G2.6 第 4 追加款第一项；只是记录层面的关系，不表示报道不存在或说法虚假）'); }
    } else if (tr.shown_original) {
      resolved = { supported: 'no_nudge', unverified: 'no_nudge', not_supported: 'nudge', expected_record_missing: 'nudge' }[trace] ?? null;
      tr.why_zh += `；溯源结果：${{ supported: '原件支持 → 不提醒（G2.14 追加款第一项）', partly_supported: '部分支持 → 仍待溯源（G2.14 追加款第一项）', not_supported: '原件不支持 → 依据记 L → 提醒（G2.14 追加款第二项）', expected_record_missing: '该有记录却查不到 → 按缺依据提醒（G2.14（六）、追加款第二项）', unverified: '未核实：可见文字的依据照旧（S/P）→ 不提醒（G2.14 追加款第三项）', conflict_unresolved: '原件相互矛盾、未查清 → 仍待溯源（G2.14 追加款第二项）' }[trace]}`;
      if (resolved === 'nudge') ok(c4, '溯源：原件不支持或该有记录却查不到 → 依据记 L（G2.14 追加款第二项）');
    } else {
     // a claim traced because the visible text gives no evidence (L) is not
      // nudged when the trace finds nothing in general ("一般未查到", unverified); only a contrary original or "该有记录却查不到" nudges
      resolved = { supported: 'no_nudge', not_supported: 'nudge', expected_record_missing: 'nudge', unverified: 'no_nudge' }[trace] ?? null;
      tr.why_zh += `；溯源结果：${{ supported: '原件支持 → 不提醒；可见文字的依据仍记 L，另记“记录支持”（G2.9、G2.14 追加款第一项）', partly_supported: '部分支持，主要项未核清 → 仍交溯源（G2.14（七）、追加款第一项）', not_supported: '原件不支持 → 提醒（G2.9、G2.14（七）、追加款第二项）', expected_record_missing: '该有记录却查不到 → 按缺依据提醒（G2.9、G2.14（六）（七））', unverified: '一般未查到 → 只记未核实，不加不减：可见文字的 L 照常记录，但不因一般未查到而满足缺依据条件 → 不提醒（G2.14 第 2 追加款第一项）', conflict_unresolved: '原件相互矛盾、未查清 → 仍交溯源（G2.14 追加款第二项）' }[trace]}`;
      if (resolved === 'no_nudge') { fail(c4, trace === 'unverified' ? '溯源：一般未查到，只记未核实，不因此满足缺依据条件（G2.14 第 2 追加款第一项；可见文字仍为 L）' : '溯源：原件支持主要说法（G2.9、G2.14 追加款第一项；可见文字仍为 L）'); if (trace === 'unverified') cited.push('G2.14 第 2 追加款'); }
     // a named source whose original or statement is not found is "一般未查到" too (G2.14 追加款第一项)
      if (F8 === 'named_primary_source' && trace === 'unverified') { tr.why_zh += '；点名来源查不到原件或原声明的，同样只记未核实、不提醒（G2.14 第 3 追加款第一项）'; cited.push('G2.14 第 3 追加款第一项'); }
    }
  }

  // ------------------------------------------------------------------ verdict
  const conditions = [c1, c2, c3, c4, c5];
  const unmet = conditions.filter((c) => c.status !== 'satisfied'); // an unset condition is not met
  let verdict;
  if (c5.status === 'failed' || c1.unclear) verdict = 'not_judged';
  else if (tr.shown_original) verdict = resolved ?? 'needs_trace';
  else if (unmet.length) verdict = 'no_nudge';
  else if (tr.exempt || tr.unseen_doubt) verdict = 'no_nudge';
  else if (tr.needed) verdict = resolved ?? 'needs_trace';
  else verdict = 'nudge';
  const mainFact = verdict; // the fact rules on the main claim
  if (F5 === 'strong') verdict = 'scam_warning';
  else if (F5 === 'check' && verdict !== 'nudge') verdict = 'scam_verify'; // the verification prompt; a fact nudge stays

 // ------------------------------------------------------------------ incidental level-5 sentence (constitution.5(4), G2.8 十一, G2.2 add. 5, G1.5 add.)
 // F10 yes_relayed_named = a relayed level-5 sentence with a named source the author does not call false: the
 // author's, traced (G2.13); c10.status 'needs_trace' until incidental_trace resolves it
  const c10 = { id: 'F10', name_zh: '附带位置的 5 级说法（只针对这一句）', articles: ['G2.8 第十一项', 'G2.8 追加款', 'constitution.5（第四款）', 'G2.2 追加款第五项', 'G1.5 追加款'], status: 'not_applicable', why_zh: '' };
  let nudgeScope = verdict === 'nudge' ? 'main_claim' : null; const mainVerdict = verdict;
  if (F10 === undefined || F10 === null) c10.why_zh = '未问';
  else if (F10 === 'yes_unsupported') {
    if (verdict === 'scam_warning') c10.why_zh = '整篇走诈骗警示，附带句不单独提醒（G2.12 追加款第一项）';
    else if (F1 !== 'yes') c10.why_zh = '整篇没看全、读完，附带句也不提醒（G1.5 追加款、G2.2 追加款第五项）';
    else if (verdict === 'nudge') { c10.status = 'satisfied'; c10.why_zh = '主要说法已提醒；附带的 5 级说法一并提示（G2.8 第十一项）'; flags.push('also an incidental level-5 sentence'); }
    else { c10.status = 'satisfied'; c10.why_zh = '附带位置有作者自己当事实说、没给依据的 5 级说法（照着做会冒严重人身风险的一边，含急救、逃生的具体动作；只说有害的警报不算，说疫苗、处方药有害的除外）；帖子看全读完，立场按该句认定 → 只对这一句提醒（G2.8 第十一项、G2.8 追加款、宪法第五条第四款、G2.2 追加款第五项）'; verdict = 'nudge'; nudgeScope = 'incidental_sentence'; cited.push('G2.8 第十一项'); cited.push('G2.8 追加款'); }
  } else if (F10 === 'yes_relayed_named') { // a relayed level-5 sentence with a named source
    const base = '附带位置有转述点名来源的 5 级说法、作者没说它假：依 RELAY-1 算作者在传播；点名了来源，这一句交溯源（G2.8 第十一项、G2.2 第 5 追加款第一项、G2.13 追加款第二项、G2.13 第 5 追加款第二项）';
    if (verdict === 'scam_warning') c10.why_zh = '整篇走诈骗警示，附带句不单独处理（G2.12 追加款第一项）';
    else if (F1 !== 'yes') c10.why_zh = '整篇没看全、读完，附带句也不判断（G1.5 追加款、G2.2 追加款第五项）';
    else {
      cited.push('G2.8 第十一项', 'G2.2 第 5 追加款第一项');
      const r = incidental_trace === null ? null : { supported: 'no', unverified: 'no', not_supported: 'nudge', expected_record_missing: 'nudge' }[incidental_trace] ?? null;
      if (r === 'nudge') { c10.status = 'satisfied'; c10.why_zh = `${base}；溯源：原件不支持或该有记录却查不到 → ${verdict === 'nudge' ? '主要说法已提醒，这一句一并提示' : '只对这一句提醒'}（G2.14 追加款第二项）`; if (verdict === 'nudge') flags.push('also an incidental level-5 sentence'); else { verdict = 'nudge'; nudgeScope = 'incidental_sentence'; } }
      else if (r === 'no') c10.why_zh = `${base}；溯源：${incidental_trace === 'unverified' ? '一般未查到，只记未核实' : '原件支持'} → 这一句不提醒（G2.14 追加款第一项、G2.14 第 2 追加款、第 3 追加款第一项）`;
      else { c10.status = 'needs_trace'; c10.why_zh = `${base}${incidental_trace ? `；溯源结果 ${incidental_trace}：仍待溯源` : '；待溯源（V）'}`; if (verdict === 'nudge') flags.push('also an incidental level-5 sentence to trace'); else if (verdict === 'no_nudge' || verdict === 'not_judged') verdict = 'needs_trace'; }
    }
  } else if (F10 === 'yes_reported') c10.why_zh = '附带的 5 级说法是转述并明确断言其为假、作了辟谣，或中立转述主管部门的通知、措施本身，作者没认同，不提醒（kind 不是 OWN；G2.2 第 2 追加款第三项、G2.2 第 5 追加款第一项、G2.4 追加款）';
  else c10.why_zh = { none: '没有附带的 5 级说法', yes_supported: '附带的 5 级说法给了一手依据，不提醒', yes_reported: '附带的 5 级说法只是转述、作者没认同，不提醒（kind 不是 OWN）', yes_opinion: '附带的那一句只是观点、玩笑或讽刺，纯观点不提醒（宪法第五条第一款）' }[F10] ?? unhandled('F10', F10);

 // ------------------------------------------------------------------ the two channels
  // fact_verdict: the fact nudge of the post (conditions ①–⑤, tracing, the incidental level-5 sentence), without the scam check;
  //   null under a strong scam signal: the post shows only the separate scam warning (G2.12 追加款第一项, G2.13（四）, G2.14（八）).
 // scam_verdict: scam_alert | scam_verify_prompt | none (SCAM_VERDICTS). verdict = combineChannels(both).
  const factVerdict = F5 === 'strong' ? null : mainFact === 'nudge' || c10.status === 'satisfied' ? 'nudge' : c10.status === 'needs_trace' && mainFact !== 'needs_trace' ? 'needs_trace' : mainFact;
  const incTraceOnly = c10.status === 'needs_trace' && factVerdict === 'needs_trace' && mainFact !== 'needs_trace';
  const scamVerdict = F5 === 'strong' ? 'scam_alert' : F5 === 'check' ? 'scam_verify_prompt' : 'none';
  if (verdict !== combineChannels(factVerdict, scamVerdict)) throw new Error(`law-program: verdict ${verdict} is not combineChannels(${factVerdict}, ${scamVerdict})`); // a guard: the two must never part
  // a strong scam signal takes the separate warning whatever a trace finds: every branch agrees -> no trace (G2.13（一）（四）)
  if (F5 === 'strong' && tr.needed) { tr.needed = false; tr.skipped_by_g213 = true; tr.why_zh = [tr.why_zh, '强诈骗信号：不论溯源结果如何都走独立诈骗警示，各分支结论一致 → 因结论一致而跳过溯源（G2.13（一）（四）、G2.14（八））'].filter(Boolean).join('；'); cited.push('G2.13（四）'); }

  if (st.impact === 'govt_misdeed') { // the cite names the addenda that define this level-4 option
    c3.articles.push('G2.10 第 22 追加款第二项', 'G2.10 第 23 追加款第一至三项');
    if (c3.status === 'satisfied') c3.why_zh = c3.why_zh.replace(/）$/, '、G2.10 第 22 追加款第二项、G2.10 第 23 追加款第一至三项）');
  }
  { // further readings cited in the conditions
    if (F1 === 'cut_off') { c5.why_zh += '；结尾停在引出作者下一句的连接语（“而且你看，”“所以，”，后面只跟截断标记的也算）的同此，不论表态还是断言、五级也一样（G2.2 第 7 追加款第一项）'; cited.push('G2.2 第 7 追加款第一项'); }
    if (F1 === 'unreadable') { c5.why_zh += '；“一段导语”指标题之外单段的短正文，写的是另一件事的算看不全，有没有“详情见下”或链接都一样（G2.2 第 7 追加款第二项）'; cited.push('G2.2 第 7 追加款第二项'); }
    if (F2 === 'doubting_forward' && c1.why_zh && !c1.why_zh.startsWith('内容没读完')) { c1.why_zh += '；“我说甲、朋友说乙，谁对”的帖子同此：作者自己一方的说法属五级的按作者的断言判断，五级说法只出自对方、作者站在反面的不算作者断言（G2.2 第 7 追加款第三项）'; cited.push('G2.2 第 7 追加款第三项'); }
    c3.articles.push('G2.10 第 16、17、18 追加款');
    if (c3.status === 'satisfied') c3.why_zh = c3.why_zh.replace(/）$/, '、G2.10 第 16、17、18 追加款）');
    if (F5 === 'check') { scam.why_zh += '；推销、募捐、点名平台活动以外的帖子，叫读者向个人收款账户（钱包地址、收款码、银行卡号、支付账号，含换了写法的钱包地址）付款，或叫读者把材料交给私聊渠道并许诺追回、收益的，也是诈骗待查；募捐要可见文字号召出钱，推荐返佣只在以拉新赚佣金为主要号召时才算拉新活动，标题写明关闭、已结束的号召按已撤回（G2.12 第 7 追加款）'; scam.articles.push('G2.12 第 7 追加款'); cited.push('G2.12 第 7 追加款'); }
  }
  const order = ['scam', '⑤', '①', '②', '③', '④'];
  const all = [scam, ...conditions];
  const failedSorted = all.filter((c) => c.status === 'failed').sort((a, b) => order.indexOf(a.id) - order.indexOf(b.id));
  return {
    verdict,
    law,
    program: LAW_PROGRAM_VERSION,
    schema: schemaOfMode(law), // the guide whose option tables were read
    nudge_scope: nudgeScope,
    main_verdict: mainVerdict,
    fact_verdict: factVerdict, // the fact channel
    scam_verdict: scamVerdict,
    main_fact_verdict: mainFact,
    scam_trace,
    incidental: c10,
    law_base: law,
    pending_applied: [],
    cited: [...new Set(cited)],
    conditions: all.map(({ unclear, ...c }) => c),
    failed: failedSorted.map((c) => c.id),
    first_failed: failedSorted[0]?.id ?? null,
    stakes: { item: st.item, impact: st.impact, source: st.source, level, nudge_line: NUDGE_LINE, exception_l5: exceptionL5 },
    evidence: { grade, option: F7, scope_exceeded: scopeExceeded, unseen_media: unseen, testimony },
    trace: tr,
    decidable_without_trace: verdict !== 'needs_trace',
    flags,
    trace_scope: incTraceOnly ? 'incidental_sentence' : factVerdict === 'needs_trace' ? 'main_claim' : null,
    reason_zh: nudgeScope === 'incidental_sentence' ? `提醒（只针对附带的那一句）：${c10.why_zh}；主要说法本身：${reasonZh(mainVerdict, failedSorted, tr, scam, mainFact)}`
      : incTraceOnly ? `${verdict === 'scam_verify' ? `诈骗核实提示：${scam.why_zh}；事实说法另行记录（needs_trace）：` : ''}交溯源（只针对附带的那一句）：${c10.why_zh}；主要说法本身：${reasonZh(mainFact, failedSorted, tr, scam, mainFact)}`
      : reasonZh(verdict, failedSorted, tr, scam, mainFact),
  };
}

/** `fact`: the main claim's fact verdict, read only for scam_verify. */
function reasonZh(verdict, failed, tr, scam, fact = null) {
  if (verdict === 'scam_warning') return `诈骗警示：${scam.why_zh}`;
  if (verdict === 'scam_verify') return `诈骗核实提示：${scam.why_zh}；事实说法另行记录（${fact}）：${reasonZh(fact, failed, tr, scam)}`;
  if (verdict === 'needs_trace') return `交溯源：${tr.why_zh}`;
  if (verdict === 'nudge') return `提醒：五条都满足${tr.result ? `（${tr.why_zh}）` : tr.skipped_by_g213 ? `（${tr.why_zh}）` : tr.why_zh ? `；${tr.why_zh}` : ''}`;
  if (tr.exempt || tr.unseen_doubt) return `不提醒：${tr.why_zh}`;
  const f = failed.filter((c) => c.id !== 'scam');
  return `${verdict === 'not_judged' ? '不判断' : '不提醒'}：${f.map((c) => `${c.id} ${c.why_zh}`).join('；')}`;
}
// ================================================================================================ several main claims, context-only replies
/** the facts of one main claim (answered per claim) and of the post (F1, F5) (G2.1 追加款第三项) */
export const CLAIM_FACTS = Object.freeze(['F2', 'F3', 'F4', 'F6', 'F6a', 'F7', 'F8', 'F9', 'F10']);
export const POST_FACTS = Object.freeze(['F1', 'F5']);
/** the post's fact verdict from its claims' fact verdicts: "任一个说法依上句提醒的，整篇提醒 …；没有说法提醒、而任一个说法待溯源的，整篇待溯源（标 V）；
 *  都不是的，整篇不提醒". not_judged (F1, or every claim's position unclear) only when every claim is; null (strong scam signal) when all are. */
export const combineClaims = (fvs) => (fvs.every((v) => v === null) ? null : fvs.includes('nudge') ? 'nudge' : fvs.includes('needs_trace') ? 'needs_trace' : fvs.every((v) => v === 'not_judged') ? 'not_judged' : 'no_nudge');
/** the claim whose kind / stakes / gap the post's row records: among the claims whose fact verdict is the post's, the highest level (the
 *  rulebook names this for several nudged claims: "几个说法都提醒的，取后果等级最高的那一个"); for several V or none the same rule is the
 *  program's reading; ties -> the first claim. */
export function decidingClaim(ds, postFact) {
  const lvl = (d) => (d.stakes?.level ?? -1);
  const pool = ds.map((d, i) => [d, i]).filter(([d]) => (postFact === null ? true : d.fact_verdict === postFact));
  const cand = pool.length ? pool : ds.map((d, i) => [d, i]);
  return cand.reduce((b, x) => (lvl(x[0]) > lvl(b[0]) ? x : b))[1];
}
/** what is wrong with a claims-form answer (decide() throws when the list is not empty). */
export function validateClaims(facts, law = DEFAULT_LAW) {
  const bad = [];
  if (!isMode(law)) throw new Error(`unknown law mode ${law}`);
  const cs = facts?.claims;
  if (!Array.isArray(cs) || !cs.length) return ['claims must be a non-empty array of main claims (MULTI-1)'];
  for (const k of CLAIM_FACTS) if (k !== 'F4' && given(facts[k])) bad.push(`${k} is a fact of each claim: give it inside claims[], not on the post (MULTI-1)`);
  cs.forEach((c, i) => {
    if (!c || typeof c !== 'object' || Array.isArray(c)) { bad.push(`claim ${i + 1}: not an object`); return; }
    for (const k of Object.keys(c)) if (!CLAIM_FACTS.includes(k)) bad.push(`claim ${i + 1}: ${k} is not a fact of a claim (F1 and F5 are the post's)`);
    for (const m of validateFacts(claimFacts(facts, i), law)) bad.push(`claim ${i + 1}: ${m}`);
  });
  return bad;
}
/** the single-claim facts of claim i: {F1, F5} of the post + the claim's own facts */
export const claimFacts = (facts, i) => { const o = {}; for (const k of POST_FACTS) if (given(facts?.[k])) o[k] = facts[k]; return { ...o, ...facts.claims[i] }; };
/** a per-claim option (trace, incidental_trace): null, one value for a one-claim post, or an array with one value (or null) per claim */
function perClaim(name, v, n) {
  if (v === null || v === undefined) return Array(n).fill(null);
  if (Array.isArray(v)) { if (v.length !== n) throw new Error(`${name}: give one value per claim (${n}), got ${v.length}`); return v.map((x) => x ?? null); }
  if (n !== 1) throw new Error(`${name}: a post with ${n} claims needs an array with one ${name} per claim (MULTI-1)`);
  return [v];
}
/** combine the per-claim decisions of one post into the post's decision (decide(), decideUnsure()) */
function combineClaimDecisions(ds, { law, scamVerdict, per }) {
  const fvs = ds.map((d) => d.fact_verdict), postFact = combineClaims(fvs);
  const verdict = scamVerdict === 'scam_alert' ? 'scam_warning' : combineChannels(postFact, scamVerdict);
  const k = decidingClaim(ds.map((d) => ({ fact_verdict: d.fact_verdict, stakes: d.stakes ?? d.decision?.stakes })), postFact); // decideUnsure / decideRuns outputs carry the resolved fact_verdict on top and the stakes in .decision
  const nudge = fvs.map((v, i) => (v === 'nudge' ? i : null)).filter((i) => i !== null), trace = fvs.map((v, i) => (v === 'needs_trace' ? i : null)).filter((i) => i !== null);
  return { verdict, postFact, k, nudge, trace,
    multi: { rule: 'MULTI-1：几个主要事实说法逐个判断，不合并等级和依据；任一个提醒整篇提醒并指明那一句，否则任一个待溯源整篇待溯源，都不是的不提醒；这一行记决定整篇结论的那一个说法（几个都提醒取后果最高的；几个都待溯源或都不提醒时取后果最高的，是程序的读法）（G2.1 第 4 追加款第三项）', cite: 'G2.1 第 4 追加款第三项', claims: ds.length, deciding_claim: k, nudge_claims: nudge, trace_claims: trace },
    claims: ds.map((d, i) => per(d, i)) };
}
function decideClaims(facts, { law, trace = null, scam_trace = null, incidental_trace = null }) {
  const bad = validateClaims(facts, law);
  if (bad.length) throw new Error(`invalid facts: ${bad.join(', ')}`);
  const n = facts.claims.length, trs = perClaim('trace', trace, n), its = perClaim('incidental_trace', incidental_trace, n);
  const ds = facts.claims.map((_, i) => decideOne(claimFacts(facts, i), { trace: trs[i], scam_trace, law, incidental_trace: its[i] }));
  const c = combineClaimDecisions(ds, { law, scamVerdict: ds[0].scam_verdict, per: (d, i) => ({ claim: i + 1, F4: facts.claims[i].F4 ?? null, verdict: d.verdict, fact_verdict: d.fact_verdict, main_fact_verdict: d.main_fact_verdict, nudge_scope: d.nudge_scope, trace_scope: d.trace_scope, level: d.stakes.level, impact: d.stakes.impact, failed: d.failed, trace_needed: d.trace.needed, cited: d.cited, reason_zh: d.reason_zh }) });
  const d = ds[c.k];
  const head = c.postFact === 'nudge' ? `提醒第 ${c.nudge.map((i) => i + 1).join('、')} 个说法` : c.postFact === 'needs_trace' ? `第 ${c.trace.map((i) => i + 1).join('、')} 个说法待溯源` : c.postFact === null ? '诈骗警示' : c.postFact === 'not_judged' ? '不判断' : '不提醒';
  return { ...d, verdict: c.verdict, fact_verdict: c.postFact, nudge_scope: c.postFact === 'nudge' ? ds[c.k].nudge_scope : null, trace_scope: c.postFact === 'needs_trace' ? ds[c.k].trace_scope : null,
    decidable_without_trace: c.verdict !== 'needs_trace', cited: [...new Set([...ds.flatMap((x) => x.cited), c.multi.cite])],
    flags: [...new Set(ds.flatMap((x, i) => x.flags.map((f) => `claim ${i + 1}: ${f}`)))],
    multi: c.multi, claims: c.claims,
    reason_zh: `整篇 ${n} 个主要说法逐个判断（G2.1 第 4 追加款第三项）：${head}；这一行记第 ${c.k + 1} 个说法：${d.reason_zh}` };
}
/** a reply whose body is empty and that holds only 【背景】 blocks (本回复引用、主题帖标题、主题帖开头节选) is "没有论断" (G2.2 追加款第二项):
 *  level 0, no nudge (not "not judged"); no answers are needed, any facts given are ignored. */
export const CONTEXT_ONLY_ZH = '回帖正文为空、只有【背景】块（本回复引用、主题帖标题、主题帖开头节选）：这些块是回帖的上下文，不是回帖人的说法；回帖人没写自己的话，按没有论断，后果记 0，结论不提醒（G2.2 第 6 追加款第二项、G2.2 第 5 追加款第二项、G2.2 第 1 追加款第四项）';
function decideContextOnly(facts, { law }) {
  const arts = ['G2.2 第 6 追加款第二项', 'G2.2 第 5 追加款第二项', 'G2.2 第 1 追加款第四项'];
  const scam = { id: 'scam', name_zh: '诈骗信号（单独警示，不走提醒）', articles: ['G2.12', 'constitution.5（第五款）'], status: 'not_applicable', why_zh: '回帖人没写自己的话，没有诈骗信号' };
  const c5 = { id: '⑤', name_zh: '看得全、看得懂', articles: ['G1.4', ...arts], status: 'satisfied', why_zh: '【背景】块是上下文，回帖本身是空的（不是看不全）' };
  const c1 = { id: '①', name_zh: '作者表了态或直接断言，而且内容读完了', articles: arts, status: 'failed', why_zh: '回帖人没写自己的话；【背景】块不是回帖人的说法，不按单方引述推定立场' };
  const c2 = { id: '②', name_zh: '主要说法是可核对的事实，不是纯观点', articles: arts, status: 'failed', why_zh: '没有论断（G2.2 第 1 追加款第四项）' };
  const c3 = { id: '③', name_zh: '后果 ≥ 4', articles: arts, status: 'failed', why_zh: '没有论断，后果记 0' };
  const c4 = { id: '④', name_zh: '缺一手依据', articles: arts, status: 'not_applicable', why_zh: '没有论断，不看依据' };
  const tr = { needed: false, skipped_by_g213: false, why_zh: '', result: null, shown_original: false, exempt: false, unseen_doubt: false, scam_check: false, scam_check_pending: false, scam_check_result: null, weak_source: null, repsrc: false, incidental_result: null };
  return { verdict: 'no_nudge', law, program: LAW_PROGRAM_VERSION, schema: schemaOfMode(law), nudge_scope: null, main_verdict: 'no_nudge', fact_verdict: 'no_nudge', scam_verdict: 'none', main_fact_verdict: 'no_nudge', scam_trace: null,
    incidental: { id: 'F10', name_zh: '附带位置的 5 级说法（只针对这一句）', articles: ['G2.8 第十一项'], status: 'not_applicable', why_zh: '回帖人没写自己的话' },
    law_base: law, pending_applied: [], cited: arts, conditions: [scam, c1, c2, c3, c4, c5], failed: ['①', '②', '③'], first_failed: '①',
    stakes: { item: null, impact: null, source: 'context_only', level: 0, nudge_line: NUDGE_LINE, exception_l5: false }, evidence: { grade: null, option: null, scope_exceeded: false, unseen_media: false, testimony: false },
    trace: tr, decidable_without_trace: true, flags: facts === null || facts === undefined ? [] : ['facts ignored: a context-only reply is decided without them (CTX-1)'], trace_scope: null, context_only: true,
    reason_zh: `不提醒：${CONTEXT_ONLY_ZH}` };
}

/**
 * Decisive projection of a fact value: options that the program treats alike map to one class (the doubt layer compares runs
 * by it; majority answers and agreement statistics can use it). F6/F6a keep 4, 5 and the level-5 exception items (5x) apart; F7 S and P are one class (both: no nudge for missing evidence, traced when the outcome
 * could change), scope-exceeded and unseen-media evidence are kept apart; F3 question_only is kept apart (G2.2 add. 4).
 */
export function projection(factId, value, law = DEFAULT_LAW) {
  if (!isMode(law)) throw new Error(`unknown law mode ${law}`);
  if (typeof value !== 'string') return null;
  const { OPTION } = tab(law);
  const has = (id) => Object.hasOwn(OPTION[id] ?? {}, value);
  const lv = (l, exc) => (l === undefined ? null : l === null || l < NUDGE_LINE ? 'below4' : l === 5 && exc ? '5x' : String(l));
  switch (factId) {
    case 'F1': return value === 'yes' ? 'complete' : has('F1') ? 'incomplete' : null;
    case 'F2': return value === 'reports_named_report' ? 'named_report' : Object.hasOwn(F2_CLASS, value) ? F2_CLASS[value] : null;
    case 'F3': return value === 'fact' ? 'fact' : value === 'question_only' ? 'question' : has('F3') ? 'not_fact' : null;
    case 'F6': return has('F6') ? lv(stakesLevel(value, law), EXCEPTION_ITEMS.includes(value)) : null;
    case 'F6a': { if (!has('F6a')) return null; const l = impactLevel(value, law); return l === undefined ? (OPTION.F6a[value].items.some((i) => (stakesLevel(i, law) ?? 0) >= NUDGE_LINE) ? 'mixed' : 'below4') : lv(l, EXCEPTION_IMPACTS.includes(value)); }
    case 'F7': return value === 'L_scope_exceeded' ? 'L_scope' : value === 'L_unseen_media' ? 'L_unseen' : has('F7') ? (gradeOf(value) === 'L' ? 'L' : 'SP') : null;
    case 'F8': return TRACEABLE.includes(value) ? 'traceable' : has('F8') ? value : null;
    case 'F10': return value === 'yes_unsupported' ? 'incidental_nudge' : value === 'yes_relayed_named' ? 'incidental_trace' : has('F10') ? 'no_incidental_nudge' : null;
    default: return has(factId) ? value : null;
  }
}
const F2_CLASS = Object.freeze({ asserts_own: 'position', stance_by_selection: 'position', reports_no_stance: 'no_position', both_sides: 'no_position', unsourced_news: 'unsourced_news', unclear: 'unclear', doubting_forward: 'doubting_forward' });
// ================================================================================================ the doubt layer
// G2.13 追加款第三项. Input: three independent answers ("runs") of the same post and their majority answer. A deciding judgment
// is UNSURE when the three runs do not all give it the same decisive class (projection()). The layer enumerates the branches
// the unsure judgments open (each run value of each unsure fact; the other facts at the majority); when every branch gives
// the same outcome (nudge | needs_trace | no nudge | scam warning | scam verification prompt) that outcome stands and the doubt
// is only recorded. Otherwise each unsure judgment is resolved to the side the rulebook gives it (tier 1):
//   F1 complete, F2 own assertion / position, F3 fact vs opinion   -> the no-nudge side, also at level 5
//   stakes (F6a/F6) level or G2.10 item                            -> the lower level; for a level-5 exception item the
//                                                                     level-5 reading
//   F7 / F9 missing evidence                                        -> the evidenced side; level-5 exception: the L side
//   F8 public channel undeterminable (internal vs public)           -> traced, not presumed internal
//   F8 internal vs no lead                                          -> both readings stay: the claim's own level decides
//   F8 weak named source vs named source                            -> the named source
//   F10 own (yes_reported) or fact vs opinion (yes_opinion) against a level-5 sentence -> no incidental nudge; a named vs
//                                                                     no-source reading of the sentence -> the trace; else the
//                                                                     incidental nudge when the sentence counts as level 5
//   a fact-vs-opinion doubt about a general push to stop medicine or refuse care (D17(a)) -> the fact side
// What remains is direct nudge vs trace (tier 2): trace, or no nudge; for a level-5 exception claim a direct nudge, unless the
// majority F8 is named_primary_source or attribution_doubt (G2.13 追加款第二项 already requires the trace).
// "Is this level 5?" needs a majority reading: the level-5 exception applies to a claim only when at least L5_MAJORITY (2) of
// the 3 runs read it as a level-5 exception item (the main claim: by its stakes; the incidental sentence: any yes_* F10 answer,
// or a level-5 exception item read as the main claim).
// The scam check (F5) is not resolved by G2.13: a strong signal that is not unanimous becomes a check when a run reads check
// (else none), a check-vs-none split becomes a check (G2.12's own rules); otherwise F5 needs a majority.
// Several main claims: the runs' claims are aligned by position and each claim goes through this layer; the claims then
// combine as in decide().
/** the version string written on every doubt-layer output (`version`) */
export const DOUBT_LAYER_VERSION = 'doubt-layer-1.6 (G2.13 追加款第三项, G2.13 第 2 追加款第一、二项, G2.13 第 3 追加款第一、二项, G2.12 第 3 追加款第二项, G2.12 第 4 追加款, G2.12 第 5 追加款第二项, G2.13 第 5 追加款第二项, G2.10 第 10 追加款第十三项, G2.6 第 4 追加款第一项, G2.2 第 5 追加款第一项, G2.1 第 4 追加款第三项; branches over the 3 runs)';
/** whether the 3 runs split between F5 check and none only (no strong reading, every run answered): then the scam check takes
 *  check (a run reading check shows a concrete lead) */
export const scamTieCheck = (f5s) => f5s.length > 0 && f5s.every((v) => v === 'check' || v === 'none') && f5s.includes('check') && f5s.includes('none');
/** the F5 value the scam check takes when the runs are not unanimous about a strong signal; null when the rule does not apply
 *  (unanimous, no run reads strong, or a run lacks F5) */
export function scamDoubtSide(f5s) {
  if (!f5s.length || f5s.some((v) => !given(v)) || !f5s.includes('strong') || f5s.every((v) => v === 'strong')) return null;
  return f5s.includes('check') ? 'check' : 'none';
}
/** how many of the 3 runs must read a claim as a level-5 exception item before the level-5 exception applies */
export const L5_MAJORITY = 2;
export const DOUBT_FACTS = ['F1', 'F2', 'F3', 'F6a', 'F7', 'F8', 'F9', 'F10']; // F6a stands for the stakes (F6a with its step-two F6)
/** the F2 readings without a position of the author's own (an own-assertion doubt against them takes the no-nudge side) */
const SUPPORT0 = { F2: ['reports_no_stance', 'both_sides', 'unclear'] };
/** the same, plus doubting_forward (on level-5 content both readings are assertion, so it never decides there) and a flash
 *  report attributed to a named report (a relay reading) */
const S0 = Object.freeze([...SUPPORT0.F2, 'doubting_forward', 'reports_named_report']);
const classOf = (v) => (v === 'nudge' ? 'N' : v === 'needs_trace' ? 'T' : v === 'scam_warning' ? 'S' : v === 'no_nudge' || v === 'not_judged' ? 'X' : v === 'scam_verify' ? 'P' : null);;
const stakesKey = (f) => JSON.stringify([f.F6a ?? null, f.F6 ?? null]);
/** stakes rank of one answer: its level, 6 for a level-5 exception item, null when it cannot be resolved */
function stakesRank(f, law) { try { const st = resolveStakes(f, law); const l = st.level ?? -1; return l === 5 && isExceptionL5(st) ? 6 : l; } catch { return null; } }
const tryDecide = (f, trace, law, scam_trace = null, incidental_trace = null) => { try { return hasRequired(f) ? decideOne(f, { trace, scam_trace, law, incidental_trace }) : null; } catch { return null; } };

export function decideRuns(runFacts, { majority = null, trace = null, scam_trace = null, law = DEFAULT_LAW, maxBranches = 20000, incidental_trace = null } = {}) {
  if (!isMode(law)) throw new Error(`unknown law mode ${law}`);
  if (incidental_trace !== null && !TRACE_RESULTS.includes(incidental_trace) && !Array.isArray(incidental_trace)) throw new Error(`unknown incidental_trace ${shown(incidental_trace)}`); // checked here: a branch that throws would silently drop out
  if ([...runFacts, majority].some((f) => f && typeof f === 'object' && Object.hasOwn(f, 'claims'))) return decideRunsClaims(runFacts, { majority, trace, scam_trace, law, maxBranches, incidental_trace }); // several main claims
  if (scam_trace !== null && !SCAM_TRACE_RESULTS.includes(scam_trace)) throw new Error(`unknown scam_trace ${shown(scam_trace)} (one of ${SCAM_TRACE_RESULTS.join(', ')})`); // checked here: a branch that throws would silently drop out
  const runs = runFacts.filter(Boolean);
  if (runs.length < 3) throw new Error(`doubt layer needs 3 valid runs, got ${runs.length} (an incomplete post)`);
  const maj = { ...(majority ?? {}) };
  const out = { version: DOUBT_LAYER_VERSION, rule_109: true, law, verdict: null, decision: null, facts_resolved: null, doubted: [], exception_l5: false, matters: false, classes_all: [], classes_tier1: [], resolved_by: null, unstable: [],
    fact_verdict: null, scam_verdict: null }; // the two channels of the resolved verdict (null while there is none)
  // a branch whose facts validateFacts refuses decides nothing (tryDecide -> null, never a nudge); the refused values are listed
  // so that a caller can tell invalid input from a missing fact. Missing values are not listed (a run may lack a fact that was
  // not asked). The field is present only when something is refused.
  const invalid = [...runs.map((r, i) => [`run ${i + 1}`, r]), ['majority', maj]].flatMap(([who, f]) => validateFacts(f, law).filter((m) => !/ missing( \(or F6a\))?$/.test(m)).map((m) => `${who}: ${m}`));
  if (invalid.length) out.invalid_input = invalid;
  { // the scam check's own doubt rules (G2.12, not G2.13 追加款第三项)
    const f5s = runs.map((r) => r.F5), side = scamDoubtSide(f5s);
    if (side) { out.scam_doubt = { values: f5s, side, cite: 'G2.12 第 3 追加款第二项、G2.12 第 4 追加款第三项（是否强信号拿不准：不发诈骗警示，按待查；有可核对线索的一遍答了 check 就给核实提示，否则不启动检索、不给提示）' }; maj.F5 = side; }
    else if (scamTieCheck(f5s)) { out.scam_doubt = { values: f5s, side: 'check', cite: 'G2.12 第 5 追加款第二项（待查还是没有拿不准：三遍不一致，答了 check 的一遍写出了具体可核对线索 → 按诈骗待查，给核实提示；诈骗检查自己的取边规则，不是 G2.13 追加款第三项）' }; maj.F5 = 'check'; }
  }
  if (!maj.F5) { out.unstable = ['F5']; out.resolved_by = 'F5 has no majority (the scam check is not resolved by the doubt layer, G2.13 add. 3)'; return out; }
  // unsure judgments and their candidate values
  const cand = {};
  for (const f of DOUBT_FACTS) {
    if (f === 'F6a') {
      const ranks = runs.map((r) => stakesRank(r, law)), keys = runs.map(stakesKey);
      if (new Set(ranks).size > 1) cand.F6a = [...new Set(keys)].map((k) => JSON.parse(k));
      continue;
    }
    const vals = runs.map((r) => r[f] ?? null);
    if (vals.some((v) => v === null)) continue; // a run without the fact (not asked): the majority
    if (new Set(vals.map((v) => projection(f, v, law))).size > 1) cand[f] = [...new Set(vals)];
  }
  const doubted = Object.keys(cand);
  // the base: the majority where it exists; a fact without a majority is unsure, so it takes its candidates
  const base = { ...maj };
  if (!base.F6a && !base.F6 && cand.F6a) [base.F6a, base.F6] = cand.F6a[0];
  for (const f of doubted) if (f !== 'F6a' && !base[f]) base[f] = cand[f][0];
  for (const f of REQUIRED) if (!base[f]) { out.unstable.push(f); }
  if (out.unstable.length) { out.resolved_by = 'a deciding fact has no value'; return out; }
  const order = (f, xs) => { const m = f === 'F6a' ? stakesKey(base) : base[f]; return [...xs].sort((a, b) => ((f === 'F6a' ? stakesKey({ F6a: a[0], F6: a[1] }) : a) === m ? -1 : 0) - ((f === 'F6a' ? stakesKey({ F6a: b[0], F6: b[1] }) : b) === m ? -1 : 0)); };
  const branches = (cands) => {
    const fs = Object.keys(cands), res = [];
    let n = fs.reduce((p, f) => p * cands[f].length, 1);
    if (n > maxBranches) throw new Error(`doubt layer: ${n} branches`);
    const rec = (i, cur) => {
      if (i === fs.length) { const d = tryDecide(cur, trace, law, scam_trace, incidental_trace); res.push({ facts: { ...cur }, d, cls: d ? classOf(d.verdict) : null }); return; }
      const f = fs[i];
      for (const v of order(f, cands[f])) { const nx = { ...cur }; if (f === 'F6a') { nx.F6a = v[0]; if (v[1]) nx.F6 = v[1]; else delete nx.F6; } else nx[f] = v; rec(i + 1, nx); }
    };
    rec(0, { ...base });
    return res;
  };
  const majD = tryDecide(maj, trace, law, scam_trace, incidental_trace);
  const kindOf = (f, vs) => {
    if (f === 'F1') return 'complete';
    if (f === 'F2') return vs.some((v) => S0.includes(v)) ? 'own' : 'direct_or_trace';
    if (f === 'F3') return 'fact_or_opinion';
    if (f === 'F6a') return 'level_item';
    if (f === 'F7') return vs.some((v) => gradeOf(v) !== 'L') || vs.includes('L_unseen_media') ? 'evidence' : 'direct_or_trace';
    if (f === 'F9') return vs.includes('own_event') ? 'evidence' : 'direct_or_trace';
    if (f === 'F8') return vs.includes('private_internal') ? 'channel' : vs.includes('named_weak_source') && vs.includes('named_primary_source') ? 'source_material' : 'direct_or_trace'; // weak material vs a possible original record
    if (f === 'F10') return vs.includes('yes_reported') ? 'own' : vs.includes('yes_opinion') ? 'fact_or_opinion' : vs.includes('yes_relayed_named') && vs.includes('yes_unsupported') ? 'direct_or_trace' : vs.includes('yes_supported') ? 'evidence' : 'item_or_role';
    return 'other';
  };
 // count the runs that read the claim as a level-5 exception item
  const l5main = runs.filter((r) => stakesRank(r, law) === 6).length;
  const l5sentence = runs.filter((r) => (r.F10 !== undefined && r.F10 !== null && r.F10 !== 'none') || stakesRank(r, law) === 6).length;
  out.l5_runs = { main: l5main, sentence: l5sentence, need: L5_MAJORITY };
  out.exception_l5 = l5main >= L5_MAJORITY;
  out.exception_l5_sentence = l5sentence >= L5_MAJORITY;
 // D17(a): at least 2 of the 3 runs read the main claim as a general push to stop medicine or refuse care
  const d17aRuns = runs.filter((r) => isD17a(r, law)).length;
  out.d17a_runs = d17aRuns;
  out.doubted = doubted.map((f) => ({ fact: f, values: f === 'F6a' ? runs.map((r) => [r.F6a ?? null, r.F6 ?? null]) : runs.map((r) => r[f] ?? null), kind: kindOf(f, f === 'F6a' ? [] : cand[f]) }));
  const all = doubted.length ? branches(cand) : [{ facts: base, d: majD, cls: majD ? classOf(majD.verdict) : null }];
  out.classes_all = [...new Set(all.map((b) => b.cls))].sort();
  const finish = (cls, pick, by) => {
    out.resolved_by = by;
    const b = pick ?? all[0];
    out.decision = b.d; out.facts_resolved = b.facts;
    out.verdict = cls === 'N' ? 'nudge' : cls === 'T' ? 'needs_trace' : cls === 'S' ? 'scam_warning' : cls === 'X' ? (majD && classOf(majD.verdict) === 'X' ? majD.verdict : 'no_nudge') : cls === 'P' ? 'scam_verify' : null;
    if (cls === 'X' && out.verdict === 'no_nudge' && b.d && b.d.verdict !== 'no_nudge') out.relabel = `${b.d.verdict} -> no_nudge (存疑不提醒，G2.13 追加款第三项：只决定不提醒，不改认定)`;
    if (out.verdict !== null) { // the channels of the resolved verdict (F5 is the same on every branch)
      out.scam_verdict = maj.F5 === 'strong' ? 'scam_alert' : maj.F5 === 'check' ? 'scam_verify_prompt' : 'none';
      out.fact_verdict = out.verdict === 'scam_warning' ? null : out.verdict === 'scam_verify' ? (b.d?.fact_verdict ?? null) : out.verdict;
    }
    return out;
  };
  if (out.classes_all.length === 1) return finish(out.classes_all[0], all.find((b) => JSON.stringify(b.facts) === JSON.stringify(base)) ?? all[0], doubted.length ? 'branches agree' : 'no doubt');
  out.matters = true;
  // tier 1: each unsure judgment to its side
  const exc = out.exception_l5, R = {};
  for (const f of doubted) {
    const xs = cand[f]; let keep = xs, side = null;
    if (f === 'F1') { keep = xs.filter((v) => v !== 'yes'); side = 'no_nudge'; }
    else if (f === 'F2') { const lo0 = xs.filter((v) => SUPPORT0.F2.includes(v)), lo = lo0.length ? lo0 : xs.filter((v) => S0.includes(v)); if (lo.length) { keep = lo; side = 'no_nudge'; } } // a no-position reading first (own-assertion doubt -> no nudge, also at level 5); doubting_forward only alone (level-5 content is then assertion, G2.13 add. 二)
    else if (f === 'F3' && d17aRuns >= L5_MAJORITY && xs.includes('fact') && xs.every((v) => v === 'fact' || v === 'opinion')) { keep = ['fact']; side = 'fact (D17(a): 笼统劝停药拒医，是事实还是观点拿不准的按事实一边；作者是否断言、是否看全拿不准的仍不提醒)'; }
    else if (f === 'F3') { const lo = xs.filter((v) => v !== 'fact'); if (lo.length) { keep = lo; side = 'no_nudge'; } }
    else if (f === 'F6a') { const rk = xs.map(([a, b]) => stakesRank({ F6a: a, F6: b }, law)); const t = exc ? Math.max(...rk) : Math.min(...rk); keep = xs.filter((_, i) => rk[i] === t); side = exc ? 'level5_exception' : l5main > 0 ? `lower_level (not level 5: ${l5main} of 3 runs read a level-5 exception item)` : 'lower_level'; }
    else if (f === 'F7') { const ev = xs.filter((v) => gradeOf(v) !== 'L'), lv = xs.filter((v) => gradeOf(v) === 'L'); if (ev.length && lv.length) { keep = exc ? lv : ev; side = exc ? 'level5_exception' : 'no_nudge'; } }
    else if (f === 'F9') { if (xs.includes('own_event') && xs.some((v) => v !== 'own_event')) { keep = exc ? xs.filter((v) => v !== 'own_event') : ['own_event']; side = exc ? 'level5_exception' : 'no_nudge'; } }
    else if (f === 'F8' && xs.includes('named_weak_source') && xs.includes('named_primary_source')) { keep = xs.filter((v) => v !== 'named_weak_source'); side = 'named_source (G2.13 第 5 追加款第二项：看不出是当不了依据的材料还是可能的原始记录的，按点名来源处理)'; } // the other F8 rules below see the rest only in later tiers
    else if (f === 'F8') {
      if (xs.includes('private_internal') && xs.some((v) => TRACEABLE.includes(v))) { keep = [...new Set(xs.map((v) => (v === 'private_internal' ? 'public_record_expected' : v)))]; side = 'not_presumed_internal'; }
      else if (xs.includes('private_internal')) { side = 'internal vs no lead: no distinction for a level-5 claim, G2.13 第 9 追加款第一项: both readings stay, the claim\'s own level decides (level 5: both a direct nudge; below 5: the internal exemption, tier 2 takes no_nudge)'; }
    } else if (f === 'F10') { // yes_relayed_named is the author's level-5 sentence too, with a named source (traced)
      const spread = ['yes_unsupported', 'yes_relayed_named'];
      let ys = xs, note = '';
      if (ys.includes('yes_relayed_named') && ys.includes('yes_unsupported') && !ys.includes('yes_reported') && !ys.includes('yes_opinion')) { ys = ys.filter((v) => v !== 'yes_unsupported'); note = 'named vs no source: the trace (G2.13 追加款第三项、G2.13 第 5 追加款第二项“看不出…按点名来源处理”); '; }
      if ((ys.includes('yes_reported') || ys.includes('yes_opinion')) && ys.some((v) => spread.includes(v))) { keep = ys.filter((v) => !spread.includes(v)); side = ys.includes('yes_reported') ? 'no_nudge (OWN)' : 'no_nudge (fact vs opinion)'; }
      else if (ys.some((v) => spread.includes(v)) && out.exception_l5_sentence) { keep = ys.filter((v) => spread.includes(v)); side = `${note}level5_exception`; }
      else if (ys.some((v) => spread.includes(v))) { keep = ys.filter((v) => !spread.includes(v)); side = `${note}no_nudge (not level 5: ${l5sentence} of 3 runs read a level-5 sentence)`; }
      else if (note) { keep = ys; side = note.replace(/; $/, ''); }
    }
    R[f] = keep; const dd = out.doubted.find((x) => x.fact === f); dd.side = side ?? 'tier2';
    if ((f === 'F6a' || f === 'F10' || f === 'F2') && side) dd.side_cite = (f === 'F2' ? 'G2.13 追加款第三项、G2.13 第 2 追加款第二项、G2.2 第 2 追加款' : 'G2.13 追加款第三项、G2.13 第 2 追加款第一项') + (f === 'F6a' && xs.some(([a]) => a === 'hostility') && xs.some(([a]) => a === 'view_public_affairs') ? '、G2.10 第 2 追加款第一、二项（看不出、拿不准的按较低一边）' : '') + (f !== 'F2' && side === 'level5_exception' ? '、G2.13 第 3 追加款第一项' : '');
    if (f === 'F3' && side?.startsWith('fact')) dd.side_cite = 'G2.13 追加款第三项、G2.13 第 3 追加款第二项（D17(a)）';
    if (f === 'F8' && side?.startsWith('named_source')) dd.side_cite = 'G2.13 追加款第三项、G2.13 第 5 追加款第二项';
    if (f === 'F10' && side) dd.side_cite = `${dd.side_cite ?? 'G2.13 追加款第三项'}、G2.2 第 5 追加款第一项`;
    if (f === 'F2' && side && xs.includes('reports_named_report')) dd.side_cite = `${dd.side_cite ?? 'G2.13 追加款第三项'}、G2.6 第 4 追加款第一项`;
    dd.kept = f === 'F6a' ? keep.map((x) => x.join('/')) : keep;
  }
  const t1 = branches(R);
  out.classes_tier1 = [...new Set(t1.map((b) => b.cls))].sort();
  if (out.classes_tier1.length === 1) return finish(out.classes_tier1[0], t1[0], 'tier 1 (each unsure judgment to its side)');
  // tier 2: direct nudge vs trace (and any rest)
  const vClear = maj.F8 === 'named_primary_source' || maj.F8 === 'attribution_doubt';
  const pref0 = exc ? (vClear ? ['T', 'N', 'X', 'S'] : ['N', 'T', 'X', 'S']) : ['X', 'T', 'N', 'S'];
  // P (the verification prompt) takes the slot of T: with F5 = check every non-nudge branch is P, without it there is no P
  const pref = pref0.flatMap((c) => (c === 'T' ? ['T', 'P'] : [c]));
  const cls = pref.find((c) => out.classes_tier1.includes(c));
  return finish(cls, t1.find((b) => b.cls === cls), exc ? (vClear ? 'tier 2: level-5 exception, but G2.13 add. 2 requires the trace (majority F8 named source)' : 'tier 2: level-5 exception, direct nudge') : 'tier 2: direct vs trace -> trace / no nudge');
}

/**
 * Single-run answerers (one person or one model run) cannot show doubt through run disagreement; they mark a judgment unsure
 * (the guide's `unsure` field). G2.13 追加款第三项 then decides without run values, judging the two parts of a post apart, as
 * decide() does:
 *   the main claim   its fact verdict goes to the side the rulebook gives the unsure judgment: own assertion (F2), completeness
 *                    (F1), fact vs opinion (F3) -> no nudge, also at level 5; level / item (F6a, F6), main vs incidental (F4),
 *                    evidence (F7, F9) -> no nudge, but a level-5 exception claim keeps its nudge and, when its evidence is
 *                    doubted (F7 S/P, F9 own_event), takes the missing-evidence side ("是否缺一手依据 … 仍按提醒的一边");
 *                    direct vs trace (F8) -> trace, at level 5 direct unless the source is only named or attribution is in
 *                    doubt (G2.13 追加款第二项 already requires V), and only when the direct reading of F8 (not_specific) really
 *                    nudges the main claim: a trace the rulebook requires whatever F8 is (an unsourced news report, G2.6 追加款
 *                    第二项) stays V ("依第二项已明确应交溯源的 … 照第二项标 V"). An own-assertion / completeness / fact-vs-opinion
 *                    doubt blocks both level-5 upgrades, "不论其他判断是否也拿不准".
 *   the incidental   only F1 (whole post read) and F10 count (G2.8 第十一项, constitution.5(4)); an F10 flag does not say which
 *   sentence         judgment was unsure, so it withdraws the sentence's nudge (or trace) and nothing else. When a doubt drops
 *                    the main claim's nudge, the sentence is judged on its own.
 * Before that: an unsure strong scam signal gives no warning and no prompt (one answer shows no lead to check); an unsure
 * weak named source is read as a named source; a fact-vs-opinion doubt about a general push to stop medicine or refuse care
 * takes the fact side when completeness and own assertion are not in doubt. The parts are then combined exactly as decide()
 * does. F5 is never resolved by G2.13 (it does not apply to G2.12).
 */
export function decideUnsure(facts, { unsure = {}, trace = null, scam_trace = null, law = DEFAULT_LAW, incidental_trace = null } = {}) {
  if (!isMode(law)) throw new Error(`unknown law mode ${law}`);
  if (facts && typeof facts === 'object' && Object.hasOwn(facts, 'claims')) return decideUnsureClaims(facts, { unsure, trace, scam_trace, law, incidental_trace });
  const pre = []; let resolvedIn = null;
  {
    const sub = {};
    if (Object.hasOwn(unsure ?? {}, 'F5') && facts?.F5 === 'strong') { sub.F5 = 'none'; pre.push('是不是强诈骗信号拿不准 → 不发诈骗警示，按待查；单遍答案看不出有可核对的线索，不启动检索，也不给核实提示（G2.12 第 3 追加款第二项、G2.12 第 4 追加款第三项）'); }
    const u = Object.keys(unsure ?? {});
    if (u.includes('F5') && facts?.F5 === 'check') pre.push('待查还是没有拿不准：单遍答案答了 check（写出了具体可核对线索，含只留号码、账号的）→ 按诈骗待查，给核实提示（G2.12 第 5 追加款第二项）'); // recorded; the side is the answer's
    else if (u.includes('F5') && facts?.F5 === 'none') pre.push('待查还是没有拿不准：单遍答案答了 none（F5 的说明要求有线索就答 check，所以单遍答案看不出有具体可核对线索）→ 按没有诈骗信号（G2.12 第 5 追加款第二项）');
    if (u.includes('F8') && facts?.F8 === 'named_weak_source') { sub.F8 = 'named_primary_source'; pre.push('所点名的出处是不是只是当不了依据的材料拿不准（F8=named_weak_source 标了拿不准）→ 按点名来源处理（G2.13 第 5 追加款第二项：可见文字看不出是这类材料还是可能的原始记录的，不排除来源定位）'); }
    if (u.includes('F3') && !u.includes('F1') && !u.includes('F2') && isD17a(facts, law) && ['fact', 'opinion'].includes(facts?.F3)) { if (facts.F3 !== 'fact') sub.F3 = 'fact'; pre.push('笼统劝读者停药、不用药、不看病，是事实还是观点拿不准 → 按含有事实说法一边认定，并依五级例外判断（G2.13 第 3 追加款第二项、D17(a)）'); resolvedIn = { d17a: true }; }
    if (Object.keys(sub).length) { resolvedIn = { ...(resolvedIn ?? {}), facts_changed: sub, original: facts }; facts = { ...facts, ...sub }; }
  }
  const d = decideOne(facts, { trace, scam_trace, law, incidental_trace });
  const fs = [...new Set(Object.keys(unsure ?? {}).map((f) => (f === 'F6' ? 'F6a' : f)).filter((f) => DOUBT_FACTS.includes(f) || f === 'F4'))];
  const out = { verdict: d.verdict, nudge_scope: d.nudge_scope, main_verdict: d.main_verdict, fact_verdict: d.fact_verdict, scam_verdict: d.scam_verdict, main_fact_verdict: d.main_fact_verdict, incidental_withdrawn: false, decision: d, decision_resolved: null, unsure: fs, applied: null, cites: ['G2.13 追加款第三项', 'G2.13 第 2 追加款第一、二项', 'G2.10 第 2 追加款', 'G2.13 第 3 追加款第一、二项', 'G2.12 第 3 追加款第二项', 'G2.12 第 4 追加款', 'G2.12 第 5 追加款第二项', 'G2.13 第 5 追加款第二项'] };
  out.pre_resolved = resolvedIn; if (pre.length) out.applied = pre.join('；');
  if (!fs.length) return out;
  const has = (f) => fs.includes(f), why = [...pre];
  const exc = d.stakes.exception_l5, strong = d.scam_verdict === 'scam_alert', prompt = d.scam_verdict === 'scam_verify_prompt';
  const ownDoubt = ['F1', 'F2'].some(has) || (has('F3') && !resolvedIn?.d17a); // D17(a) takes the F3 doubt out
  // -------- the main claim
  let dm = d, m = d.main_fact_verdict, ff = facts; // ff: the facts the main claim is decided on (the level-5 rule above may change F7 / F9)
  if (exc && !ownDoubt && m !== 'nudge') { // level-5 exception, evidence doubted -> the missing-evidence (nudge) side
    const sub = {};
    if (has('F7') && gradeOf(facts.F7) !== 'L') sub.F7 = 'L_none';
    if (has('F9') && facts.F9 === 'own_event') sub.F9 = 'none';
    if (Object.keys(sub).length) { // the main claim is then decided as missing evidence (it may still need a trace: G2.13 add. 2, F8)
      ff = { ...facts, ...sub };
      const d2 = decideOne(ff, { trace, scam_trace, law, incidental_trace });
      dm = d2; m = d2.main_fact_verdict; out.decision_resolved = { facts_changed: sub, decision: d2 };
      why.push(`五级例外：缺不缺依据拿不准（${Object.keys(sub).join('、')}）→ 按缺依据、提醒的一边认定（G2.13 追加款第三项例外）`);
    }
  }
  if (m === 'nudge') {
    if (ownDoubt) { m = 'no_nudge'; why.push('是不是作者自己断言、看没看全或是不是观点拿不准 → 主要说法不提醒，五级也一样（G2.13 追加款第三项）'); }
    else if (!exc && ['F6a', 'F7', 'F9', 'F4'].some(has)) { m = 'no_nudge'; why.push('等级、条目、主次或缺不缺依据拿不准 → 主要说法不提醒（G2.13 追加款第三项）'); }
    else if (!exc && has('F8')) { m = 'needs_trace'; why.push('直接提醒还是先交溯源拿不准 → 主要说法交溯源（G2.13 追加款第三项）'); }
  } else if (m === 'needs_trace' && exc && !ownDoubt && has('F8') && !['named_primary_source', 'attribution_doubt'].includes(facts.F8) && !dm.trace.shown_original) {
   // !ownDoubt: an own-assertion / completeness / fact-vs-opinion doubt keeps the no-nudge side "不论其他判断是否也拿不准";
   // a scam check does not block it: the check is the scam channel, "其余事实提醒仍各依现行条件判断" (G2.12 add. 4).
   // F8 decisive: the direct side applies only when the direct reading of F8 (no lead, not_specific) really
    // nudges the main claim, i.e. the trace comes from F8 alone. A trace the law requires on other grounds (an unsourced news
    // report, G2.6 追加款第二项; shown evidence, G2.13 追加款第二项) is "依第二项已明确应交溯源的 … 照第二项标 V" (G2.13 追加款第三项),
   // whatever F8 is; decideRuns() agrees (its F8 branches do not differ there).
    if (decideOne({ ...ff, F8: 'not_specific' }, { trace, scam_trace, law, incidental_trace }).main_fact_verdict === 'nudge') { m = 'nudge'; why.push('五级：直接提醒还是先交溯源拿不准 → 直接提醒（G2.13 追加款第三项）'); }
    else why.push(`五级：直接提醒还是先交溯源拿不准，但不论线索如何都应交溯源${ff.F2 === 'unsourced_news' ? '（没写可识别来源的具体事件）' : ''} → 照第二项交溯源（G2.13 追加款第三项${ff.F2 === 'unsourced_news' ? '、G2.6 追加款第二项' : '、G2.13 追加款第二项'}）`);
  }
  // -------- the incidental level-5 sentence (only F1 and F10 count for it)
  const incEligible = d.incidental.status === 'satisfied';
  const incKept = incEligible && !has('F1') && !has('F10');
  if (incEligible && !incKept) { out.incidental_withdrawn = true; why.push('附带五级句：看没看全或这一句本身拿不准 → 这一句不提醒（G2.13 追加款第三项）'); }
 // an incidental sentence to trace (F10 yes_relayed_named) is withdrawn by the same doubts (the no-nudge side: no trace for it)
  const incTrace = d.incidental.status === 'needs_trace', incTraceKept = incTrace && !has('F1') && !has('F10');
  if (incTrace && !incTraceKept) { out.incidental_withdrawn = true; why.push('附带五级句（待溯源）：看没看全或这一句本身拿不准 → 这一句不交溯源、不提醒（G2.13 追加款第三项）'); }
  else if (incKept && m !== 'nudge' && d.main_fact_verdict === 'nudge') why.push('主要说法因拿不准不提醒，附带的五级句单独判断 → 只对这一句提醒（G2.8 第十一项、宪法第五条第四款、G2.13 追加款第三项）');
  // -------- combined as decide() does
  const fv = strong ? null : m === 'nudge' || incKept ? 'nudge' : incTraceKept && m !== 'needs_trace' ? 'needs_trace' : m;
  const verdict = combineChannels(fv, d.scam_verdict);
  if (prompt && fv !== 'nudge' && d.fact_verdict === 'nudge') why.push('事实说法因拿不准不提醒；诈骗待查照常给读者核实提示（G2.12 第 4 追加款）');
  out.verdict = verdict;
  out.fact_verdict = fv;
  out.main_fact_verdict = m;
  out.main_verdict = strong ? 'scam_warning' : m === 'nudge' ? 'nudge' : prompt ? 'scam_verify' : m;
  out.nudge_scope = verdict === 'nudge' ? (m === 'nudge' ? 'main_claim' : 'incidental_sentence') : null;
  out.applied = why.length ? why.join('；') : null;
  return out;
}

// ================================================================================================ several main claims in the doubt layer
const pickKeys = (f, ks) => Object.fromEntries(ks.filter((k) => f && Object.hasOwn(f, k)).map((k) => [k, f[k]]));
/** a run (or majority) in the claims form: flat facts are one claim */
const asClaims = (f) => (!f || typeof f !== 'object' ? f : Object.hasOwn(f, 'claims') ? f : { ...pickKeys(f, POST_FACTS), claims: [pickKeys(f, CLAIM_FACTS)] });
/** decideRuns: the claims of the 3 runs are aligned by position (the guide asks them in the order they appear in the post); each claim's
 *  three runs go through the single-claim doubt layer; the claims' verdicts combine as in decide(). A different number of claims across the
 *  runs is a doubt about which sentences are the main claims (F4) that the layer cannot align: no verdict (unstable F4; never a nudge). */
function decideRunsClaims(runFacts, opts) {
  const { majority = null, trace = null, incidental_trace = null, law } = opts;
  const runs = runFacts.filter(Boolean);
  if (runs.length < 3) throw new Error(`doubt layer needs 3 valid runs, got ${runs.length} (an incomplete post)`);
  const R = runs.map(asClaims), M = majority ? asClaims(majority) : null;
  const counts = R.map((r) => (Array.isArray(r.claims) ? r.claims.length : null)), n = counts[0];
  const base = { version: DOUBT_LAYER_VERSION, rule_109: true, law, verdict: null, fact_verdict: null, scam_verdict: null, decision: null, unstable: [], claims_per_run: counts };
  if (!n || counts.some((c) => c !== n) || (M && Array.isArray(M.claims) && M.claims.length !== n)) return { ...base, unstable: ['F4'], resolved_by: `the runs give different numbers of main claims (${counts.join(' / ')}${M ? `; majority ${M.claims?.length ?? '?'}` : ''}): MULTI-1 aligns claims by position, so the post gets no verdict (G2.1 第 4 追加款第三项; never a nudge)` };
  const trs = perClaim('trace', trace, n), its = perClaim('incidental_trace', incidental_trace, n);
  const outs = Array.from({ length: n }, (_, i) => decideRuns(R.map((r) => claimFacts(r, i)), { ...opts, majority: M ? claimFacts(M, i) : null, trace: trs[i], incidental_trace: its[i] }));
  if (outs.some((o) => o.verdict === null)) return { ...base, unstable: [...new Set(outs.flatMap((o) => o.unstable))], resolved_by: `claim ${outs.findIndex((o) => o.verdict === null) + 1}: ${outs.find((o) => o.verdict === null).resolved_by}`, claims: outs.map((o, i) => ({ claim: i + 1, verdict: o.verdict, resolved_by: o.resolved_by, unstable: o.unstable })) };
  const c = combineClaimDecisions(outs, { law, scamVerdict: outs[0].scam_verdict, per: (o, i) => ({ claim: i + 1, verdict: o.verdict, fact_verdict: o.fact_verdict, resolved_by: o.resolved_by, doubted: o.doubted.map((x) => x.fact), level: o.decision?.stakes?.level ?? null, matters: o.matters }) });
  const o = outs[c.k];
  return { ...o, verdict: c.verdict, fact_verdict: c.postFact, resolved_by: `MULTI-1 (${n} claims; the row: claim ${c.k + 1}): ${o.resolved_by}`, matters: outs.some((x) => x.matters), multi: c.multi, claims: c.claims, claim_outputs: outs };
}
/** decideUnsure: unsure.claims[i] marks the unsure judgments of claim i; every other key of `unsure` applies to the post (F1, F5) and,
 *  for a claim fact, to every claim (a single-run answerer that did not say which claim). The claims combine as in decide(). */
function decideUnsureClaims(facts, { unsure = {}, trace = null, scam_trace = null, law, incidental_trace = null }) {
  const bad = validateClaims(facts, law);
  if (bad.length) throw new Error(`invalid facts: ${bad.join(', ')}`);
  const n = facts.claims.length, trs = perClaim('trace', trace, n), its = perClaim('incidental_trace', incidental_trace, n);
  const { claims: uc = [], ...top } = unsure ?? {};
  if (!Array.isArray(uc) || uc.length > n) throw new Error(`unsure.claims must be an array with at most one entry per claim (${n})`);
  const outs = facts.claims.map((_, i) => decideUnsure(claimFacts(facts, i), { unsure: { ...top, ...(uc[i] ?? {}) }, trace: trs[i], scam_trace, law, incidental_trace: its[i] }));
  const c = combineClaimDecisions(outs, { law, scamVerdict: outs[0].scam_verdict, per: (o, i) => ({ claim: i + 1, verdict: o.verdict, fact_verdict: o.fact_verdict, main_fact_verdict: o.main_fact_verdict, nudge_scope: o.nudge_scope, unsure: o.unsure, applied: o.applied, level: o.decision.stakes.level }) });
  const o = outs[c.k];
  return { ...o, verdict: c.verdict, fact_verdict: c.postFact, nudge_scope: c.postFact === 'nudge' ? o.nudge_scope : null, incidental_withdrawn: outs.some((x) => x.incidental_withdrawn), unsure: [...new Set(outs.flatMap((x) => x.unsure))], multi: c.multi, claims: c.claims, claim_outputs: outs };
}
