# The root shell on the Android machine under test, or the fact that it has none.
#
# `su` is not on PATH on every phone: this project's handset carries the binary at
# `/data/local/tmp/su` and nowhere else, so a bare `su -c` exits 127 with "inaccessible or not
# found" while the same command by absolute path answers uid 0 at once. The binary, and the shape of
# its command line, also differ between a phone and an AVD — see `FORMS`. The BDD suite and the UI
# suite both need the same two things of root — write a secure setting, install a package — so the
# search for the binary lives here, once, instead of in each caller.
#
# An unanswered prompt is read as "no root". Every call is bounded: a phone whose root manager wants
# a tap on the screen is an absent environment, not a reason to sit for a minute waiting for a
# person. `adb root` is not tried — it restarts adbd, drops the transport for a second or two and
# is refused on a user build anyway.

import os
import shlex
import shutil
import subprocess
import sys
from pathlib import Path

TEST = Path(__file__).resolve().parent
sys.path.insert(0, str(TEST))

import localenv  # noqa: E402


if localenv.get("ADB"):
    ADB = localenv.get("ADB")
elif os.name == "nt":
    ADB = str(Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe")
else:
    ADB = shutil.which("adb") or "adb"

# Where a root binary may be: PATH first, then the two places Magisk uses, then this handset's.
CANDIDATES = ("su", "/system/xbin/su", "/su/bin/su", "/data/local/tmp/su")

# How the binary wants the command. `su -c cmd` is what a root manager takes; AOSP's own su refuses
# that flag with `invalid uid/gid '-c'` and wants `su 0 sh -c cmd`. Both are asked for, once per
# binary, because an AVD and a phone disagree here and neither of them is wrong.
FORMS = ("c", "sh")

# Serial -> (the binary that answered, the form it answered in), `("", "")` included. One probe per
# machine per process: a missing binary costs an exit 127 in a few tens of milliseconds, but a
# prompting one costs the timeout.
_found = {}


def _exec(serial, exe, form, cmd, timeout):
    """Run `cmd` as uid 0 through `exe`; (exit code, output), or None when no reply arrives in time."""
    line = ("%s -c %s" % (exe, shlex.quote(cmd)) if form == "c"
            else "%s 0 sh -c %s" % (exe, shlex.quote(cmd)))
    try:
        r = subprocess.run([ADB, "-s", serial, "shell", line], capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired:
        return None
    return (r.returncode, (r.stdout or "") + (r.stderr or ""))


def _probe(serial):
    """(binary, form) that answers as uid 0 on this serial, `("", "")` when the machine has none."""
    if serial not in _found:
        answer = ("", "")
        for exe in CANDIDATES:
            for form in FORMS:
                got = _exec(serial, exe, form, "id", 8)
                if got and got[0] == 0 and "uid=0" in got[1]:
                    answer = (exe, form)
                    break
            if answer[0]:
                break
        _found[serial] = answer
    return _found[serial]


def path(serial):
    """The root binary that answers on this serial, or "" when the machine has no root."""
    return _probe(serial)[0]


def run(serial, cmd, timeout=15):
    """One command as uid 0: (exit code, output), or None when this machine has no root."""
    exe, form = _probe(serial)
    if not exe:
        return None
    return _exec(serial, exe, form, cmd, timeout)
