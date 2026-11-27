#!/usr/bin/env bash
# Usage: source tools/dev/android/env.sh
# Sets JAVA_HOME, ANDROID_HOME, ANDROID_SDK_ROOT and PATH for the Mac Android toolchain.
# (Meant to be sourced; do not set shell options here.)
export JAVA_HOME="${JAVA_HOME:-/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
_cf_ok=1
for _p in "$JAVA_HOME/bin/java" "$ANDROID_HOME/platform-tools/adb" "$ANDROID_HOME/emulator/emulator"; do
  if [ ! -x "$_p" ]; then echo "env.sh: missing $_p" >&2; _cf_ok=0; fi
done
unset _p
if [ "$_cf_ok" != 1 ]; then unset _cf_ok; return 1 2>/dev/null || exit 1; fi
unset _cf_ok
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
