#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew testDebugUnitTest
./gradlew lintDebug
adb_bin=${ANDROID_HOME:+$ANDROID_HOME/platform-tools/adb}
if [[ ! -x "$adb_bin" ]]; then adb_bin=adb; fi
devices=$("$adb_bin" devices)
if grep -Eq '[[:space:]]device$' <<< "$devices"; then
  ./gradlew connectedDebugAndroidTest
else
  echo "No authorized Android device connected. Device tests were not run." >&2
fi
