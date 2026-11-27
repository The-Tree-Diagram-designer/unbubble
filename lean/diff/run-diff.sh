#!/usr/bin/env bash
# run-diff.sh — differential test of the Lean model against the real JS law program (law-lean).
#
# Runs the Lean enumerator (`lake exe enumerate`, release build) and the JS enumerator (diff/enum-js.mjs: the real
# law-program-1.18, mode v3.33, read-only) over ALL 12,640,320 single-claim inputs in the same fixed order, then compares:
#   - total count (bytes, rows, inputs) and a format check of every input code on both sides,
#   - SHA-256 of each output stream (shasum, and again inside compare.mjs),
#   - SHA-256 per chunk (160 chunks = one (F1, F2, F3) block each, 79,002 inputs) to locate a mismatch,
#   - on a mismatch: the number of differing inputs and the first 20 (fact values from `--at` on both sides; the inputs are
#     synthetic fact combinations, no post text exists) with both codes and both verdicts,
#   - each program's own summary line against the other's and against a recount from its stream,
#   - Lean guard failures (the JS 432 guard) = 0, JS throws = 0, JS unexpected values = 0, the JS program pin.
# Then, unless switched off: the same for --fields verdict (plus: each verdict stream = the first letters of its full stream),
# an independent spot check (diff/spot.mjs: its own order from the schema file, its own encoder, the law program called
# directly) and a self-test of the comparison (25 planted one-character changes must all be found).
# Wall time and peak memory (macOS /usr/bin/time -l) are recorded for every step.
#
# Usage (from anywhere):
#   diff/run-diff.sh [--record] [--keep] [--work DIR] [--no-verdict] [--no-spot] [--no-selftest] [--spot-n N]
#     --record      also write the log and the chunk-hash table to diff/runs/<UTC time>.{log,chunks.tsv}
#     --keep        keep the work directory (the two 127 MB streams) instead of deleting it
#     --work DIR    work directory (default: a new mktemp directory under $TMPDIR)
# Exit: 0 identical and every check passed; 1 the streams differ; 3 a check failed (format, counts, guard, spot, selftest).
#
# Environment: elan in ~/.elan (Lean 4.36.0 pinned in lean-toolchain); node >= 20; the JS program at
# $LAW_PROGRAM_DIR/law-program.mjs (default: ../law-program of this repository). To keep the load low:
# LEAN_NUM_THREADS=6, one step at a time (the two enumerators run
# one after the other, both single-threaded), node with a 2-thread V8 pool. Writes only to the work directory and, with
# --record, to diff/runs/.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RECORD=0 KEEP=0 WORK="" DO_VERDICT=1 DO_SPOT=1 DO_SELFTEST=1 SPOT_N=20000
while [ $# -gt 0 ]; do
  case "$1" in
    --record) RECORD=1 ;;
    --keep) KEEP=1 ;;
    --work) WORK="$2"; shift ;;
    --no-verdict) DO_VERDICT=0 ;;
    --no-spot) DO_SPOT=0 ;;
    --no-selftest) DO_SELFTEST=0 ;;
    --spot-n) SPOT_N="$2"; shift ;;
    -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
    *) echo "unknown argument $1 (see --help)" >&2; exit 2 ;;
  esac
  shift
done

export PATH="$HOME/.elan/bin:$PATH" LEAN_NUM_THREADS=6 UV_THREADPOOL_SIZE=2
NODE=(node --v8-pool-size=2)
cd "$ROOT"
command -v lake >/dev/null || { echo "lake not found (elan in ~/.elan?)" >&2; exit 2; }
[ -x /usr/bin/time ] || { echo "/usr/bin/time not found" >&2; exit 2; }

STAMP="$(date -u +%Y-%m-%dT%H%M%SZ)"
AUTO_WORK=0
if [ -z "$WORK" ]; then WORK="$(mktemp -d "${TMPDIR:-/tmp}/law-lean-diff.XXXXXX")"; AUTO_WORK=1; else mkdir -p "$WORK"; fi
WORK="$(cd "$WORK" && pwd)"
if [ "$RECORD" = 1 ]; then mkdir -p "$ROOT/diff/runs"; LOG="$ROOT/diff/runs/$STAMP.log"; CHUNKS="$ROOT/diff/runs/$STAMP.chunks.tsv"
else LOG="$WORK/run.log"; CHUNKS="$WORK/chunks.tsv"; fi
exec > >(tee "$LOG") 2>&1
# cleanup: the big streams always go (unless --keep); a work dir this script made goes whole when the log is in diff/runs
cleanup() {
  [ "$KEEP" = 0 ] || return 0
  rm -f "$WORK"/lean.*.txt "$WORK"/js.*.txt "$WORK"/selftest-mutated.txt
  if [ "$AUTO_WORK" = 1 ] && [ "$RECORD" = 1 ]; then
    case "$WORK" in */law-lean-diff.??????) rm -f "$WORK"/*.time "$WORK"/*.out "$WORK"/*.err; rmdir "$WORK" 2>/dev/null || true ;; esac
  fi
}
trap cleanup EXIT

T0=$(date +%s)
FAILS=()
fail() { FAILS+=("$1"); echo "  CHECK FAILED: $1"; }
# "wall … user … max RSS … peak footprint …" from a /usr/bin/time -l -o file
tm() { awk '/ real /{w=$1;u=$3;s=$5} /maximum resident set size/{r=$1} /peak memory footprint/{p=$1}
            END{printf "wall %6.2f s  user %6.2f s  sys %5.2f s  max RSS %7.1f MiB  peak footprint %7.1f MiB", w,u,s,r/1048576,p/1048576}' "$1"; }
TIMES=()
timed() { # timed NAME OUT ERR CMD... : run CMD with stdout > OUT, stderr > ERR under /usr/bin/time -l; returns its exit code
  local name="$1" out="$2" err="$3"; shift 3
  local rc=0
  /usr/bin/time -l -o "$WORK/$name.time" "$@" > "$out" 2> "$err" || rc=$?
  TIMES+=("$(printf '%-22s %s' "$name" "$(tm "$WORK/$name.time")")")
  echo "  $name: exit $rc; $(tm "$WORK/$name.time")"
  return $rc
}

echo "== law-lean differential test (Lean model vs JS law program), $STAMP (UTC) = $(TZ=America/New_York date '+%Y-%m-%d %H:%M %Z')"
echo "repo $ROOT  HEAD $(git rev-parse --short HEAD)  uncommitted files $(git status --porcelain | wc -l | tr -d ' ')"
echo "$(lean --version | head -1); $(lake --version | head -1); node $(node --version); host $(hostname -s), $(sysctl -n hw.ncpu) CPUs, load $(sysctl -n vm.loadavg)"
echo "work dir $WORK (the two streams are deleted at the end unless --keep); log $LOG"

# ------------------------------------------------------------------ 1. build (release) and pin the binary
echo "== 1. build: lake build enumerate"
timed build "$WORK/build.out" "$WORK/build.err" lake build enumerate || { cat "$WORK/build.out" "$WORK/build.err"; echo "build failed"; exit 2; }
tail -1 "$WORK/build.out"
BIN="$ROOT/.lake/build/bin/enumerate"
# release build: every object linked into the executable was compiled with -O3 -DNDEBUG (Lake buildType release)
NOBJ=0
while IFS= read -r obj; do
  NOBJ=$((NOBJ + 1))
  grep -q 'traceArgs: #\[-O3, -DNDEBUG' "$obj.trace" || fail "not a release object: $obj"
done < <(grep -o '"[^"]*\.c\.o\.export"' "$BIN.rsp" | tr -d '"')
[ "$NOBJ" -gt 0 ] || fail "no objects listed in $BIN.rsp"
echo "  release build: $NOBJ objects linked, all compiled with -O3 -DNDEBUG (Lake buildType release)"
echo "  binary $BIN sha256 $(shasum -a 256 "$BIN" | cut -d' ' -f1)"
# `lake exe enumerate` runs this same binary: check on the first rows
if cmp -s <(lake exe enumerate --rows 50 2>/dev/null) <("$BIN" --rows 50 2>/dev/null); then echo "  lake exe enumerate --rows 50 = binary --rows 50: yes"
else fail "lake exe enumerate output differs from $BIN"; fi

# ------------------------------------------------------------------ one pass (full or verdict)
SUMMARY_FULL=""
pass() {
  local fields="$1" rc=0
  echo "== $2. --fields $fields: Lean, then JS, all inputs"
  timed "lean-$fields" "$WORK/lean.$fields.txt" "$WORK/lean.$fields.err" "$BIN" --fields "$fields" || fail "lean enumerate --fields $fields exited non-zero"
  sed 's/^/    lean stderr: /' "$WORK/lean.$fields.err"
  timed "js-$fields" "$WORK/js.$fields.txt" "$WORK/js.$fields.err" "${NODE[@]}" diff/enum-js.mjs --fields "$fields" || fail "enum-js.mjs --fields $fields exited non-zero"
  sed 's/^/    js stderr:   /' "$WORK/js.$fields.err"
  local hl hj
  hl="$(shasum -a 256 "$WORK/lean.$fields.txt" | cut -d' ' -f1)"; hj="$(shasum -a 256 "$WORK/js.$fields.txt" | cut -d' ' -f1)"
  echo "  shasum -a 256: lean $hl"
  echo "                 js   $hj   $([ "$hl" = "$hj" ] && echo SAME || echo DIFFERENT)"
  # the programs' own checks
  local sl sj
  sl="$(grep '^summary ' "$WORK/lean.$fields.err" || true)"; sj="$(grep '^summary ' "$WORK/js.$fields.err" || true)"
  [ -n "$sl" ] && [ "$sl" = "$sj" ] || fail "--fields $fields: the summary lines differ or are missing"
  grep -qx 'lean: guard_failures=0' "$WORK/lean.$fields.err" || fail "--fields $fields: Lean guard failures (JS 432 guard) not 0"
  grep -qx 'js: throws=0 unexpected=0' "$WORK/js.$fields.err" || fail "--fields $fields: JS throws or unexpected values not 0"
  grep -q '(= pin)' "$WORK/js.$fields.err" || fail "--fields $fields: law-program.mjs is not the pinned file the model was written for"
  # the comparison
  local extra=()
  [ "$fields" = full ] && extra=(--chunks-out "$CHUNKS")
  timed "compare-$fields" "$WORK/compare.$fields.out" "$WORK/compare.$fields.err" \
    "${NODE[@]}" diff/compare.mjs streams --fields "$fields" "$WORK/lean.$fields.txt" "$WORK/js.$fields.txt" \
    --first 20 --lean-bin "$BIN" --js-enum diff/enum-js.mjs ${extra[@]+"${extra[@]}"} || rc=$?
  cat "$WORK/compare.$fields.out" "$WORK/compare.$fields.err"
  [ "$rc" -le 1 ] || fail "compare.mjs --fields $fields: error (exit $rc)"
  grep -q "sha256=$hl " "$WORK/compare.$fields.out" && grep -q "sha256=$hj " "$WORK/compare.$fields.out" || fail "--fields $fields: compare.mjs and shasum disagree on a stream hash"
  # recount from the streams = each program's own summary line
  local rl rj
  rl="$(sed -n 's/^  lean recount: //p' "$WORK/compare.$fields.out")"; rj="$(sed -n 's/^  js   recount: //p' "$WORK/compare.$fields.out")"
  [ "$rl" = "$sl" ] || fail "--fields $fields: Lean summary line differs from the recount of its stream"
  [ "$rj" = "$sj" ] || fail "--fields $fields: JS summary line differs from the recount of its stream"
  [ "$fields" = full ] && SUMMARY_FULL="$sl"
  if [ "$rc" = 0 ]; then echo "  --fields $fields: IDENTICAL"; else echo "  --fields $fields: DIFFERENT (see above)"; DIFFERENT=1; fi
}

DIFFERENT=0
pass full 2
if [ "$DO_VERDICT" = 1 ]; then
  pass verdict 3
  echo "  verdict stream = first letter of each full code:"
  for s in lean js; do
    "${NODE[@]}" diff/compare.mjs project "$WORK/$s.full.txt" "$WORK/$s.verdict.txt" | sed "s/^/    $s: /" || fail "$s: verdict stream is not the projection of the full stream"
  done
  rm -f "$WORK"/lean.verdict.txt "$WORK"/js.verdict.txt
fi

if [ "$DO_SPOT" = 1 ]; then
  echo "== 4. independent spot check (diff/spot.mjs, $SPOT_N random inputs + chunk ends)"
  timed spot "$WORK/spot.out" "$WORK/spot.err" "${NODE[@]}" diff/spot.mjs "$WORK/lean.full.txt" "$WORK/js.full.txt" --n "$SPOT_N" || fail "spot check"
  cat "$WORK/spot.out" "$WORK/spot.err"
fi

if [ "$DO_SELFTEST" = 1 ]; then
  echo "== 5. self-test of the comparison (25 planted differences in a copy of the Lean stream)"
  timed selftest "$WORK/selftest.out" "$WORK/selftest.err" "${NODE[@]}" diff/compare.mjs selftest "$WORK/lean.full.txt" "$WORK" \
    --lean-bin "$BIN" --js-enum diff/enum-js.mjs || fail "self-test of the comparison"
  cat "$WORK/selftest.out" "$WORK/selftest.err"
fi

# ------------------------------------------------------------------ result
T1=$(date +%s)
echo "== times and peak memory (macOS /usr/bin/time -l; max RSS = maximum resident set size)"
for t in "${TIMES[@]}"; do echo "  $t"; done
echo "  (selftest, and compare when it looks up mismatches, include their --at child processes; any run of the Lean binary,"
echo "   even --at 0, takes ~1 s and ~900 MiB at start-up: the module initializer evaluates the closed term Facts.all, a 12.64M-element list)"
echo "  total wall time of run-diff.sh: $((T1 - T0)) s"
[ -n "$SUMMARY_FULL" ] && echo "  $SUMMARY_FULL"
echo "  chunk-hash table: $CHUNKS"
if [ "$DIFFERENT" = 1 ]; then echo "RESULT: DIFFERENT (Lean model and JS law program disagree; see the first differing inputs above)"; [ ${#FAILS[@]} -eq 0 ] || printf '  also failed: %s\n' "${FAILS[@]}"; exit 1; fi
if [ ${#FAILS[@]} -gt 0 ]; then echo "RESULT: CHECKS FAILED"; printf '  - %s\n' "${FAILS[@]}"; exit 3; fi
echo "RESULT: IDENTICAL on all 12,640,320 inputs (--fields full$([ "$DO_VERDICT" = 1 ] && echo ' and verdict')); every check passed"
