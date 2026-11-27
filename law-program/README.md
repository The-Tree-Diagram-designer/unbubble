# Unbubble rule program (law-program-1.18)

The deterministic rule program of the Unbubble rulebook: fact answers in, verdict out. People or models answer a fixed set
of fact questions about one post; the program applies the rulebook (`../law/`) to those answers and returns the verdict,
every condition it checked with its articles, and a reason in Chinese. It decides by rulebook version v3.33 (mode `'v3.33'`,
the default). Plain Node.js ES module, no dependencies, no network.

```js
import { decide } from './law-program.mjs';
const r = decide({ F1: 'yes', F2: 'asserts_own', F3: 'fact', F5: 'none', F6a: 'govt_misdeed', F7: 'L_none',
                   F8: 'not_specific', F9: 'none', F10: 'none' }, { law: 'v3.33' });
console.log(r.verdict); // 'nudge'
```

Verdicts: `nudge`, `no_nudge`, `not_judged`, `needs_trace` (the claim waits for the tracing step), `scam_warning` and
`scam_verify` (the reader is asked to check a lead through public channels).

## Files

- `law-program.mjs`: the program. Entry points:
  - `decide(facts, { trace, scam_trace, incidental_trace, context_only })`: one answer. `facts` is either flat (one main
    claim) or `{ F1, F5, claims: [...] }` with up to three main claims, each judged on its own.
  - `decideRuns(runs, { majority, ... })`: three independent answers of the same post; where they disagree, the doubt rule of
    the rulebook (G2.13) resolves each unsure judgment to its side.
  - `decideUnsure(facts, { unsure, ... })`: one answer whose answerer marked some judgments unsure.
  - `projection(factId, value)`, `validateFacts(facts)` and the guide's tables (`LATE_MODES`, `LATE_SCHEMAS`).
- `facts-schema.v2.9.4.json`: the answering guide: the fact questions F1–F10, their options with definitions and fictional
  examples (Chinese is authoritative, English alongside), the stakes level of every option, and the answer format. The
  program reads its option tables once at load and checks them.
- `fixtures/typical-cases.json`: hand-coded facts of typical cases of the rulebook (ids as in `../law/CODE_zh.md`; no post
  text) and the verdict the program gives for each.
- `law-program.test.mjs`: the tests, including golden sha256 digests over the full output on fixed input sets (166,320
  single-claim combinations and 9,000 seeded samples of several claims, three-run answers and unsure marks), so any change
  of a verdict, a field, an article list or a reason string shows. Run `node --test` in this folder (Node 20 or newer).

The reason strings and article lists in the output cite the rulebook's articles by the names they carry in the rulebook
text. The output is part of the program's contract: the ports below are compared against it.

## Related

- `../lean/`: a Lean 4 model of the deciding part, with proofs and a differential test against this program.
- `../app/apps/android/app/src/main/java/com/cognitivefirewall/android/freetier/law/LawProgram118.kt`: the Kotlin port
  that runs in the app.

License: Apache-2.0 (`LICENSE`).
