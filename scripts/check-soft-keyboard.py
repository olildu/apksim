#!/usr/bin/env python3
"""Checks the soft keyboard a `keyboard show` raises, against the app's own hide (testapks/keyboard-fixture).

The keyboard comes up for the explicit show and the app sees its insets. The app then hides it through both APIs
(InputMethodManager and WindowInsetsController), and 700 ms later reads the insets again: the keyboard must be down for
good, not raised again by the show. Usage: check-soft-keyboard.py PORT   (the instance runs keyboard-fixture.apk)
"""
import re
import subprocess
import sys
import time

DRIVE = __file__.rsplit("/", 1)[0] + "/drive.py"


def drive(port, *commands):
    result = subprocess.run([sys.executable, DRIVE, str(port), *commands], capture_output=True, text=True, timeout=60)
    assert result.returncode == 0, result.stderr
    return result.stdout


def main():
    port = int(sys.argv[1])
    assert "software keyboard on" in drive(port, "keyboard soft on"), "keyboard soft on did not take"
    drive(port, "keyboard show", "wait 1200")
    status = drive(port, "keyboard status")
    assert re.search(r"showing \(\d+ px\)", status), f"keyboard show did not raise the keyboard: {status}"
    drive(port, "tap-text Check keyboard", "wait 500")
    assert "ime: visible=true" in drive(port, "nodes"), "the app did not see the keyboard it was shown"
    drive(port, "tap-text Hide keyboard", "wait 1500")  # the app's hide, then its own read 700 ms later
    nodes = drive(port, "nodes")
    assert "ime: visible=false" in nodes, "the app still saw the keyboard 700 ms after it hid it"
    status = drive(port, "keyboard status")
    assert "hidden" in status and "showing" not in status, f"the keyboard came back after the app hid it: {status}"
    print("Soft keyboard: shown by keyboard show, hidden by the app's own hide, and it stays down.")


if __name__ == "__main__":
    main()
