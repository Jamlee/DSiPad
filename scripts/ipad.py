"""Talk to the jailbroken iPad from the host: status, app restart, logs, tweak install.

The credentials come from `.env` through `test/localenv.py`, so nothing about a real
machine lives in the repository.

`kill -9` is deliberately absent. A hard-killed app on this device sits in `TXs` — killed but never
reaped — and takes SpringBoard with it, which is how the iPad froze on 2026-12-10. Every stop here
is `SIGTERM` with a bounded wait, and a lingering process is reported instead of escalated.

Usage:
  python scripts/ipad.py status
  python scripts/ipad.py ra restart [--app com.libretro.dist.RetroArch]
  python scripts/ipad.py ra stop [--app ...]
  python scripts/ipad.py log [-n 40]
  python scripts/ipad.py tweak install [--src dist/ipad/rdmfi.dylib]

Exit codes: 0 done, 2 cannot reach the iPad, 3 the app did not stop in time.
"""

import argparse
import shlex
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "test"))

import leases  # noqa: E402
import localenv  # noqa: E402

IPAD = {
    "ip": localenv.get("IPAD_IP"),
    "hostkey": localenv.get("IPAD_HOSTKEY"),
    "password": localenv.get("IPAD_PASSWORD"),
}
PLINK = Path(localenv.get("PLINK", r"C:\Program Files\PuTTY\plink.exe"))
PSCP = PLINK.with_name("pscp.exe")

DEFAULT_APP = "com.libretro.dist.RetroArch"
TWEAK = "/Library/MobileSubstrate/DynamicLibraries/rdmfi.dylib"
DAEMON = "/chimera/demo/dsipadd"
LOG_GLOB = "rd_mfi.log"
# The tweak log lives inside the RetroArch container; the glob keeps it correct across reinstalls.
LOG_CMD = ("for f in /var/mobile/Containers/Data/Application/*/Documents/%s; do ls -t \"$f\"; done "
           "2>/dev/null | head -1" % LOG_GLOB)

STOP_WAIT = 12
BOOT_WAIT = 6


class Unreachable(RuntimeError):
    """The iPad does not answer ssh right now."""


def sh(cmd, timeout=30):
    """Run one shell line on the iPad and return (rc, output)."""
    if not IPAD.get("ip"):
        raise Unreachable("`.env` has no IPAD_IP")
    if not PLINK.exists():
        raise Unreachable("no ssh client: %s" % PLINK)
    argv = [str(PLINK), "-ssh", "-batch", "-hostkey", IPAD.get("hostkey", ""),
            "-l", IPAD.get("user", "root"), "-pw", IPAD.get("password", ""),
            IPAD["ip"], cmd]
    try:
        r = subprocess.run(argv, capture_output=True, text=True, encoding="utf-8",
                           errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired:
        raise Unreachable("iPad %s did not answer within %ss" % (IPAD["ip"], timeout))
    out = (r.stdout or "") + (r.stderr or "")
    out = "\n".join(l for l in out.splitlines()
                    if "authentication" not in l.lower() and "prompts" not in l.lower())
    return r.returncode, out.strip()


def must(cmd, timeout=30):
    rc, out = sh(cmd, timeout)
    if rc != 0:
        raise Unreachable(out.strip()[-200:] or "ssh failed with exit %d" % rc)
    return out


def pid_of(marker):
    """First live pid whose command line contains `marker`, or 0.

    Parsed here rather than on the device: this iOS 12 rootfs has no `awk`.
    """
    _, out = sh("ps -ax -o pid,command")
    for line in out.splitlines():
        parts = line.split(None, 1)
        if len(parts) == 2 and parts[0].isdigit() and marker in parts[1] \
                and "grep" not in parts[1]:
            return int(parts[0])
    return 0


def app_pid(bundle):
    """Pid of the app behind a bundle id, or 0.

    The executable lives under a UUID directory (`/var/containers/Bundle/Application/<uuid>/X.app/X`),
    so the bundle name is the only stable part of the command line.
    """
    return pid_of(bundle.rsplit(".", 1)[-1] + ".app")


def cmd_status(args):
    print(must("uptime"))
    print()
    for label, marker in (("dsipadd", "dsipadd"), ("RetroArch", DEFAULT_APP.rsplit(".", 1)[-1] + ".app")):
        pid = pid_of(marker)
        print("%-10s %s" % (label, "pid %d" % pid if pid else "not running"))
    _, tweak = sh("ls -l %s" % TWEAK)
    print("%-10s %s" % ("tweak", tweak.strip() or "missing"))
    _, daemon = sh("ls -l %s" % DAEMON)
    print("%-10s %s" % ("daemon", daemon.strip() or "missing"))
    log = must(LOG_CMD)
    if log:
        _, tail = sh("tail -3 %s" % shlex.quote(log), timeout=20)
        print()
        print("tweak log: %s" % log)
        print(tail)


def cmd_ra_stop(args):
    """SIGTERM, wait, and never escalate: a hard kill here freezes SpringBoard."""
    pid = app_pid(args.app)
    if not pid:
        print("RetroArch is not running")
        return 0
    must("kill -TERM %d" % pid)
    for _ in range(STOP_WAIT):
        subprocess.run(["ping", "-n", "2", "127.0.0.1"], capture_output=True)  # ~1 s, no shell
        if not app_pid(args.app):
            print("RetroArch stopped (pid %d)" % pid)
            return 0
    print("RetroArch (pid %d) ignored SIGTERM after %ss.\n"
          "It is probably suspended: unlock the iPad, keep it awake, then retry.\n"
          "Not escalating to kill -9 — that leaves the process in TXs and freezes SpringBoard."
          % (pid, STOP_WAIT), file=sys.stderr)
    return 3


def cmd_ra_restart(args):
    rc = cmd_ra_stop(args)
    if rc not in (0,):
        return rc
    # `-b` is required: a bare `uiopen <bundle>` prints its usage and launches nothing.
    must("uiopen -b %s >/dev/null 2>&1" % shlex.quote(args.app))
    for _ in range(BOOT_WAIT):
        subprocess.run(["ping", "-n", "2", "127.0.0.1"], capture_output=True)
        pid = app_pid(args.app)
        if pid:
            print("RetroArch started (pid %d)" % pid)
            return 0
    print("RetroArch did not start. `uiopen` returns 0 and launches nothing while the iPad is\n"
          "locked or its SpringBoard is still busy: unlock it, then run this again.",
          file=sys.stderr)
    return 3


def cmd_log(args):
    log = must(LOG_CMD)
    if not log:
        print("no tweak log yet — RetroArch has not loaded rdmfi", file=sys.stderr)
        return 3
    print(must("tail -%d %s" % (args.n, shlex.quote(log))))
    return 0


def cmd_tweak_install(args):
    """Ship a dylib that was cross-compiled on a Mac and replace the signed copy.

    Nothing compiles on the iPad: the device only receives the file, signs it at the final path and
    keeps the previous one as /tmp/doubao/rdmfi.bak. See `docs/build.md` for the Mac command.
    """
    src = ROOT / args.src
    if not src.is_file():
        print("no %s — cross-compile it on a Mac first (docs/build.md, iOS)" % src,
              file=sys.stderr)
        return 2
    must("mkdir -p /tmp/doubao")
    r = subprocess.run([str(PSCP), "-sftp", "-batch", "-l", IPAD.get("user", "root"),
                        "-hostkey", IPAD.get("hostkey", ""),
                        "-pw", IPAD.get("password", ""), str(src),
                        "%s:/tmp/doubao/rdmfi.new" % IPAD["ip"]],
                       capture_output=True, text=True, timeout=60)
    if r.returncode != 0:
        raise Unreachable("pscp %s failed: %s" % (src.name, (r.stdout or "") + (r.stderr or "")))
    steps = ("ldid -S /tmp/doubao/rdmfi.new && "
             "[ -f %s ] && cp %s /tmp/doubao/rdmfi.bak; "
             "cp /tmp/doubao/rdmfi.new %s && ls -l %s" % (TWEAK, TWEAK, TWEAK, TWEAK))
    print(must(steps))
    print("Restart RetroArch to load it: python scripts/ipad.py ra restart")
    return 0


def main(argv):
    p = argparse.ArgumentParser(description="Jailbroken iPad control, bounded and non-freezing.")
    sub = p.add_subparsers(dest="cmd", required=True)

    sub.add_parser("status").set_defaults(fn=cmd_status)

    ra = sub.add_parser("ra").add_subparsers(dest="ra_cmd", required=True)
    for name, fn in (("stop", cmd_ra_stop), ("restart", cmd_ra_restart)):
        one = ra.add_parser(name)
        one.add_argument("--app", default=DEFAULT_APP)
        one.set_defaults(fn=fn)

    log = sub.add_parser("log")
    log.add_argument("-n", type=int, default=40)
    log.set_defaults(fn=cmd_log)

    tw = sub.add_parser("tweak")
    tws = tw.add_subparsers(dest="tweak_cmd", required=True)
    inst = tws.add_parser("install")
    inst.add_argument("--src", default="dist/ipad/rdmfi.dylib")
    inst.set_defaults(fn=cmd_tweak_install)

    args = p.parse_args(argv)
    try:
        with leases.hold(["ipad"], "scripts/ipad.py %s" % args.cmd):
            return args.fn(args)
    except Unreachable as e:
        print("iPad unreachable: %s" % e, file=sys.stderr)
        return 2
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        return 3


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))