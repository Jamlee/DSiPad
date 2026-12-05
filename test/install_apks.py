# Install the debug APKs on the attached phone the only way ColorOS allows.
#
#   python test\install_apks.py
#   python test\install_apks.py --force-install
#
# test/device_ui.py calls install_apks() before every UI run, so an APK is only installed when
# its bytes changed. Doing the install inside Gradle does not work: AGP installs over the same
# adb channel, ColorOS refuses the first install of a package there (Failure [-99], logcat
# "PC install attack detected"), and the one prompt it does show wants the lock-screen password.
# Upgrades of an already present package do pass, which is why the install only has to succeed
# once per package.
#
# Exit codes follow the gate rule: 0 installed or already up to date, 2 environment absent
# (no phone, panel off, unsupported model or ROM, ROM blocked it), 1 anything else.
#
# Supported phone: OPPO R17 Pro, model PBDM00, ColorOS V7.1 (Android 10) — the file manager
# screens this drives are that ROM's, so any other model or build exits 2 with a message instead
# of tapping blind.

import sys
from pathlib import Path

import device_ui

APKS = (
    device_ui.ANDROID / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk",
    device_ui.ANDROID / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug"
    / "app-debug-androidTest.apk",
)


def main(argv):
    force = "--force-install" in argv
    sdk = device_ui.sdk_dir()
    if not sdk:
        print("Android SDK not found (set sdk in AGENTS.local.md)", file=sys.stderr)
        return 2
    if not device_ui.devices(sdk):
        print("No device: nothing attached over adb (neither a pass nor a failure)")
        return 2
    why = device_ui.unsupported(sdk)
    if why:
        print(why + " (neither a pass nor a failure)")
        return 2
    if not device_ui.awake(sdk):
        print("Panel stays off: wake the phone and rerun (neither a pass nor a failure)")
        return 2
    missing = [a for a in APKS if not a.exists()]
    if missing:
        print("Missing %s (run gradlew assembleDebug assembleDebugAndroidTest)"
              % ", ".join(Path(a).name for a in missing), file=sys.stderr)
        return 1
    rc = device_ui.install_apks(sdk, APKS, force=force)
    if rc == "blocked":
        print("The ROM blocked the install on both paths; see docs/build.md", file=sys.stderr)
        return 2
    return 0 if rc == "ok" else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
