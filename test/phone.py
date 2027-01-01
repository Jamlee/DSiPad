# The phone under test: the files the app keeps, and the secure setting its service depends on.
#
# All of it goes through root, and root is asked for once per machine: `adb root` on a userdebug
# image (the lab's AVDs), a shell that is already uid 0 (an eng AVD), or the root binary `rootshell`
# finds (the phone, at a path only it knows). There used to be a second route — `run-as`, which
# answers a debuggable package and nothing else — and a copy of the accessibility repair in two
# other files. Neither is here now: one route in, one place for the switch.
#
# A machine with no root at all reads "" and writes False. That is not a pass and not a retry: the
# suite that wanted the file says so itself, and `release_smoke` refuses the machine outright.

import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

TEST = Path(__file__).resolve().parent
sys.path.insert(0, str(TEST))

import rootshell  # noqa: E402  (test/rootshell.py: where the root binary is, or that there is none)

PKG = "com.jamlee.ds4ipad"
SERVICE = PKG + "/" + PKG + ".PadAccessibilityService"

REMOTE_TMP = "/data/local/tmp"


def _adb(serial, *args, timeout=15):
    """One adb round trip: (exit code, stdout + stderr)."""
    try:
        r = subprocess.run([rootshell.ADB, "-s", serial] + list(args),
                           capture_output=True, text=True, encoding="utf-8", errors="replace",
                           timeout=timeout)
    except subprocess.TimeoutExpired:
        return 1, ""
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def _shell(serial, *args, timeout=15):
    return _adb(serial, "shell", *args, timeout=timeout)


# Serial -> whether adb's own shell is uid 0 there. One probe per machine per process.
_shell_root = {}


def _shell_is_root(serial):
    """Whether adb's shell answers as uid 0 here, after asking `adb root` once per process.

    Asking is cheap and answers itself: a production build prints "cannot run as root in production
    builds" and stays uid 2000, a userdebug one restarts adbd and comes back as uid 0. The answer is
    what gets remembered, so the restart happens once and the refusal costs one round trip.
    """
    if serial not in _shell_root:
        _adb(serial, "root", timeout=20)
        _adb(serial, "wait-for-device", timeout=20)
        _, out = _shell(serial, "id", "-u")
        # An equality, not a suffix test: the shell uid on a phone is 2000, which also ends in "0".
        _shell_root[serial] = out.strip() == "0"
    return _shell_root[serial]


def _root(serial, cmd, timeout=15):
    """One command as uid 0 by whichever means this machine has: (exit code, output), or None.

    Two machines answer and the caller should not care which: a userdebug or eng image whose `adb
    shell` can be root, and a phone carrying a root binary at a path only `rootshell` knows. None
    means there is no root to give at all — the caller says so rather than trying a second route.
    """
    if _shell_is_root(serial):
        return _shell(serial, cmd, timeout=timeout)
    return rootshell.run(serial, cmd, timeout)


def read(serial, rel, pkg=PKG, timeout=15):
    """The text of a file in the app's own data directory (`files/page.json`), or "".

    Empty is the honest answer for "not written yet" and for "cannot be read"; callers tell those
    apart by what they expected to find, not by a third return value.
    """
    rel = rel.lstrip("/")
    got = _root(serial, "cat /data/data/%s/%s 2>/dev/null" % (pkg, rel), timeout)
    if got is None or got[0] != 0:
        return ""
    return got[1]


def write(serial, rel, text, pkg=PKG, timeout=30):
    """Put `text` at `rel` inside the app's data directory as the app's own file. True when it landed.

    With root the whole job is one round trip: `shared_prefs/` appears only once the app first saves
    something, so writing a preference into a package installed a second ago is exactly the case with
    no directory yet, and a preference owned by root is one the app can never save again. So the
    directory is created if missing, both are handed to the app's uid, and its owner is read back in
    the same command as the verdict — a truncated existing file already has the right owner, which
    makes `chown` there a no-op rather than a second trip.
    """
    rel = rel.lstrip("/")
    target = "/data/data/%s/%s" % (pkg, rel)
    parent = os.path.dirname(target)
    tmp = Path(tempfile.mkdtemp(prefix="dsipad-")) / os.path.basename(rel)
    tmp.write_text(text, encoding="utf-8")
    remote = "%s/%s" % (REMOTE_TMP, os.path.basename(rel))
    code, _ = _adb(serial, "push", str(tmp), remote, timeout=timeout)
    try:
        if code != 0:
            return False
        uid = _uid(serial, pkg)
        if not uid:
            return False
        got = _root(serial, "mkdir -p %s && cat %s > %s && chown %s:%s %s %s && "
                            "test \"$(stat -c %%u %s)\" = %s"
                            % (parent, remote, target, uid, uid, parent, target, target, uid),
                    timeout)
        return bool(got) and got[0] == 0
    finally:
        _shell(serial, "rm", "-f", remote)
        shutil.rmtree(tmp.parent, ignore_errors=True)


def remove(serial, *rels, pkg=PKG):
    """Delete files from the app's data directory."""
    rels = [r.lstrip("/") for r in rels]
    paths = " ".join("/data/data/%s/%s" % (pkg, r) for r in rels)
    got = _root(serial, "rm -f %s" % paths)
    return bool(got) and got[0] == 0


def _uid(serial, pkg):
    """The uid the package runs as, from `dumpsys package`; "" when it is not installed.

    `appId` is what Android 11 and later print at the head of the package block; older releases put
    the same number after `userId=`, so both are asked for and the first one wins.
    """
    code, out = _shell(serial, "dumpsys", "package", pkg)
    hit = re.search(r"(?:appId|userId)=(\d+)", out or "")
    return hit.group(1) if hit else ""


def accessibility_on(serial):
    """Whether this app's accessibility service is in the system's enabled list right now."""
    _, svc = _shell(serial, "settings get secure enabled_accessibility_services")
    _, on = _shell(serial, "settings get secure accessibility_enabled")
    return "PadAccessibilityService" in svc and on.strip() == "1"


def enable_accessibility(serial):
    """Put the service back in the enabled list and read it back; True when it is on afterwards.

    `am force-stop` marks the package stopped, and the system answers that by dropping the service
    from the enabled list — every case that presses a pad through the service then measures nothing
    while the card still reads online. `_root` writes the switch from the outside on an eng AVD and
    on a rooted phone alike; a machine with neither cannot, and then the caller says a person has to
    flip it rather than carry on quietly. Writing the switch is also what makes the system bind the
    service and start the app again, so it is repaired before a restart and never where the app is
    meant to stay dead.
    """
    if accessibility_on(serial):
        return True
    _root(serial, "settings put secure enabled_accessibility_services %s && "
                  "settings put secure accessibility_enabled 1" % SERVICE)
    return accessibility_on(serial)
