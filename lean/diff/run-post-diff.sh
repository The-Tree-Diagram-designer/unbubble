#!/usr/bin/env bash
# run-post-diff.sh — differential tests beyond the flat single-claim space (law-lean):
#   multi  : random posts of 1-3 claims (N, seed) + every ordered pair of per-claim classes (diff/post-js.mjs pairs)
#   trace  : every single claim x trace x incidental_trace (12,640,320 x 49) + random 1-3-claim posts with trace results
#   doubt  : random single-claim posts with runner-up readings under doubt-cut-1 (diff/doubt-js.mjs vs lake exe doubt)
# Lean side: lake exe post / lake exe doubt (release build); JS side: the real law-program-1.18, mode v3.33, read-only.
# Usage: diff/run-post-diff.sh [multi|trace|doubt|all] [--record] [--n N] [--seed S]
# Exit 0 = identical everywhere. With --record the log goes to diff/runs/<UTC>.<what>.log. Temp files: a mktemp dir, removed.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WHAT="${1:-all}"; shift || true
RECORD=0 N=1000000 SEED=20261125
while [ $# -gt 0 ]; do case "$1" in --record) RECORD=1 ;; --n) N="$2"; shift ;; --seed) SEED="$2"; shift ;; *) echo "unknown $1"; exit 2 ;; esac; shift; done
export PATH="$HOME/.elan/bin:$PATH" LEAN_NUM_THREADS=6
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
STAMP="$(date -u +%Y-%m-%dT%H%M%SZ)"; LOG="$W/log"
log() { echo "$*" | tee -a "$LOG"; }
cd "$ROOT"
lake build post doubt >/dev/null
log "run-post-diff $WHAT  $STAMP  law-program.mjs sha256 $(shasum -a 256 "${LAW_PROGRAM_DIR:-$(cd "$(dirname "$0")/../../law-program" && pwd)}/law-program.mjs" | cut -c1-64)"
log "lean commit $(git rev-parse --short HEAD)$(git diff --quiet HEAD -- LawLean || echo '+dirty')"
FAIL=0
cmpset() { # name inputs-file js-cmd lean-cmd
  local name="$1" in="$2"
  local t0=$SECONDS
  eval "$3" < "$in" > "$W/$name.js" 2>> "$LOG"
  eval "$4" < "$in" > "$W/$name.lean" 2>> "$LOG"
  local n; n=$(wc -l < "$in" | tr -d ' ')
  if cmp -s "$W/$name.js" "$W/$name.lean"; then
    log "$name: IDENTICAL on $n inputs (sha256 inputs $(shasum -a 256 "$in" | cut -c1-16)…, outputs $(shasum -a 256 "$W/$name.js" | cut -c1-16)…; verdicts: $(cut -c1 "$W/$name.js" | sort | uniq -c | awk '{printf "%s=%s ", $2, $1}'); $((SECONDS - t0)) s)"
  else
    FAIL=1; log "$name: DIFFERENT: $(paste -d' ' "$W/$name.js" "$W/$name.lean" | awk '$1!=$2' | wc -l | tr -d ' ') of $n inputs; first:"
    paste -d'\t' "$in" "$W/$name.js" "$W/$name.lean" | awk -F'\t' '$2!=$3' | head -5 | tee -a "$LOG"
  fi
}
if [ "$WHAT" = multi ] || [ "$WHAT" = all ]; then
  node diff/post-js.mjs gen "$N" "$SEED" > "$W/rand.in"
  cmpset multi-random "$W/rand.in" "node diff/post-js.mjs eval" "./.lake/build/bin/post"
  node diff/post-js.mjs pairs > "$W/pairs.in" 2>> "$LOG"
  cmpset multi-pairs "$W/pairs.in" "node diff/post-js.mjs eval" "./.lake/build/bin/post"
fi
if [ "$WHAT" = trace ] || [ "$WHAT" = all ]; then
  # streamed (164,229,120 lines; no temp files): the two code streams go straight into cmp; the JS stream is also hashed and counted
  t0=$SECONDS
  if cmp <(node diff/post-js.mjs singles-trace | node diff/post-js.mjs eval --flat 2>> "$LOG" \
             | tee >(shasum -a 256 | cut -c1-16 > "$W/st.sha") >(awk '{c[substr($0,1,1)]++; n++} END{printf "n=%d ", n; for (k in c) printf "%s=%d ", k, c[k]}' > "$W/st.cnt")) \
         <(node diff/post-js.mjs singles-trace | ./.lake/build/bin/post --flat 2>> "$LOG") > "$W/st.cmp"; then
    sleep 2; log "trace-singles (flat decide, every single claim x trace x incidental_trace): IDENTICAL ($(cat "$W/st.cnt"); outputs sha256 $(cat "$W/st.sha")…; $((SECONDS - t0)) s)"
  else
    FAIL=1; log "trace-singles: DIFFERENT: $(cat "$W/st.cmp") (line N of: node diff/post-js.mjs singles-trace)"
  fi
  node diff/post-js.mjs gen "$N" "$((SEED + 1))" --trace > "$W/rt.in"
  cmpset trace-random "$W/rt.in" "node diff/post-js.mjs eval" "./.lake/build/bin/post"
fi
if [ "$WHAT" = doubt ] || [ "$WHAT" = all ]; then
  node diff/doubt-js.mjs gen "$N" "$((SEED + 2))" > "$W/rd.in"
  cmpset doubt-random "$W/rd.in" "node diff/doubt-js.mjs eval" "./.lake/build/bin/doubt"
  # level-5 exception answers only (F6a = one of the five exception impacts: S1, D17(a), the level-5 F8 rule)
  node diff/doubt-js.mjs gen "$((4 * N))" "$((SEED + 3))" | awk '{c=substr($0,5,1); if (c>="0" && c<="4") print}' > "$W/rx.in"
  cmpset doubt-level5 "$W/rx.in" "node diff/doubt-js.mjs eval" "./.lake/build/bin/doubt"
fi
log "result: $([ $FAIL = 0 ] && echo IDENTICAL || echo DIFFERENT)"
if [ $RECORD = 1 ]; then mkdir -p diff/runs; cp "$LOG" "diff/runs/$STAMP.$WHAT.log"; echo "recorded diff/runs/$STAMP.$WHAT.log"; fi
exit $FAIL
