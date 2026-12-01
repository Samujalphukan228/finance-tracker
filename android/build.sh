#!/usr/bin/env bash
# Build the debug APK using the local toolchain installed in ~/.local/share/finance-build.
# Override the location with FINANCE_BUILD_HOME if you installed the tools elsewhere.
set -euo pipefail

BASE="${FINANCE_BUILD_HOME:-$HOME/.local/share/finance-build}"
export JAVA_HOME="$BASE/jdk"
export ANDROID_HOME="$BASE/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"

cd "$(dirname "$0")"
echo "sdk.dir=$ANDROID_HOME" > local.properties

"$BASE/gradle-8.7/bin/gradle" --no-daemon assembleDebug "$@"

echo
echo "APK: $(pwd)/app/build/outputs/apk/debug/app-debug.apk"
