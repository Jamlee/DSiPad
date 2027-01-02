"""Install one version onto both real devices: the phone's APK and the iPad's deb.

No screenshots, no hand-tapping the ROM's installer. One command, the same every release.

Usage:
  python scripts/install.py                       # both devices, the version in test/contract.json
  python scripts/install.py phone                 # the phone only
  python scripts/install.py ipad                  # the iPad only
  python scripts/install.py all --version 0.4.2
  python scripts/install.py phone --apk some.apk  # an APK outside dist/
  python scripts/install.py phone --force         # reinstall even when the bytes match

The archive is `dist/v<version>/` as `scripts/build_deb.py` and the release job leave it: `DSiPad.apk`
and `dsipad_<version>_iphoneos-arm.deb`.

Phone: `test/device_ui.py` owns the install — the APK's sha256 against the installed package, then
one `pm install -r` as root, which is the only caller this ColorOS lets install. Nothing on the
phone is tapped, and a phone with no root exits 2 instead of waiting for a person.

iPad: the deb goes to `/tmp/doubao` and `dpkg -i` runs it. The maintainer script signs the daemon, the
tweak and the app at their final paths, reloads the daemon and refreshes the icon. This does not
restart SpringBoard and does not kill anything hard.

Exit codes: 0 installed or already current, 2 environment absent (no phone, no SSH, no archive),
1 anything else.
"""

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "test"))

import ipad as ipadctl  # noqa: E402  (scripts/ipad.py: the bounded SSH helpers)
import device_ui  # noqa: E402
import leases  # noqa: E402

REMOTE_DIR = "/tmp/doubao"


def version():
    with open(ROOT / "test" / "contract.json", encoding="utf-8") as f:
        return json.load(f)["version"]["name"]


def archive(ver):
    return ROOT / "dist" / ("v" + ver)


def default_apk(ver):
    return archive(ver) / "DSiPad.apk"


def default_deb(ver):
    return archive(ver) / ("dsipad_%s_iphoneos-arm.deb" % ver)


def deb_version(deb):
    """The version out of `dsipad_<version>_iphoneos-arm.deb`."""
    return deb.name.split("_")[1]


def install_phone(apk, force):
    """Return an exit code. Every refusal names the missing thing instead of guessing."""
    if not apk.is_file():
        print("no %s — build it, or point --apk at an APK (neither a pass nor a failure)" % apk,
              file=sys.stderr)
        return 2
    sdk = device_ui.sdk_dir()
    if not sdk:
        print("Android SDK not found (set ANDROID_HOME in `.env`)", file=sys.stderr)
        return 2
    if not device_ui.devices(sdk):
        print("no phone on adb — connect it and rerun (neither a pass nor a failure)",
              file=sys.stderr)
        return 2
    if not device_ui.awake(sdk):
        print("the panel stays off — wake the phone and rerun (neither a pass nor a failure)",
              file=sys.stderr)
        return 2
    print("phone: %s (%s)" % (apk.name, device_ui.host_label(sdk)))
    rc = device_ui.install_apks(sdk, (apk,), force=force)
    if rc == "noroot":
        print("this phone has no root: `pm install` as root is the only install the ROM allows",
              file=sys.stderr)
        return 2
    return 0 if rc == "ok" else 1


def install_ipad(deb, force):
    """Return an exit code. `dpkg` decides, and the installed state is read back afterwards."""
    if not deb.is_file():
        print("no %s — build it with scripts/build_deb.py (neither a pass nor a failure)" % deb,
              file=sys.stderr)
        return 2
    remote = REMOTE_DIR + "/" + deb.name
    try:
        if not force:
            # The version in the package name is the version dpkg recorded: a second run of the
            # same release is a no-op, which is what makes this safe to put at the end of every
            # release step.
            have = ipadctl.sh("dpkg -s com.jamlee.dsipad 2>/dev/null | sed -n 's/^Version: //p'")[1]
            if have.strip() and have.strip() == deb_version(deb):
                print("ipad: %s already installed, skipping" % have.strip())
                return 0
        ipadctl.must("mkdir -p " + REMOTE_DIR)
        r = subprocess.run([str(ipadctl.PSCP), "-sftp", "-batch", "-l", ipadctl.IPAD.get("user", "root"),
                            "-hostkey", ipadctl.IPAD.get("hostkey", ""),
                            "-pw", ipadctl.IPAD.get("password", ""), str(deb),
                            "%s:%s" % (ipadctl.IPAD["ip"], remote)],
                           capture_output=True, text=True, timeout=300)
        if r.returncode != 0:
            raise ipadctl.Unreachable("pscp failed: %s" % ((r.stdout or "") + (r.stderr or "")))
        # dpkg exits non-zero on a missing optional dependency as readily as on a broken package,
        # so the verdict comes from the state it leaves behind, not from the exit code.
        _, out = ipadctl.sh("dpkg -i %s 2>&1 | tail -4" % remote, timeout=300)
        state = ipadctl.must("dpkg -s com.jamlee.dsipad | grep -E '^(Status|Version):'")
        daemon = ipadctl.sh("launchctl list | grep -c com.jamlee.dsipadd")
        ipadctl.sh("rm -f %s" % remote)
    except ipadctl.Unreachable as e:
        print("iPad unreachable: %s (neither a pass nor a failure)" % e, file=sys.stderr)
        return 2
    print("ipad: %s" % deb.name)
    print(out)
    print(state)
    if "installed" not in state:
        print("dpkg did not leave the package installed", file=sys.stderr)
        return 1
    if daemon[1].strip() in ("", "0"):
        print("the daemon is not loaded — see /chimera/demo/dsipadd.log", file=sys.stderr)
        return 1
    print("daemon: %s process(es) under launchd" % daemon[1].strip())
    return 0


def main(argv):
    p = argparse.ArgumentParser(description="Install one version on the phone and the iPad.")
    p.add_argument("target", nargs="?", choices=("all", "phone", "ipad"), default="all")
    p.add_argument("--version", default=None)
    p.add_argument("--apk", default=None)
    p.add_argument("--deb", default=None)
    p.add_argument("--force", action="store_true")
    args = p.parse_args(argv)

    ver = args.version or version()
    wanted = {"all": ["phone", "ipad"], "phone": ["phone"], "ipad": ["ipad"]}[args.target]
    try:
        with leases.hold(wanted, "scripts/install.py %s" % args.target):
            rc = 0
            if args.target in ("all", "phone"):
                rc |= install_phone(Path(args.apk) if args.apk else default_apk(ver), args.force)
            if args.target in ("all", "ipad"):
                rc |= install_ipad(Path(args.deb) if args.deb else default_deb(ver), args.force)
            return rc
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        return 3


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))