#!/usr/bin/env bash
# Usage: tools/dev/android/drop-in-model.sh <kit-dir> [--allow-fake] [--l1-arm A] [--l2-arm A] [--l1-only] [--edition full|lite|both] [--no-build] [--keep-on-fail] [--no-ort]
#        tools/dev/android/drop-in-model.sh --status | --rollback | --restore-placeholder
# Puts a STUDENT-05 phone kit (export with final manifests) into the APK: validate -> compact tokenizers -> stage the bundle
# (assets/models/student-05 + model-bundle.json with sha256) -> the app's own loader on the staged files + the kit golden tests ->
# desktop ORT cross-check -> swap in (previous bundle kept) -> full check incl. debug + release APKs (-Pmodels.requireReal=true)
# for each edition (--edition; default full, or lite with --l1-only; "both" = full then lite from the same staged bundle; the
# lite APKs never carry layer 2) -> report. A kit that fails any step before the swap changes nothing. Idempotent (same kit = no
# re-copy). Run it directly, not under a Gradle lock wrapper: when CF_GRADLE_LOCK is set it uses that wrapper itself for every
# Gradle step.
# Docs: BUILDING.md at the root of the app/ folder.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
AND="$ROOT/apps/android"
ASSETS="$AND/app/src/main/assets/models"
BDIR="$ASSETS/student-05"
WORK="$AND/build/model-dropin"
PREV="$WORK/previous"
TOKC="$WORK/tokcache"
LOCK="${CF_GRADLE_LOCK:-}"   # optional: a wrapper script that serialises Gradle runs on a shared machine
ORT_PY="${CF_ORT_PYTHON:-$(command -v python3 || true)}"   # a python3 with onnxruntime + numpy for the desktop check
KIT_PY="$HERE/model_kit.py"
et() { TZ=America/New_York date '+%Y-%m-%d %H:%M:%S ET'; }

KIT=""; ALLOW_FAKE=0; L1ARM=""; L2ARM=""; L1ONLY=0; BUILD=1; KEEP=0; ORT=1; MODE=dropin; EDITION=""
while [ $# -gt 0 ]; do case "$1" in
  --allow-fake) ALLOW_FAKE=1; shift;; --l1-arm) L1ARM="$2"; shift 2;; --l2-arm) L2ARM="$2"; shift 2;; --l1-only) L1ONLY=1; shift;;
  --edition) EDITION="$2"; shift 2;;
  --no-build) BUILD=0; shift;; --keep-on-fail) KEEP=1; shift;; --no-ort) ORT=0; shift;;
  --status) MODE=status; shift;; --rollback) MODE=rollback; shift;; --restore-placeholder) MODE=placeholder; shift;;
  -h|--help) sed -n 2,10p "$0"; exit 0;;
  -*) echo "unknown option $1" >&2; exit 2;;
  *) KIT="$1"; shift;; esac; done
# Editions to check and build: a layer-1-only bundle can only be the lite edition.
[ -n "$EDITION" ] || { if [ "$L1ONLY" = 1 ]; then EDITION=lite; else EDITION=full; fi; }
case "$EDITION" in full) EDITIONS=(full);; lite) EDITIONS=(lite);; both) EDITIONS=(full lite);;
  *) echo "--edition must be full, lite or both" >&2; exit 2;; esac
if [ "$L1ONLY" = 1 ] && [ "$EDITION" != lite ]; then echo "--l1-only stages no layer 2: only --edition lite can be built from it" >&2; exit 2; fi

[ "$(git -C "$ROOT" rev-parse --is-inside-work-tree 2>/dev/null)" = "true" ] || { echo "not inside a git work tree: $ROOT" >&2; exit 2; }
mkdir -p "$WORK"
bundle_line() { if [ -f "$1/model-bundle.json" ]; then python3 -I -c 'import json,sys; i=json.load(open(sys.argv[1])); s=i.get("source") or {}; print("version=%s placeholder=%s fake=%s fingerprint=%s" % (i.get("version"), i.get("placeholder", False), s.get("fake", "-"), (s.get("fingerprint") or "-")[:16]))' "$1/model-bundle.json"; else echo "none"; fi; }

swap_back() { # current <-> previous
  [ -d "$PREV" ] || { echo "no previous bundle in $PREV" >&2; return 1; }
  rm -rf "$WORK/swap.tmp"; mv "$BDIR" "$WORK/swap.tmp"; mv "$PREV" "$BDIR"; mv "$WORK/swap.tmp" "$PREV"
}

case "$MODE" in
  status)
    echo "in the APK : $(bundle_line "$BDIR")"; python3 -I "$KIT_PY" verify "$BDIR" || true
    echo "previous   : $(bundle_line "$PREV")"; exit 0;;
  rollback)
    swap_back; echo "rolled back. in the APK: $(bundle_line "$BDIR")"; python3 -I "$KIT_PY" verify "$BDIR"; exit 0;;
  placeholder)
    if python3 -I -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1])).get("placeholder") else 1)' "$BDIR/model-bundle.json" 2>/dev/null; then
      echo "the placeholder is already in place"
    else
      rm -rf "$PREV"; mv "$BDIR" "$PREV"; mkdir -p "$BDIR"
      git -C "$ROOT" checkout -- apps/android/app/src/main/assets/models/student-05
      echo "placeholder restored from git; the model bundle is kept in $PREV (--rollback puts it back)"
    fi
    python3 -I "$KIT_PY" verify "$BDIR"; git -C "$ROOT" status --short -- apps/android/app/src/main/assets/models; exit 0;;
esac

[ -n "$KIT" ] || { sed -n 2,3p "$0"; exit 2; }
KIT="$(cd "$KIT" && pwd)"
if printf '%s' "$KIT" | grep -qiE 'exam[-_ ]?2'; then echo "refused: exam-2 path" >&2; exit 3; fi
RUN="$WORK/runs/$(date +%Y%m%d-%H%M%S)"; mkdir -p "$RUN"; ln -sfn "$RUN" "$WORK/latest"
LOG="$RUN/log.txt"
log() { echo "[$(et)] $*" | tee -a "$LOG"; }
T0=$(date +%s)
source "$HERE/env.sh"
LAW_PACK="$(sed -n 's/.*const val LAUNCH_LAW_PACK: String = "\(law-pack-[^"]*\)".*/\1/p' "$AND/app/src/main/java/com/cognitivefirewall/android/freetier/law/LawEngine.kt")"
[ -f "$AND/app/src/main/assets/freetier/$LAW_PACK" ] || { echo "law pack $LAW_PACK not in assets" >&2; exit 2; }

gradle_tests() { # <gradle test filters...>: one :app:testDebugUnitTest run under the shared lock (environment passed to the test JVM)
  local args=(); for t in "$@"; do args+=(--tests "$t"); done
  if [ -x "$LOCK" ]; then (cd "$ROOT" && "$LOCK" "$AND/gradlew" -p "$AND" ${CF_GRADLE_OFFLINE:-} --no-daemon --console=plain :app:testDebugUnitTest --rerun "${args[@]}")
  else (cd "$AND" && ./gradlew ${CF_GRADLE_OFFLINE:-} --no-daemon --console=plain :app:testDebugUnitTest --rerun "${args[@]}"); fi
}
junit() { # <class simple name> <test name>: prints pass|fail|skip|absent
  python3 -I - "$AND/app/build/test-results/testDebugUnitTest" "$1" "$2" <<'PY'
import glob, sys, xml.etree.ElementTree as ET
d, cls, name = sys.argv[1:4]
for p in glob.glob(f'{d}/TEST-*.{cls}.xml'):
    for c in ET.parse(p).getroot().iter('testcase'):
        if c.get('name') == name:
            print('fail' if c.find('failure') is not None or c.find('error') is not None else 'skip' if c.find('skipped') is not None else 'pass'); sys.exit()
print('absent')
PY
}
golden_line() { python3 -I - "$AND/app/build/test-results/testDebugUnitTest" <<'PY'
import glob, sys, xml.etree.ElementTree as ET
out = []
for p in glob.glob(f'{sys.argv[1]}/TEST-*.TinyKitGoldenTest.xml') + glob.glob(f'{sys.argv[1]}/TEST-*.KitDropInTest.xml'):
    r = ET.parse(p).getroot(); so = (r.findtext('system-out') or '')
    out.append(f"{r.get('name').rsplit('.',1)[-1]}: {r.get('tests')} run, {r.get('failures')} failures, {r.get('errors')} errors, {r.get('skipped')} skipped")
    out += ['    ' + l.strip() for l in so.splitlines() if 'rows decode' in l or l.startswith('DROPIN')]
print('\n'.join(out))
PY
}

log "drop-in start: kit $KIT (allow-fake=$ALLOW_FAKE, l1-only=$L1ONLY, editions ${EDITIONS[*]}), law $LAW_PACK, worktree $ROOT"
log "in the APK before: $(bundle_line "$BDIR")"

# 1. validate the kit (nothing written outside build/model-dropin)
ia=(inspect "$KIT" --law-pack "$LAW_PACK" --plan "$RUN/plan.json")
[ "$ALLOW_FAKE" = 1 ] && ia+=(--allow-fake); [ -n "$L1ARM" ] && ia+=(--l1-arm "$L1ARM"); [ -n "$L2ARM" ] && ia+=(--l2-arm "$L2ARM"); [ "$L1ONLY" = 1 ] && ia+=(--l1-only)
if ! python3 -I "$KIT_PY" "${ia[@]}" 2>&1 | tee -a "$LOG"; then log "REFUSED at validation; the bundle in the APK is unchanged"; exit 3; fi
python3 -I "$KIT_PY" view "$RUN/plan.json" "$RUN/kitview" >>"$LOG"
pj() { python3 -I -c 'import json,sys; v=json.load(open(sys.argv[1]));
for k in sys.argv[2].split("."): v = v.get(k) if isinstance(v, dict) else None
print("" if v is None else v)' "$RUN/plan.json" "$1"; }
FP="$(pj fingerprint)"; VERSION="$(pj version)"
L1TOKJ="$(pj layers.l1.tokenizer_json)"; L1TOKSHA="$(pj layers.l1.tokenizer_json_sha256)"
L2TOKJ="$(pj layers.l2.tokenizer_json)"; L2TOKSHA="$(pj layers.l2.tokenizer_json_sha256)"

SAME=0
if [ "$(python3 -I "$KIT_PY" fingerprint "$BDIR")" = "$FP" ] && python3 -I "$KIT_PY" verify "$BDIR" >>"$LOG" 2>&1; then
  SAME=1; log "this kit is already the bundle in the APK (fingerprint ${FP:0:16}, files verified): no re-copy"
fi

export CF_S05_KIT="$RUN/kitview" CF_S05_TOK_L2_JSON="$L2TOKJ"
[ "$ALLOW_FAKE" = 1 ] && export CF_DROPIN_ALLOW_FAKE=1
STAGE="$WORK/stage"
if [ "$SAME" = 0 ]; then
  # 2. compact tokenizers (cached by the tokenizer.json sha256)
  mkdir -p "$TOKC"
  if [ ! -s "$TOKC/$L1TOKSHA.cftk" ]; then
    node "$ROOT/scripts/ondevice/build-tokenizer-bin.mjs" "$L1TOKJ" "$TOKC/$L1TOKSHA.cftk.tmp" >>"$LOG" 2>&1 || { log "REFUSED: layer-1 tokenizer.json is not the mmBERT pipeline the app implements (build-tokenizer-bin.mjs)"; exit 3; }
    mv "$TOKC/$L1TOKSHA.cftk.tmp" "$TOKC/$L1TOKSHA.cftk"
  fi
  log "layer-1 tokenizer.bin (CFTK): $(stat -f %z "$TOKC/$L1TOKSHA.cftk") B sha256 $(shasum -a 256 "$TOKC/$L1TOKSHA.cftk" | cut -c1-12)"
  if [ -n "$L2TOKSHA" ]; then
    if [ ! -s "$TOKC/$L2TOKSHA.cfq3" ]; then
      log "building the layer-2 compact tokenizer (CFQ3) with the app's Kotlin code (one Gradle test run, shared lock)"
      CF_DROPIN_QWEN3_SRC="$L2TOKJ" CF_DROPIN_QWEN3_OUT="$TOKC/$L2TOKSHA.cfq3.tmp" gradle_tests '*KitDropInTest.buildLayer2CompactTokenizer' >"$RUN/gradle-tokenizer.log" 2>&1 || true
      if [ "$(junit KitDropInTest buildLayer2CompactTokenizer)" != pass ] || [ ! -s "$TOKC/$L2TOKSHA.cfq3.tmp" ]; then
        log "REFUSED: the layer-2 tokenizer.json could not be compiled (see $RUN/gradle-tokenizer.log)"; exit 3; fi
      mv "$TOKC/$L2TOKSHA.cfq3.tmp" "$TOKC/$L2TOKSHA.cfq3"
    fi
    log "layer-2 tokenizer.bin (CFQ3): $(stat -f %z "$TOKC/$L2TOKSHA.cfq3") B sha256 $(shasum -a 256 "$TOKC/$L2TOKSHA.cfq3" | cut -c1-12)"
  fi
  # 3. stage the bundle exactly as the APK will carry it
  sa=(assemble "$RUN/plan.json" "$STAGE" --tok-l1 "$TOKC/$L1TOKSHA.cftk"); [ -n "$L2TOKSHA" ] && sa+=(--tok-l2 "$TOKC/$L2TOKSHA.cfq3")
  python3 -I "$KIT_PY" "${sa[@]}" 2>&1 | tee -a "$LOG" || { log "REFUSED: staging failed"; exit 3; }
  CHECK_ASSETS="$STAGE"
else
  CHECK_ASSETS="$AND/app/src/main/assets"
fi

# 4. the app's own loader on the staged files + the kit golden tests (JVM; the ONNX session is the only stand-in)
log "app loader on the staged bundle + kit golden tests (Gradle test run, shared lock)"
export CF_S05_TOK_L1_BIN="$CHECK_ASSETS/models/student-05/l1/tokenizer.bin"
CF_DROPIN_ASSETS="$CHECK_ASSETS" gradle_tests '*KitDropInTest.stagedBundleLoadsThroughTheAppRuntime' '*TinyKitGoldenTest' >"$RUN/gradle-validate.log" 2>&1 || true
bad=0
check_list=("KitDropInTest:stagedBundleLoadsThroughTheAppRuntime" "TinyKitGoldenTest:layer1DecoderGolden" "TinyKitGoldenTest:layer1TextGoldenFacts" "TinyKitGoldenTest:textGoldenTokenizesTheSame")
[ "$L1ONLY" = 1 ] || check_list+=("TinyKitGoldenTest:layer2DecoderGolden" "TinyKitGoldenTest:layer2TextGoldenFacts")
for t in "${check_list[@]}"; do r="$(junit "${t%%:*}" "${t#*:}")"; [ "$r" = pass ] || { log "  $t: $r"; bad=1; }; done
GOLDEN="$(golden_line)"; echo "$GOLDEN" | tee -a "$LOG"
if [ "$bad" = 1 ]; then log "REFUSED: the app loader or a kit golden test did not pass (see $RUN/gradle-validate.log); the bundle in the APK is unchanged"; exit 4; fi

# 5. desktop ORT cross-check of the shipped model files against the export's golden outputs (reference only)
ORTLINE="skipped"
if [ "$ORT" = 1 ] && [ -x "$ORT_PY" ] && "$ORT_PY" -I -c 'import onnxruntime, numpy' 2>/dev/null; then
  if ! "$ORT_PY" -I "$HERE/kit_ort_check.py" "$CHECK_ASSETS/models/student-05" "$RUN/kitview" >"$RUN/ort-check.txt" 2>&1; then
    cat "$RUN/ort-check.txt" | tee -a "$LOG"; log "REFUSED: desktop ORT check failed; the bundle in the APK is unchanged"; exit 5; fi
  grep -v '^ORT_CHECK_JSON' "$RUN/ort-check.txt" | tee -a "$LOG"; ORTLINE="$(grep -v '^ORT_CHECK_JSON' "$RUN/ort-check.txt" | tr '\n' ' ')"
else log "desktop ORT check skipped (no python with onnxruntime at $ORT_PY, or --no-ort)"; fi

# 6. swap in (the previous bundle is kept for --rollback)
if [ "$SAME" = 0 ]; then
  rm -rf "$WORK/prev.new"; [ -d "$BDIR" ] && mv "$BDIR" "$WORK/prev.new"
  mv "$STAGE/models/student-05" "$BDIR"; rm -rf "$STAGE"
  rm -rf "$PREV"; [ -d "$WORK/prev.new" ] && mv "$WORK/prev.new" "$PREV"
  log "swapped in: $(bundle_line "$BDIR") (previous kept: $(bundle_line "$PREV"))"
fi
python3 -I "$KIT_PY" verify "$BDIR" | tee -a "$LOG"

# 7. full check: unit tests (goldens again, loader on the bundle in place), lint, debug + release + testbed APKs, APK model checks
#    once per edition (full: app-<type>*.apk with both layers; lite: app-lite-<type>*.apk, layer 2 left out by the build)
CHECKRC=skipped
if [ "$BUILD" = 1 ]; then
  OUT="$WORK/out/$VERSION"; rm -rf "$OUT"; mkdir -p "$OUT"
  for ED in "${EDITIONS[@]}"; do
    CL="$RUN/check-$ED.log"
    log "full check, $ED edition (check.sh, -Pmodels.requireReal=true -Papp.edition=$ED, shared lock)"
    set +e
    (cd "$ROOT" && CF_GRADLE_PROPS="-Pmodels.requireReal=true -Papp.edition=$ED" CF_DROPIN_ASSETS="$AND/app/src/main/assets" \
       ${LOCK:+"$LOCK"} bash tools/dev/android/check.sh) >"$CL" 2>&1
    CHECKRC=$?; set -e
    sed -n '/== summary/,$p' "$CL" | tee -a "$LOG"
    grep -E 'bundled models match|PLACEHOLDER|UNSIGNED|signed with|lite edition:' "$CL" | sort -u | tee -a "$LOG" || true
    if [ "$CHECKRC" != 0 ]; then
      if [ "$KEEP" = 0 ] && [ "$SAME" = 0 ]; then swap_back; log "CHECK FAILED ($ED edition, exit $CHECKRC): rolled back to $(bundle_line "$BDIR"); see $CL"
      else log "CHECK FAILED ($ED edition, exit $CHECKRC): bundle kept (--keep-on-fail or same kit); see $CL"; fi
      exit 6
    fi
    if [ "$ED" = lite ]; then STEM=app-lite; else STEM=app; fi
    for a in "$AND"/app/build/outputs/apk/debug/"$STEM"-debug*.apk "$AND"/app/build/outputs/apk/release/"$STEM"-release*.apk; do
      [ -f "$a" ] && cp "$a" "$OUT/unbubble-$VERSION-$(basename "$a" .apk | sed 's/^app-//').apk"; done
  done
  (cd "$OUT" && shasum -a 256 *.apk > SHA256SUMS)
fi

# 8. report (names, sizes, hashes, counts; no text)
python3 -I - "$RUN" "$BDIR" "$CHECKRC" "${OUT:-}" "$(( $(date +%s) - T0 ))" "$ORTLINE" "$KIT" <<'PY' | tee "$RUN/report.md"
import json, os, subprocess, sys
run, bdir, rc, out, secs, ortline, kit = sys.argv[1:8]
plan = json.load(open(os.path.join(run, 'plan.json'))); idx = json.load(open(os.path.join(bdir, 'model-bundle.json')))
L = []; w = L.append
w(f'# drop-in report {os.path.basename(run)}'); w('')
w(f'- kit: {kit}' + ('  **FAKE REHEARSAL KIT (random weights)**' if idx.get('source', {}).get('fake') else ''))
w(f'- bundle: {idx["bundle"]} version {idx["version"]}, law {plan["law_pack"]}, fingerprint {plan["fingerprint"][:16]}')
for k, l in sorted(idx['layers'].items()):
    w(f'- {k}: {l["student"]}')
    for f in l['files']: w(f'  - {f["path"]}  {f["bytes"]:,} B  sha256 {f["sha256"]}  ({f["role"]})')
tot = sum(f['bytes'] for l in idx['layers'].values() for f in l['files']); w(f'- bundle total {tot:,} B ({tot/2**20:.1f} MiB)')
w(f'- desktop ORT: {ortline}')
g = open(os.path.join(run, 'log.txt')).read()
w('- loader + golden tests:'); [w('  ' + x) for x in g.splitlines() if x.startswith(('KitDropInTest', 'TinyKitGoldenTest')) or x.startswith('    ')]
for ed in ('full', 'lite'):
    p = os.path.join(run, f'check-{ed}.log')
    if os.path.isfile(p):
        c = open(p).read().splitlines()
        w(f'- full check, {ed} edition:'); [w('  ' + x) for x in c if x.startswith(('unit tests:', 'lint:', '== summary'))]
if out and os.path.isdir(out):
    for n in sorted(os.listdir(out)):
        if n.endswith('.apk'): w(f'- APK {n}: {os.path.getsize(os.path.join(out, n)):,} B ({os.path.getsize(os.path.join(out, n))/2**20:.1f} MiB)')
    w(f'- APKs + SHA256SUMS: {out}')
w(f'- took {secs} s; log {os.path.join(run, "log.txt")}')
w('- NOTE: the model files are NOT for git (the placeholder stays committed): `drop-in-model.sh --restore-placeholder` before committing anything under assets/models.')
print('\n'.join(L))
PY
log "done: $VERSION"
