#!/bin/bash
# Checks that --locale is in effect before the app's Application.onCreate (testapks/locale-fixture): the app logs its
# default locale, its configuration's locale and a string read there, as a device gives them at startup. Runs --locale
# with a tag that has a country, one without, and -Dapksim.locale; the launch ends by itself (the activity finishes).
#   scripts/check-launch-locale.sh                                                  the Mac (a built checkout)
#   APKSIM="docker run ... -v DIR:/work IMAGE" OUTDIR=DIR scripts/check-launch-locale.sh  the Linux image
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/testapks/locale-fixture"
OUT="${OUTDIR:-$(mktemp -d)}"
[[ -n "${OUTDIR:-}" ]] || trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT"
cp "$SRC/locale-fixture.apk" "$OUT/"
fail=0
check() {  # NAME WANT-LOCALE WANT-GREETING [launch options...]: the line the app logs in onCreate
  local name="$1" want_locale="$2" want_greeting="$3"; shift 3
  local code=0 log="$OUT/$name.log" seen want
  if [[ -n "${APKSIM:-}" ]]; then APKSIM_LOGCAT=1 $APKSIM --timeout 60 "$@" locale-fixture.apk > "$log" 2>&1 || code=$?
  else APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --fresh --timeout 60 "$@" "$OUT/locale-fixture.apk" > "$log" 2>&1 || code=$?; fi
  seen="$(sed -n 's/^I\/localefixture: //p' "$log")"
  want="default=$want_locale configuration=$want_locale greeting=$want_greeting"
  if [[ "$code" == 0 && "$seen" == "$want" ]]; then
    echo "ok   $name: Application.onCreate sees $want_locale and \"$want_greeting\""
  else
    echo "FAIL $name (exit $code): want: $want"; echo "     saw:  ${seen:-nothing}"
    grep -m 3 -A 12 "FATAL EXCEPTION" "$log" || true
    fail=1
  fi
}
check locale-country pt-BR Oi --locale pt-BR
check locale-no-country pt Oi --locale pt
check locale-property pt-BR Oi --jvm -Dapksim.locale=pt-BR
check locale-region-number es Hello --locale es-419   # a numeric region has no qualifier: the language only
check locale-empty-language en-US Hello --locale pt_BR  # no language: as without --locale (the host's en-US)
check locale-empty-tag en-US Hello --locale ""
exit $fail
