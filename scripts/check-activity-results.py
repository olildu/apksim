#!/usr/bin/env python3
"""Check result delivery and dialog focus in a running host, on the committed testapks/result-fixture/result-fixture.apk
(testapks/result-fixture/build.sh rebuilds it with an Android SDK).

APKSIM="docker run ... IMAGE" OUTDIR=DIR runs it in a container whose /work is DIR (CI's app part, scripts/ci-smoke.sh).
"""
from pathlib import Path
import difflib
import os
import re
import shlex
import shutil
import subprocess

ROOT = Path(__file__).resolve().parent.parent
FIXTURE = ROOT / "testapks/result-fixture/result-fixture.apk"


def main():
    env = dict(os.environ, APKSIM_NO_PIN="1", APKSIM_STANDBY="0", APKSIM_LOGCAT="1")
    if os.environ.get("APKSIM"):
        outdir = Path(os.environ["OUTDIR"])
        shutil.copy(FIXTURE, outdir / "result-fixture.apk")
        launcher, apk, cwd = shlex.split(os.environ["APKSIM"]), "result-fixture.apk", None
    else:
        shutil.copy(FIXTURE, ROOT / "work/result-fixture.apk")
        launcher, apk, cwd = ["./apksim", "--headless"], "work/result-fixture.apk", ROOT
    result = subprocess.run(
        launcher + ["--no-autofill", "--no-network", apk],
        cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=45,
    )
    if result.returncode:
        raise SystemExit(result.stdout[-4000:])
    actual = re.findall(r"^I/ResultCheck: (.+)$", result.stdout, re.MULTILINE)
    expected = ["resume 0", "focus 0 true"]
    # An opaque activity stops its caller. A dialog and an immediate finish only pause it.
    for page, state in enumerate(("started", "started", "paused", "paused"), start=1):
        expected.extend([f"result {page} {state} data=true", f"resume {page}", f"destroy {page}", f"focus {page} true"])
    expected.extend(["nested 106 true", "destroy 6", "result 5 started data=true",
                     "resume 5", "destroy 5", "focus 5 true",
                     "dialogFocus true", "result 7 started data=true",
                     "resume 7", "destroy 7", "focus 7 true",
                     # Late: its dialog is made on another looper 500 ms after its stop, and apksim hides it there; Cover, which
                     # had the focus, has it back at its check (3 s).
                     "cover focus true", "cover focus false", "cover focus true", "cover check true",
                     "resume 8", "done"])
    if actual != expected:
        raise SystemExit("\n".join(difflib.unified_diff(expected, actual, "expected", "actual", lineterm="")))
    print("Activity results: finish-time data and callback order passed in six cases including dialog focus and nested finish.")


if __name__ == "__main__":
    main()
