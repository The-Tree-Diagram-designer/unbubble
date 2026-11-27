#!/usr/bin/env bash
# Usage: tools/dev/android/check.sh
# Offline Android gate: merged manifests (debug + release, so ManifestPolicyTest checks the RELEASE manifest too: no INTERNET),
# unit tests + lint + debug APKs (app, and the testbed when its fixtures exist) + the release APK (signed if a key is set up). Prints a summary.
# Waits up to 20 min if another Gradle build is running. Results here are build/unit results only.
# CF_GRADLE_PROPS (optional): extra Gradle arguments for both invocations, e.g. "-Pmodels.requireReal=true" (drop-in-model.sh),
# "-Papp.edition=lite" (the lite edition: layer 1 only, APKs app-lite-*.apk).
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,5p "$0"; exit 0;; esac
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
# shellcheck source=env.sh
source "$HERE/env.sh"
for i in $(seq 1 20); do
  pgrep -f 'GradleDaemon|GradleWrapperMain' >/dev/null || break
  echo "another Gradle is running; waiting ($i/20 min)"; sleep 60
done
if pgrep -f 'GradleDaemon|GradleWrapperMain' >/dev/null; then echo "Gradle still busy after 20 min" >&2; exit 2; fi
cd "$ROOT/apps/android"
rc=0
# The merged manifests first (a separate invocation, so they exist before any test reads them).
# shellcheck disable=SC2086
./gradlew ${CF_GRADLE_OFFLINE:-} --no-daemon --console=plain ${CF_GRADLE_PROPS:-} :app:processDebugMainManifest :app:processReleaseMainManifest || rc=$?
# The emulator testbed builds its feed from test fixtures that are not part of the public repository; skip it without them.
TESTBED=""
[ -f "$ROOT/tests/fixtures/en/claims.jsonl" ] && TESTBED=":testbed:assembleDebug"
# shellcheck disable=SC2086
./gradlew ${CF_GRADLE_OFFLINE:-} --no-daemon --console=plain --continue ${CF_GRADLE_PROPS:-} \
  :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease $TESTBED || rc=$?
echo; echo "== summary (gradle exit $rc) =="
ED="$(printf '%s' "${CF_GRADLE_PROPS:-}" | sed -n 's/.*-Papp\.edition=\([a-z]*\).*/\1/p')"
echo "edition: ${ED:-full} (APKs of this run: app${ED:+$([ "$ED" = lite ] && echo -lite)}-<type>*.apk)"
python3 -I - <<'PY'
import glob, xml.etree.ElementTree as ET
t=f=e=s=0
for p in glob.glob('app/build/test-results/testDebugUnitTest/*.xml'):
    r=ET.parse(p).getroot()
    t+=int(r.get('tests',0)); f+=int(r.get('failures',0)); e+=int(r.get('errors',0)); s+=int(r.get('skipped',0))
print(f"unit tests: {t} run, {f} failures, {e} errors, {s} skipped")
try:
    r=ET.parse('app/build/reports/lint-results-debug.xml').getroot()
    c={}
    for i in r.iter('issue'): c[i.get('severity')]=c.get(i.get('severity'),0)+1
    print("lint:", c or "no issues")
except Exception as ex: print("lint: no report", ex)
PY
for a in $(find app/build/outputs/apk testbed/build/outputs/apk -name '*.apk' 2>/dev/null | sort); do
  echo "$(shasum -a 256 "$a" | cut -c1-64)  apps/android/$a"
done
exit $rc
