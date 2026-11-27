# Building the Unbubble Android app

0.1 preview. License: Apache-2.0 (`LICENSE`). Third-party notices: `../NOTICE` and, inside the app,
`apps/android/app/src/main/res/raw/open_source_licenses.txt`.

## What is here

- `apps/android/` — the app (`:app`, Kotlin + Jetpack Compose).
- `packages/contracts/vectors/` and `packages/contracts/src/version.ts` — shared test vectors and version stamps the
  Android unit tests read.
- `tools/dev/android/` — `check.sh` (unit tests, lint, debug and release APKs), `drop-in-model.sh` (put a model kit into
  the APK) and `env.sh` (toolchain variables for macOS; set `JAVA_HOME` and `ANDROID_HOME` yourself on other systems).

The repository ships a **placeholder model bundle** (`apps/android/app/src/main/assets/models/student-05/`), so a plain
build compiles and runs but cannot judge posts. The PP-OCR v6-tiny models for on-device text recognition are included.

## Requirements

- JDK 17, Android SDK (compile SDK as set in `apps/android/app/build.gradle.kts`), Android 10+ device or emulator.
- Node.js 20 or newer and Python 3, for `drop-in-model.sh` (it converts the tokenizer with `scripts/ondevice/build-tokenizer-bin.mjs`).
- First build needs internet access for Gradle to fetch dependencies. Later runs can be offline: set
  `CF_GRADLE_OFFLINE=--offline` for the scripts below.

## Build and test

```bash
cd app
bash tools/dev/android/check.sh          # unit tests + lint + debug and (unsigned) release APKs
# or directly:
cd apps/android && ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

## Put the real model in

The layer-1 phone model is in `../model/` (the `.onnx` file is a GitHub Release asset, see `../model/MODEL_CARD.md`).
Put the kit files (`student-manifest-2.l1-base.json`, `tokenizer.l1-base.json`, the two golden files) and the `.onnx` in one
folder, then:

```bash
bash tools/dev/android/drop-in-model.sh --l1-only /path/to/kit-folder   # checks, assembles, tests, builds
bash tools/dev/android/drop-in-model.sh --status                      # what is bundled now
bash tools/dev/android/drop-in-model.sh --restore-placeholder         # back to the placeholder
```

Optional: `CF_ORT_PYTHON=/path/to/python3` (with `onnxruntime` and `numpy`) enables the desktop ONNX Runtime cross-check.
The published kit has layer 1 only, so `--l1-only` is needed: it builds the lite edition (the default edition of every build),
whose APKs are named `app-lite-debug.apk` and `app-lite-release.apk` (copied, with their SHA-256 sums, to
`apps/android/build/model-dropin/out/<version>/`). The full edition (`-Papp.edition=full`) needs a kit with both layers.

## Release signing

Release builds are signed only if a properties file **outside the repository** exists: `$UNBUBBLE_SIGNING_PROPERTIES`,
or `~/.android-signing/keystore.properties`, with the keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Gradle
refuses a key or properties file inside the repository. Without it, the release APK is built unsigned. Generate and keep
your own key; never commit it.

## Names

"Unbubble", "戳泡泡" and the app icon are the names and mark of the original project. If you publish a modified build,
give it a different name and icon (see `../LICENSES.md`).
