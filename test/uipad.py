"""Drive the standalone simpad app (com.jamlee.simpad) from a shell.

The app has four slots; each slot is a kernel input device built through /dev/uinput, so the product
sees a real controller instead of a private channel. Nothing here is part of DSiPad.

    python test\\uipad.py prep                 # adb root, /dev/uinput writable, SELinux permissive, LAN cut
    python test\\uipad.py install <apk>        # install the simpad apk
    python test\\uipad.py run "attach 1 ds4; down 1 cross"
    python test\\uipad.py state                # the app's own readback, files/simpad.json
    python test\\uipad.py devices              # what the kernel has, as the system sees it

Exit codes: 0 done, 1 the command failed, 2 the environment is not there (no adb device, no apk),
3 the pads cannot be created on this machine (no root / no /dev/uinput).
"""
import argparse
import json
import os
import shutil
import subprocess
import sys

import leases

PKG = "com.jamlee.simpad"
RECEIVER = PKG + "/.SimReceiver"
ACTION = PKG + ".CMD"


def adb(*args, want=None):
    """Run adb and return stdout. `want` says what a failure means, because the two failures here
    are fixed by different people: a missing device is a cable, a refused open is a root problem."""
    exe = os.environ.get("ADB") or shutil.which("adb") or "adb"
    cmd = [exe] + list(args)
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
    if p.returncode != 0:
        if want:
            sys.stderr.write(p.stdout + p.stderr)
            sys.exit(2)
        raise RuntimeError(p.stderr or p.stdout)
    return p.stdout


def shell(cmd, want=None):
    return adb("shell", cmd, want=want)


def cut_data():
    """Turn mobile data off, and say what happened.

    An image without telephony (`Can't find service: phone`) has no data link to cut, so the answer
    there is "absent" rather than a failure — the LAN is already gone with Wi-Fi and airplane mode.
    """
    out = shell("svc data disable 2>&1; echo rc=$?")
    if "Can't find service" in out:
        return "no telephony on this image"
    return out.strip().splitlines()[-1]


def prep():
    """Give the app what an unrooted phone cannot: a writable /dev/uinput and a permissive policy
    for the shell-owned adbd on an emulator image.

    It also cuts the emulator off the LAN. An AVD carries the same saved iPad address as the phone
    and reaches 10.1.2.x through `eth0` (the qemu NAT), so a scenario running there sends HELLO,
    THEME and GONE to the real iPad and restarts its app — while a person is using it. The emulator
    has no business on that network: every case it is allowed to run reads the app's own probe or
    the screen's texts, and neither needs a socket. `adb` is unaffected — it travels the qemu pipe,
    not the emulator's network stack.

    Every line below is load-bearing, and the ones that look like setup detail are the ones a later
    reader is most likely to delete. Removing them does not make a case fail loudly: it makes the
    bench absent, the hot-plug cases skip, and a skip is a red step in the gate.
    """
    # Root is the point of the two lines after this one: `chmod` on a device node and `setenforce`
    # are both refused to the `shell` user. This restarts adbd as root and drops the transport for
    # a moment, so the wait is not politeness — the next command would hit a dead one.
    out = adb("root")
    adb("wait-for-device")
    print(out.strip())
    # The node ships as `crw-rw---- uhid uhid`. The bench app is neither `uhid` nor the shell user,
    # so opening /dev/uinput for write returns EACCES, `pads.absent_reason()` reports the missing
    # permission and the five hot-plug cases skip. This line is the difference between the bench
    # running and the gate recording "手柄 bench 不在场" as a failure.
    shell("chmod 666 /dev/uinput", want="no /dev/uinput on this image")
    # Openness alone is not enough: the node's type is `uhid_device` and policy denies an app domain
    # the write even when the mode says 666 — the open fails with `ls -l` looking perfectly correct,
    # which is the version of this that costs an afternoon. Both properties are per-boot state, so
    # prep has to be run again after every reboot of the AVD.
    shell("setenforce 0")
    print(shell("ls -lZ /dev/uinput").strip())
    print(shell("getenforce").strip())
    # Cut the network before the first case can open a socket. Without these four lines a case on
    # this AVD talks to the real iPad over the qemu NAT and restarts its app. `svc wifi disable`
    # alone is not enough on an image whose data link is up, and airplane mode is what keeps a case
    # from re-enabling either one mid-run.
    shell("svc wifi disable")
    print("data: %s" % cut_data())
    shell("settings put global airplane_mode_on 1")
    shell("am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true >/dev/null 2>&1")
    print("offline: %s" % shell("settings get global airplane_mode_on").strip())
    # A fresh image leaves the app's own permission prompt on screen. It covers the home card, so
    # every scenario fails with "找不到「映射」" while the build is perfectly fine — that cost a run.
    # Granting is what a person tapping 「允许」 does, and it is idempotent.
    if "com.jamlee.ds4ipad" in shell("pm list packages com.jamlee.ds4ipad"):
        # POST_NOTIFICATIONS exists from API 33; granting it on Android 10 raises
        # "Unknown permission", so the grant is skipped on the older SDK levels.
        sdk = shell("getprop ro.build.version.sdk").strip()
        if sdk.isdigit() and int(sdk) >= 33:
            shell("pm grant com.jamlee.ds4ipad android.permission.POST_NOTIFICATIONS")
        pin_language()
    return 0


def pin_language():
    """Pin the app's `lang` slot to zh on the bench AVD.

    A fresh image follows the system locale (English here); the bench scenarios assert the Chinese
    card labels, so the app's own preference is set instead of waiting on the system language.
    Idempotent: an existing `lang` value wins.
    """
    pkg = "com.jamlee.ds4ipad"
    path = "/data/data/%s/shared_prefs/ds4ipad.xml" % pkg
    raw = shell("cat %s 2>/dev/null; true" % path)
    if 'name="lang"' in raw:
        return
    if "<map>" in raw:
        raw = raw.replace("<map>", '<map><string name="lang">zh</string>', 1)
    else:
        raw = '<map><string name="lang">zh</string></map>'
    shell("echo '%s' > %s" % (raw.replace("'", "'\\''"), path))


def install(apk):
    if not os.path.exists(apk):
        sys.stderr.write("no apk at %s (build: gradlew :simpad:assembleDebug)\n" % apk)
        return 2
    adb("install", "-r", "-g", apk)
    return 0


def run(line):
    # One remote command, quoted once: a bare ';' would be read by the device shell as a separator.
    q = "'" + line.replace("'", "'\\''") + "'"
    shell("am broadcast -n %s -a %s --es cmd %s" % (RECEIVER, ACTION, q), want="app not installed")
    return state()


def state():
    raw = shell("cat /data/data/%s/files/simpad.json 2>/dev/null" % PKG)
    if not raw.strip():
        sys.stderr.write("no readback yet: run a command first\n")
        return 3
    doc = json.loads(raw.strip().splitlines()[-1])
    print(json.dumps(doc, ensure_ascii=False, indent=2))
    if not doc.get("ok", False):
        sys.stderr.write(doc.get("err", "") + "\n")
        return 3
    return 0


def devices():
    """What the kernel says is attached. A pad that is not in this list is not there, whatever the
    app's report claims."""
    out = shell("getevent -pl 2>/dev/null")
    if not out.strip():
        sys.stderr.write("getevent printed nothing: SELinux or a missing toolbox binary\n")
        return 3
    for name, caps in parse_getevent(out).items():
        print("%-28s keys=%d axes=%d" % (name, len(caps["keys"]), len(caps["axes"])))
    return 0


def parse_getevent(out):
    """{device name: {'keys': [...], 'axes': [...]}} from `getevent -pl`.

    The list wraps: one `KEY (0001):` line followed by continuation lines that carry names only, so
    the block a line belongs to has to be remembered. Reading just the first line of each block is
    how a pad looks like it has four buttons.
    """
    found = {}
    cur = None
    group = None
    for raw in out.splitlines():
        t = raw.strip()
        if t.startswith("add device"):
            cur, group = None, None
            continue
        if t.startswith("name:"):
            cur = t.split('"')[1]
            found[cur] = {"keys": [], "axes": []}
            group = None
            continue
        if cur is None:
            continue
        if "):" in t:
            # "    KEY (0001): BTN_SOUTH  BTN_EAST" and, with -p, a trailing
            # ": value 0, min 0, max 1, ..." that is not a name.
            names = t.split("):", 1)[1].split(":")[0].split()
            if "(0001)" in t:
                group = "keys"
            elif "(0003)" in t:
                group = "axes"
            else:
                group = None
            if group:
                found[cur][group].extend(names)
        elif group:
            if t.startswith("input props") or t.startswith("events"):
                group = None
                continue
            # A continuation holds names only, and an axis one is followed by
            # ": value 0, min ..." — keep the tokens that are names and nothing else.
            found[cur][group].extend(
                x for x in t.split(":")[0].split()
                if x.startswith(("ABS_", "KEY_", "BTN_", "SW_")))
    return found
    return found


def compare(event):
    """Hold a simulated pad and a physical one side by side.

    Use it when a real pad is plugged in: the interesting question is not whether our numbers look
    right, but whether they are the numbers this machine gives a pad you can hold. `event` is the
    physical device's node, from `devices`.
    """
    out = shell("getevent -pl 2>/dev/null")
    found = parse_getevent(out)
    ours = [n for n in found if n == "Wireless Controller" or n == "Xbox Wireless Controller"]
    if not ours:
        sys.stderr.write("no simulated pad attached: run `run \"attach 1 ds4\"` first\n")
        return 3
    mine = found[ours[0]]
    theirs = shell("getevent -pl %s 2>/dev/null" % event)
    parsed = parse_getevent(theirs)
    if not parsed:
        sys.stderr.write("nothing at %s\n" % event)
        return 2
    name = list(parsed)[0]
    other = parsed[name]
    print("ours:  %s" % ours[0])
    print("their: %s" % name)
    for group in ("keys", "axes"):
        a, b = set(mine[group]), set(other[group])
        print("\n%s only ours:  %s" % (group, " ".join(sorted(a - b)) or "-"))
        print("%s only theirs: %s" % (group, " ".join(sorted(b - a)) or "-"))
    return 0


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="what", required=True)
    sub.add_parser("prep")
    p_inst = sub.add_parser("install")
    p_inst.add_argument("apk")
    p_run = sub.add_parser("run")
    p_run.add_argument("line")
    sub.add_parser("state")
    sub.add_parser("devices")
    p_cmp = sub.add_parser("compare")
    p_cmp.add_argument("event", help="the physical pad's node, e.g. /dev/input/event3")
    a = ap.parse_args()

    if a.what == "prep":
        return prep()
    if a.what == "install":
        return install(a.apk)
    if a.what == "run":
        return run(a.line)
    if a.what == "state":
        return state()
    if a.what == "compare":
        return compare(a.event)
    return devices()


if __name__ == "__main__":
    try:
        with leases.hold(["avd"], "uipad.py"):
            sys.exit(main())
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        sys.exit(3)