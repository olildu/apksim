#!/bin/bash
# Checks that native code keeps register x18 in the JVM apksim starts (scripts/x18-java.sh): 500,000 times, a library
# puts a value there, spins for some microseconds and reads it back. The JDK's own launcher loses hundreds to
# thousands of them.
# Mac only; passes without checking when the build did not make bin/java.sdk12.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$(uname -s)" == Darwin ]] || { echo "x18: a Mac's matter, skipped"; exit 0; }
source "$ROOT/scripts/jdk.sh"
[[ -x "$JDK/bin/java.sdk12" ]] || { echo "x18: $JDK has no bin/java.sdk12, skipped"; exit 0; }
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
cat > "$T/x18.c" <<'C'
#include <stdint.h>
long lost(long n) {
  long l = 0;
  uint64_t v = 0x1234567;
  for (long i = 0; i < n; i++) {
    uint64_t o;
    __asm__ volatile("mov x18, %1\n mov x9, #20000\n1: subs x9, x9, #1\n b.ne 1b\n mov %0, x18"
                     : "=r"(o) : "r"(v) : "x9", "cc");
    if (o != v) l++;
  }
  return l;
}
C
cat > "$T/X18.java" <<'J'
import java.lang.foreign.*;
import java.nio.file.Path;

class X18 {
  public static void main(String[] a) throws Throwable {
    var lost = Linker.nativeLinker().downcallHandle(
        SymbolLookup.libraryLookup(Path.of(a[0]), Arena.global()).find("lost").get(),
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
    System.out.println((long) lost.invoke(500_000L));
  }
}
J
cc -O1 -arch arm64 -ffixed-x18 -dynamiclib -o "$T/libx18.dylib" "$T/x18.c"
count() { "$1" --enable-native-access=ALL-UNNAMED "$T/X18.java" "$T/libx18.dylib"; }
count "$JDK/bin/java" > "$T/plain" & P=$!
KEPT="$(count "$JDK/bin/java.sdk12")"
wait "$P"
echo "x18: of 500000 values, bin/java lost $(cat "$T/plain"), bin/java.sdk12 lost $KEPT"
[[ "$KEPT" == 0 ]] || { echo "FAIL: bin/java.sdk12 loses x18 (docs/internals/native.md \"Rules\")" >&2; exit 1; }
