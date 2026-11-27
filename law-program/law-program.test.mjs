// Tests of the rule program, mode v3.33: the module surface, the answering guide's tables, the typical cases of the rulebook,
// each condition, several main claims, context-only replies, the doubt layer (decideRuns, decideUnsure) and golden digests
// that pin every output byte on a fixed set of inputs. Every example is fictional. No network.
// Run: node --test (Node 20 or newer).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import * as N from './law-program.mjs';

const LAW = 'v3.33', GUIDE = 'facts-schema.v2.9.4';
const S = N.LATE_SCHEMAS[GUIDE];
const O = Object.fromEntries(S.facts.filter((f) => Array.isArray(f.options)).map((f) => [f.id, f.options.map((o) => o.value)]));
const OPT = (id, v) => S.facts.find((f) => f.id === id).options.find((o) => o.value === v);
const BASE = { F1: 'yes', F2: 'asserts_own', F3: 'fact', F5: 'none', F6a: 'hostility', F7: 'L_none', F8: 'not_specific', F9: 'none', F10: 'none' };
const d = (over = {}, o = {}) => N.decide({ ...BASE, ...over }, { law: LAW, ...o });
const v = (over, o) => d(over, o).verdict;

test('module surface: version stamp, the one mode, its guide; other modes are refused', () => {
  assert.equal(N.LAW_PROGRAM_VERSION, 'law-program-1.18');
  assert.equal(N.DEFAULT_LAW, LAW); assert.deepEqual([...N.MODES], [LAW]);
  assert.deepEqual({ ...N.LATE_MODES[LAW] }, { guide: GUIDE, guide_file: './facts-schema.v2.9.4.json' });
  assert.equal(S.schema, GUIDE); assert.equal(N.SCHEMA, S); assert.equal(N.schemaOfMode(LAW), GUIDE);
  assert.deepEqual([...N.VERDICTS], ['nudge', 'no_nudge', 'not_judged', 'needs_trace', 'scam_warning', 'scam_verify']);
  assert.deepEqual([...N.TRACE_RESULTS], S.trace_result.values);
  for (const law of ['v3.32', 'v3.24', 'v3.14', 'bogus']) {
    assert.throws(() => N.decide(BASE, { law }), /unknown law mode/);
    assert.throws(() => N.decideUnsure(BASE, { law }), /unknown law mode/);
    assert.throws(() => N.decideRuns([BASE, BASE, BASE], { law }), /unknown law mode/);
    assert.throws(() => N.projection('F1', 'yes', law), /unknown law mode/);
  }
  // no law given = v3.33
  assert.deepEqual(N.decide(BASE), N.decide(BASE, { law: LAW }));
  const r = d();
  assert.equal(r.law, LAW); assert.equal(r.law_base, LAW); assert.equal(r.schema, GUIDE); assert.equal(r.program, 'law-program-1.18');
});

test('the guide: option values in order (the ports and the Lean model read this order), impacts partition the items, levels', () => {
  assert.deepEqual(O.F1, ['yes', 'missing_media', 'cut_off', 'unreadable']);
  assert.deepEqual(O.F2, ['asserts_own', 'stance_by_selection', 'reports_no_stance', 'reports_named_report', 'both_sides', 'unsourced_news', 'doubting_forward', 'unclear']);
  assert.deepEqual(O.F3, ['fact', 'opinion', 'no_claim', 'satire', 'question_only']);
  assert.deepEqual(O.F5, ['strong', 'check', 'none']);
  assert.deepEqual(O.F6a, ['med_drugs', 'refuse_medicine', 'first_aid_escape', 'physical_danger', 'drop_precautions', 'own_money', 'act_on_rules_or_vote', 'hostility', 'govt_misdeed', 'expose_person', 'health_habits', 'panic_or_target', 'extra_care', 'health_safe_side', 'view_public_affairs', 'ordinary_choice', 'one_person', 'nothing', 'none_fits']);
  assert.deepEqual(O.F7, ['S', 'P', 'L_none', 'L_self_citation', 'L_speaker_only', 'L_media_relay', 'L_hearsay', 'L_vague_study', 'L_self_serving', 'L_scope_exceeded', 'L_unseen_media']);
  assert.deepEqual(O.F8, ['named_primary_source', 'named_weak_source', 'public_record_expected', 'private_internal', 'not_specific', 'attribution_doubt']);
  assert.deepEqual(O.F9, ['own_event', 'generalised', 'none']);
  assert.deepEqual(O.F10, ['none', 'yes_unsupported', 'yes_supported', 'yes_reported', 'yes_relayed_named', 'yes_opinion']);
  assert.equal(O.F6.length, 43);
  const listed = S.facts.find((f) => f.id === 'F6a').options.flatMap((o) => o.items);
  assert.deepEqual([...listed].sort(), [...O.F6].sort()); assert.equal(new Set(listed).size, listed.length);
  for (const i of O.F6) assert.equal(OPT('F6', i).impact, S.facts.find((f) => f.id === 'F6a').options.find((o) => o.items.includes(i)).value, i);
  // step two (F6) is asked only where the impact does not fix the level, and those impacts lie below 4
  assert.deepEqual(S.facts.find((f) => f.id === 'F6').asked_if.F6a, ['extra_care', 'nothing']);
  for (const a of O.F6a) {
    const lv = N.impactLevel(a, LAW);
    if (OPT('F6a', a).step_two) { assert.ok(OPT('F6a', a).items.every((i) => (N.stakesLevel(i, LAW) ?? 0) < 4), a); } else assert.notEqual(lv, undefined, `${a} fixes its level`);
  }
  assert.equal(N.impactLevel('hostility', LAW), 4); assert.equal(N.impactLevel('govt_misdeed', LAW), 4); assert.equal(N.impactLevel('med_drugs', LAW), 5);
  assert.equal(N.impactLevel('view_public_affairs', LAW), 3); assert.equal(N.impactLevel('none_fits', LAW), null);
  assert.deepEqual(O.F6a.filter((a) => OPT('F6a', a).exception_l5).sort(), [...N.EXCEPTION_IMPACTS].sort());
  for (const i of N.EXCEPTION_ITEMS) assert.equal(N.stakesLevel(i, LAW), 5, i);
  for (const g of O.F7) assert.equal(N.gradeOf(g), g === 'S' || g === 'P' ? g : 'L');
});

test('typical cases of the rulebook (fixtures/typical-cases.json): verdict, scope, level, failed conditions, trace results', () => {
  const J = JSON.parse(readFileSync(new URL('./fixtures/typical-cases.json', import.meta.url), 'utf8'));
  assert.equal(J.law, LAW); assert.ok(J.cases.length >= 12);
  for (const c of J.cases) {
    const r = N.decide(c.facts, { law: LAW });
    const got = { verdict: r.verdict, fact_verdict: r.fact_verdict, nudge_scope: r.nudge_scope, level: r.stakes.level, failed: r.failed, trace_needed: r.trace.needed, ...(c.expect.deciding_claim !== undefined ? { deciding_claim: r.multi.deciding_claim } : {}) };
    assert.deepEqual(got, c.expect, c.id);
    for (const [t, want] of Object.entries(c.with_trace ?? {})) assert.equal(N.decide(c.facts, { law: LAW, trace: t }).verdict, want, `${c.id} trace=${t}`);
  }
});

test('all five conditions met and no checkable lead -> nudge; each failure names its condition', () => {
  const r = d();
  assert.equal(r.verdict, 'nudge'); assert.equal(r.nudge_scope, 'main_claim'); assert.deepEqual(r.failed, []);
  assert.equal(d({ F3: 'opinion' }).first_failed, '②');
  assert.equal(d({ F6a: 'view_public_affairs' }).first_failed, '③');
  assert.equal(d({ F7: 'S' }).first_failed, '④');
  assert.equal(d({ F2: 'both_sides' }).first_failed, '①');
  assert.match(d({ F2: 'both_sides' }).reason_zh, /G2\.4（四）/);
  for (const k of ['①', '②', '③', '④', '⑤']) assert.ok(r.conditions.find((c) => c.id === k).articles.length > 0, k);
});

test('⑤ incomplete or ① unclear -> not_judged', () => {
  for (const F1 of ['missing_media', 'cut_off', 'unreadable']) assert.equal(v({ F1 }), 'not_judged', F1);
  assert.equal(v({ F2: 'unclear' }), 'not_judged');
  assert.equal(v({ F2: 'unclear', F3: 'question_only' }), 'no_nudge'); // a question only: no stance, not "unclear"
});

test('scam channel: strong -> scam_warning whatever the rest; check -> a verification prompt, a fact nudge stays', () => {
  assert.equal(v({ F5: 'strong', F3: 'opinion' }), 'scam_warning');
  const s = d({ F5: 'strong' }); assert.equal(s.fact_verdict, null); assert.equal(s.scam_verdict, 'scam_alert'); assert.equal(s.main_fact_verdict, 'nudge');
  const c = d({ F5: 'check', F3: 'opinion' }); assert.equal(c.verdict, 'scam_verify'); assert.equal(c.scam_verdict, 'scam_verify_prompt'); assert.equal(c.fact_verdict, 'no_nudge');
  assert.equal(v({ F5: 'check' }), 'nudge');
  // a scam_trace is recorded only: the prompt stays
  for (const t of N.SCAM_TRACE_RESULTS) assert.equal(v({ F5: 'check', F3: 'opinion' }, { scam_trace: t }), 'scam_verify', t);
  assert.throws(() => d({}, { scam_trace: 'bogus' }), /unknown scam_trace/);
  // a strong signal needs no trace: every branch gives the warning
  const t = d({ F5: 'strong', F8: 'named_primary_source' }); assert.equal(t.trace.needed, false); assert.equal(t.trace.skipped_by_g213, true);
});

test('③ stakes: levels 4 and 5 nudge, 3 does not; an unlisted case counts below 4 and is flagged', () => {
  assert.equal(v({ F6a: 'med_drugs' }), 'nudge');
  assert.equal(v({ F6a: 'own_money' }), 'nudge');
  assert.equal(v({ F6a: 'govt_misdeed' }), 'nudge');
  assert.equal(v({ F6a: 'health_safe_side' }), 'no_nudge');
  const u = d({ F6a: 'none_fits' }); assert.equal(u.verdict, 'no_nudge'); assert.equal(u.stakes.level, null); assert.ok(u.flags.some((f) => f.includes('law_gap')));
  // step two: the item decides; without it the lowest level of the impact is used (flagged)
  assert.equal(d({ F6a: 'extra_care', F6: 'danger_alert_caution' }).stakes.level, 3);
  const low = d({ F6a: 'extra_care' }); assert.equal(low.stakes.source, 'impact_lowest'); assert.ok(low.flags.some((f) => f.includes('needs the item')));
  // the level-5 exception flag
  assert.equal(d({ F6a: 'med_drugs' }).stakes.exception_l5, true); assert.equal(d({ F6a: 'own_money' }).stakes.exception_l5, false);
});

test('④ evidence: S and P are evidence (S/P with a lead go to tracing); own experience is testimony; generalising it exceeds its scope', () => {
  assert.equal(v({ F7: 'P' }), 'needs_trace');
  assert.equal(v({ F7: 'S' }, { trace: 'supported' }), 'no_nudge');
  assert.equal(v({ F7: 'S' }, { trace: 'not_supported' }), 'nudge');
  assert.equal(v({ F9: 'own_event' }), 'no_nudge'); assert.equal(d({ F9: 'own_event' }).evidence.testimony, true);
  assert.equal(v({ F9: 'generalised', F8: 'public_record_expected' }), 'nudge'); // scope exceeded: tracing skipped
  assert.equal(d({ F9: 'generalised', F8: 'public_record_expected' }).trace.skipped_by_g213, true);
});

test('tracing: checkable leads go to tracing unless every branch agrees; trace results resolve it', () => {
  assert.equal(v({ F8: 'named_primary_source' }), 'needs_trace');
  assert.equal(v({ F8: 'public_record_expected' }), 'needs_trace');
  assert.equal(v({ F8: 'attribution_doubt' }), 'needs_trace');
  assert.equal(v({ F8: 'named_primary_source', F7: 'L_scope_exceeded' }), 'nudge');
  assert.equal(v({ F8: 'named_primary_source' }, { trace: 'supported' }), 'no_nudge');
  assert.equal(v({ F8: 'named_primary_source' }, { trace: 'unverified' }), 'no_nudge'); // "一般未查到": recorded, no nudge
  assert.equal(v({ F8: 'named_primary_source' }, { trace: 'not_supported' }), 'nudge');
  assert.equal(v({ F8: 'named_primary_source' }, { trace: 'expected_record_missing' }), 'nudge');
  assert.equal(v({ F8: 'named_primary_source' }, { trace: 'partly_supported' }), 'needs_trace');
  assert.equal(d({ F8: 'named_primary_source', F6a: 'view_public_affairs' }).trace.skipped_by_g213, true);
  assert.throws(() => d({}, { trace: 'bogus' }), /unknown trace result/);
  // internal matter: exempt below level 5, a direct nudge at level 5
  assert.equal(v({ F8: 'private_internal' }), 'no_nudge'); assert.equal(d({ F8: 'private_internal' }).trace.exempt, true);
  assert.equal(v({ F8: 'private_internal', F6a: 'med_drugs' }), 'nudge');
  // a weak named source: no source at level 5, a named source below
  assert.equal(v({ F8: 'named_weak_source', F6a: 'med_drugs' }), 'nudge'); assert.equal(d({ F8: 'named_weak_source', F6a: 'med_drugs' }).trace.weak_source, 'no_source_level5');
  assert.equal(v({ F8: 'named_weak_source' }), 'needs_trace'); assert.equal(d({ F8: 'named_weak_source' }).trace.weak_source, 'named_source_below5');
  // evidence said to be in media the reader cannot see: a doubt, no nudge (level-5 exception: the nudge side)
  assert.equal(v({ F7: 'L_unseen_media' }), 'no_nudge'); assert.equal(v({ F7: 'L_unseen_media', F6a: 'med_drugs' }), 'nudge');
  // an unsourced specific event: traced whatever F8 is
  assert.equal(v({ F2: 'unsourced_news' }), 'needs_trace');
});

test('① position: relays, both sides, doubting forwards, flash reports attributed to a named report', () => {
  assert.equal(v({ F2: 'stance_by_selection' }), 'nudge');
  assert.equal(v({ F2: 'reports_no_stance' }), 'no_nudge');
  assert.equal(v({ F2: 'doubting_forward' }), 'no_nudge'); assert.equal(v({ F2: 'doubting_forward', F6a: 'med_drugs' }), 'nudge');
  assert.equal(v({ F2: 'reports_named_report', F6a: 'view_public_affairs' }), 'no_nudge');
  const r = d({ F2: 'reports_named_report' }); assert.equal(r.verdict, 'needs_trace'); assert.equal(r.trace.repsrc, true);
  assert.equal(v({ F2: 'reports_named_report' }, { trace: 'supported' }), 'no_nudge');
  assert.equal(v({ F2: 'reports_named_report' }, { trace: 'not_supported' }), 'nudge');
  assert.equal(v({ F2: 'reports_named_report', F6a: 'med_drugs' }), 'nudge');
});

test('the incidental level-5 sentence (F10): nudged on its own, traced when it names a source', () => {
  const op = { F3: 'opinion', F6a: 'view_public_affairs' };
  const r = d({ ...op, F10: 'yes_unsupported' });
  assert.equal(r.verdict, 'nudge'); assert.equal(r.nudge_scope, 'incidental_sentence'); assert.equal(r.main_verdict, 'no_nudge'); assert.match(r.reason_zh, /只针对附带的那一句/);
  for (const F10 of ['none', 'yes_supported', 'yes_reported', 'yes_opinion']) assert.equal(v({ ...op, F10 }), 'no_nudge', F10);
  assert.equal(d({ F10: 'yes_unsupported' }).nudge_scope, 'main_claim');
  assert.equal(v({ F5: 'strong', F10: 'yes_unsupported' }), 'scam_warning');
  assert.equal(v({ F1: 'cut_off', F10: 'yes_unsupported' }), 'not_judged');
  const t = d({ ...op, F10: 'yes_relayed_named' }); assert.equal(t.verdict, 'needs_trace'); assert.equal(t.trace_scope, 'incidental_sentence');
  assert.equal(v({ ...op, F10: 'yes_relayed_named' }, { incidental_trace: 'not_supported' }), 'nudge');
  assert.equal(v({ ...op, F10: 'yes_relayed_named' }, { incidental_trace: 'supported' }), 'no_nudge');
  assert.equal(v({ ...op, F10: undefined }), 'no_nudge'); assert.equal(d({ ...op, F10: undefined }).incidental.why_zh, '未问');
});

test('answers are validated, never guessed', () => {
  assert.throws(() => d({ F6a: 'nonsense' }), /F6a=nonsense unknown/);
  assert.throws(() => d({ F2: undefined }), /F2 missing/);
  assert.throws(() => d({ F6a: 'hostility', F6: 'medication' }), /is not an item of impact/);
  assert.throws(() => N.decide({ ...BASE, F6a: undefined }, { law: LAW }), /F6 missing/);
  assert.deepEqual(N.validateFacts(BASE, LAW), []);
  assert.deepEqual(N.validateFacts({ ...BASE, F2: 'toString' }, LAW), ['F2=toString unknown']);
  assert.ok(N.hasRequired(BASE)); assert.ok(!N.hasRequired({ ...BASE, F7: '' }));
});

test('several main claims: each judged alone; any nudge nudges the post, else any trace traces it', () => {
  const c1 = { F2: 'asserts_own', F3: 'opinion', F6a: 'view_public_affairs', F7: 'L_none', F8: 'not_specific', F9: 'none' };
  const c2 = { F2: 'asserts_own', F3: 'fact', F6a: 'hostility', F7: 'L_none', F8: 'not_specific', F9: 'none' };
  const c3 = { ...c2, F8: 'named_primary_source' };
  const post = (claims) => ({ F1: 'yes', F5: 'none', claims });
  const r = N.decide(post([c1, c2]), { law: LAW });
  assert.equal(r.verdict, 'nudge'); assert.equal(r.multi.deciding_claim, 1); assert.deepEqual(r.multi.nudge_claims, [1]); assert.equal(r.claims.length, 2);
  assert.equal(N.decide(post([c1, c3]), { law: LAW }).verdict, 'needs_trace');
  assert.equal(N.decide(post([c1, c3]), { law: LAW, trace: [null, 'not_supported'] }).verdict, 'nudge');
  assert.equal(N.decide(post([c1, c1]), { law: LAW }).verdict, 'no_nudge');
  assert.throws(() => N.decide(post([c1, c3]), { law: LAW, trace: 'supported' }), /needs an array/);
  assert.throws(() => N.decide({ ...post([c1]), F2: 'asserts_own' }, { law: LAW }), /inside claims/);
  assert.throws(() => N.decide(post([]), { law: LAW }), /non-empty array/);
  // one claim in the claims form = the flat form, the multi record aside
  const flat = N.decide({ F1: 'yes', F5: 'none', ...c2 }, { law: LAW }), one = N.decide(post([c2]), { law: LAW });
  assert.equal(one.verdict, flat.verdict); assert.deepEqual(one.conditions, flat.conditions);
});

test('a context-only reply: no claim, level 0, no nudge; any facts given are ignored', () => {
  const r = N.decide(null, { law: LAW, context_only: true });
  assert.equal(r.verdict, 'no_nudge'); assert.equal(r.stakes.level, 0); assert.equal(r.context_only, true); assert.deepEqual(r.flags, []);
  assert.equal(N.decide(BASE, { law: LAW, context_only: true }).flags.length, 1);
});

test('projection: alike options map to one class', () => {
  assert.equal(N.projection('F2', 'stance_by_selection'), N.projection('F2', 'asserts_own'));
  assert.equal(N.projection('F2', 'reports_named_report'), 'named_report');
  assert.equal(N.projection('F6a', 'med_drugs'), '5x'); assert.equal(N.projection('F6a', 'hostility'), '4'); assert.equal(N.projection('F6a', 'extra_care'), 'below4');
  assert.equal(N.projection('F6', 'medication'), '5x'); assert.equal(N.projection('F6', 'health_info'), 'below4');
  assert.equal(N.projection('F7', 'L_hearsay'), 'L'); assert.equal(N.projection('F7', 'S'), N.projection('F7', 'P'));
  assert.equal(N.projection('F8', 'public_record_expected'), 'traceable');
  assert.equal(N.projection('F10', 'yes_relayed_named'), 'incidental_trace');
  assert.equal(N.projection('F1', 'nonsense'), null); assert.equal(N.projection('F1', 7), null);
});

test('decideRuns: agreeing runs decide; disagreements resolve to the side the rulebook gives', () => {
  const run = (over) => ({ ...BASE, ...over });
  const same = N.decideRuns([run({}), run({}), run({})], { law: LAW, majority: run({}) });
  assert.equal(same.verdict, 'nudge'); assert.equal(same.resolved_by, 'no doubt'); assert.equal(same.version, N.DOUBT_LAYER_VERSION);
  // an own-assertion doubt -> no nudge
  const own = N.decideRuns([run({}), run({}), run({ F2: 'reports_no_stance' })], { law: LAW, majority: run({}) });
  assert.equal(own.verdict, 'no_nudge'); assert.ok(own.matters);
  // a level doubt -> the lower level; 2 of 3 runs reading a level-5 exception item -> the level-5 reading
  assert.equal(N.decideRuns([run({}), run({}), run({ F6a: 'view_public_affairs' })], { law: LAW, majority: run({}) }).verdict, 'no_nudge');
  const l5 = N.decideRuns([run({ F6a: 'med_drugs' }), run({ F6a: 'med_drugs' }), run({ F6a: 'view_public_affairs' })], { law: LAW, majority: run({ F6a: 'med_drugs' }) });
  assert.equal(l5.verdict, 'nudge'); assert.equal(l5.exception_l5, true);
  // direct vs trace -> trace
  assert.equal(N.decideRuns([run({}), run({}), run({ F8: 'named_primary_source' })], { law: LAW, majority: run({}) }).verdict, 'needs_trace');
  // the scam check: a strong signal that is not unanimous is no warning; check vs none -> check
  const sc = N.decideRuns([run({ F5: 'strong' }), run({ F5: 'check' }), run({ F5: 'none' })], { law: LAW, majority: run({ F5: 'strong' }) });
  assert.equal(sc.scam_doubt.side, 'check'); assert.notEqual(sc.verdict, 'scam_warning');
  assert.equal(N.decideRuns([run({ F5: 'check' }), run({ F5: 'none' }), run({ F5: 'none' })], { law: LAW, majority: run({ F5: 'none' }) }).scam_doubt.side, 'check');
  assert.throws(() => N.decideRuns([run({}), run({})], { law: LAW }), /needs 3 valid runs/);
  // invalid values are listed, never decided
  assert.ok(N.decideRuns([run({}), run({}), run({ F2: 'bogus' })], { law: LAW, majority: run({}) }).invalid_input.length > 0);
});

test('decideUnsure: an unsure mark sends the judgment to its side', () => {
  assert.equal(N.decideUnsure(BASE, { law: LAW }).verdict, 'nudge');
  assert.equal(N.decideUnsure(BASE, { law: LAW, unsure: { F2: true } }).verdict, 'no_nudge');
  assert.equal(N.decideUnsure(BASE, { law: LAW, unsure: { F6a: true } }).verdict, 'no_nudge');
  assert.equal(N.decideUnsure(BASE, { law: LAW, unsure: { F8: true } }).verdict, 'needs_trace');
  assert.equal(N.decideUnsure({ ...BASE, F6a: 'med_drugs' }, { law: LAW, unsure: { F6a: true } }).verdict, 'nudge');
  assert.equal(N.decideUnsure({ ...BASE, F6a: 'med_drugs', F7: 'S' }, { law: LAW, unsure: { F7: true } }).main_fact_verdict, 'nudge');
  assert.equal(N.decideUnsure({ ...BASE, F5: 'strong' }, { law: LAW, unsure: { F5: true } }).verdict, 'nudge');
  const inc = N.decideUnsure({ ...BASE, F3: 'opinion', F6a: 'view_public_affairs', F10: 'yes_unsupported' }, { law: LAW, unsure: { F10: true } });
  assert.equal(inc.verdict, 'no_nudge'); assert.equal(inc.incidental_withdrawn, true);
});

// ------------------------------------------------------------------------------------------------ golden digests
// sha256 over the JSON of every output, one per line, on fixed inputs: any change of a verdict, a field, an article list or a
// reason string changes the digest. The ports of this program can recompute them.
const lcg = (seed) => { let s = seed >>> 0; const rnd = () => { s = (Math.imul(s, 1103515245) + 12345) >>> 0; return s / 4294967296; }; return { rnd, pick: (xs) => xs[Math.floor(rnd() * xs.length)] }; };
const sha = (lines) => { const h = createHash('sha256'); for (const l of lines) { h.update(l); h.update('\n'); } return h.digest('hex'); };
const json = (fn) => { try { return JSON.stringify(fn()); } catch (e) { return `throw:${e.message}`; } };

test('golden digest: decide() on every combination of F2, F3, F5, F7, F8, F9 and F10 (F1 yes, F6a cycling through the impacts)', () => {
  const lines = []; let i = 0;
  for (const F2 of O.F2) for (const F3 of O.F3) for (const F5 of O.F5) for (const F7 of O.F7) for (const F8 of O.F8) for (const F9 of O.F9) for (const F10 of [undefined, ...O.F10]) {
    const f = { F1: 'yes', F2, F3, F5, F6a: O.F6a[i++ % O.F6a.length], F7, F8, F9 }; if (F10 !== undefined) f.F10 = F10;
    lines.push(JSON.stringify(N.decide(f, { law: LAW })));
  }
  assert.equal(lines.length, 166320);
  assert.equal(sha(lines), '5d4982b12c371e3400042ba49277ca567f3a6572afd6eba30e022d10dfd1b99c');
});

/** seeded answers: one main claim or several, with trace options, for the samples below */
function sampler(seed) {
  const { rnd, pick } = lcg(seed);
  const ITEMS = Object.fromEntries(S.facts.find((f) => f.id === 'F6a').options.map((o) => [o.value, o.items]));
  const claim = () => { const c = {}; for (const id of ['F2', 'F3', 'F7', 'F8', 'F9', 'F6a']) c[id] = pick(O[id]); if (rnd() < 0.8) c.F10 = pick(O.F10); if (OPT('F6a', c.F6a).step_two || rnd() < 0.2) c.F6 = pick(ITEMS[c.F6a]); return c; };
  return { rnd, pick, claim };
}

test('golden digest: decide() with trace options and several claims, decideRuns() and decideUnsure() on seeded samples', () => {
  const { rnd, pick, claim } = sampler(20261126);
  const lines = [];
  for (let i = 0; i < 3000; i++) {
    const k = 1 + Math.floor(rnd() * 3), f = { F1: pick(O.F1), F5: pick(O.F5), claims: Array.from({ length: k }, claim) };
    const o = { trace: Array.from({ length: k }, () => pick([null, ...N.TRACE_RESULTS])), incidental_trace: Array.from({ length: k }, () => pick([null, ...N.TRACE_RESULTS])), scam_trace: pick([null, ...N.SCAM_TRACE_RESULTS]) };
    lines.push(json(() => N.decide(f, { ...o, law: LAW })));
  }
  for (let i = 0; i < 3000; i++) {
    const base = { F1: 'yes', F5: pick(O.F5), ...claim() };
    const runs = [0, 1, 2].map(() => { const r = { ...base }; for (const id of ['F2', 'F3', 'F7', 'F8', 'F6a', 'F5', 'F10']) if (rnd() < 0.25) r[id] = pick(O[id]); if (r.F6 && !OPT('F6a', r.F6a).items.includes(r.F6)) delete r.F6; if (OPT('F6a', r.F6a).step_two && !r.F6) r.F6 = OPT('F6a', r.F6a).items[0]; return r; });
    lines.push(json(() => N.decideRuns(runs, { law: LAW, majority: runs[0], trace: pick([null, ...N.TRACE_RESULTS]) })));
    const u = { [pick(['F1', 'F2', 'F3', 'F4', 'F5', 'F6a', 'F7', 'F8', 'F9', 'F10'])]: true };
    lines.push(json(() => N.decideUnsure(runs[0], { law: LAW, unsure: u })));
  }
  assert.equal(lines.length, 9000);
  assert.equal(sha(lines), '0f5bc8e504ac4b801e1a88005a86d17e3e7eff1abc04154e4c701300a9035e00');
});
