#!/bin/bash
# Makes bin/java.sdk12 beside the JDK's bin/java: the same launcher marked as built with the macOS 12 SDK. macOS keeps
# register x18 for a process only when its main executable has an SDK before 13; Temurin's says 14. Android libraries
# built with GCC 4.9 keep values in x18 (OpenCV 3.4.1 crashed), and lose them at random (docs/internals/native.md
# "Rules"). `apksim` starts it when it is there. Only for a JDK in this checkout's work/: another one is not ours to add
# to. Needs vtool (the Xcode command line tools); without it nothing is made and the launcher uses bin/java.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$(uname -s)" == Darwin ]] || exit 0
source "$ROOT/scripts/jdk.sh"
[[ "$JDK" == "$ROOT/work/"* ]] || { echo "x18-java.sh: $JDK is not in work/: left as it is"; exit 0; }
FROM="$JDK/bin/java" OUT="$JDK/bin/java.sdk12"
[[ -x "$OUT" && ! "$FROM" -nt "$OUT" ]] && exit 0
xcrun --find vtool >/dev/null 2>&1 || { echo "x18-java.sh: no vtool (xcode-select --install): not made" >&2; exit 0; }
TMP="$(mktemp -d "$JDK/bin/.sdk12.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
codesign -d --entitlements "$TMP/entitlements" --xml "$FROM" 2>/dev/null
xcrun vtool -set-build-version macos 11.0 12.0 -replace -output "$TMP/java" "$FROM" 2>/dev/null  # warns: signature gone
chmod 755 "$TMP/java"
# The JIT and the loader need the entitlements the JDK's own signature gives it.
codesign -f -s - -o runtime --entitlements "$TMP/entitlements" "$TMP/java" 2>/dev/null
# Tried in bin/, where it finds the JDK's libraries, and renamed over the old one, which an app may be running.
mv "$TMP/java" "$OUT.new"
if ! "$OUT.new" -version >/dev/null 2>&1; then
  rm -f "$OUT.new"; echo "x18-java.sh: the marked launcher does not start" >&2; exit 1
fi
mv -f "$OUT.new" "$OUT"
