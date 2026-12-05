"""Run the on-device UI suite across the lab's AVDs, one API level at a time.

  python test/emulator_matrix.py                       # every AVD the lab lists
  python test/emulator_matrix.py Android8 Android11    # just these
  python test/emulator_matrix.py --no-record           # run, print, write no json

For each AVD: boot it through the lab API, make sure the system language is Chinese (the UI cases
assert Chinese text), install android/out/DSiPad.apk, run `:app:connectedDebugAndroidTest` with
ANDROID_SERIAL pinned to that device, then read the JUnit XML Gradle leaves behind.

The point is a support statement that can be defended: a version is "tested" only if this script
ran the cases on it and the XML says so. A device that will not boot is recorded as absent, never
as passing, and the summary keeps the difference.

Writes android/out/emulator-matrix.json (one row per device) unless --no-record.
"""

import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import device_ui
import emutray

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "android" / "out"
RESULTS = ROOT / "android" / "app" / "build" / "outputs" / "androidTest-results"
APK = OUT / "DSiPad.apk"
BOOT_WAIT = 240


def adb(serial, *args, timeout=120):
    return subprocess.run([emutray.adb_exe(), "-s", serial, "shell"] + list(args),
                          capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=timeout)


def booted(serial):
    try:
        return (adb(serial, "getprop", "sys.boot_completed", timeout=30).stdout or "").strip() == "1"
    except subprocess.TimeoutExpired:
        return False


def wait_boot(serial, limit=BOOT_WAIT):
    """Wait for sys.boot_completed=1, tolerating the adb connection dropping mid-reboot."""
    end = time.time() + limit
    while time.time() < end:
        if booted(serial):
            return True
        subprocess.run([emutray.adb_exe(), "connect", serial], capture_output=True, text=True)
        time.sleep(5)
    return False


def locale_of(serial):
    return (adb(serial, "getprop", "persist.sys.locale").stdout or "").strip()


def set_chinese(dev_id, serial):
    """Make the AVD run in Chinese and return a connected serial, or "" when it cannot be done.

    A fresh AVD is en-US: the UI cases assert Chinese text, and without this every one of them
    fails for a reason that has nothing to do with the app. `adb root` works on the google_apis
    images the lab runs.
    """
    if locale_of(serial).lower().startswith("zh"):
        return serial
    subprocess.run([emutray.adb_exe(), "-s", serial, "root"], capture_output=True, text=True)
    time.sleep(2)
    subprocess.run([emutray.adb_exe(), "connect", serial], capture_output=True, text=True)
    adb(serial, "setprop", "persist.sys.locale", "zh-CN", timeout=30)
    subprocess.run([emutray.adb_exe(), "-s", serial, "reboot"], capture_output=True, text=True)
    time.sleep(10)
    subprocess.run([emutray.adb_exe(), "connect", serial], capture_output=True, text=True)
    try:
        subprocess.run([emutray.adb_exe(), "-s", serial, "wait-for-device"], timeout=180)
    except subprocess.TimeoutExpired:
        pass
    if wait_boot(serial) and locale_of(serial).lower().startswith("zh"):
        return serial
    # A hard reboot can leave the guest half up (SurfaceFlinger never registers). The API's own
    # stop/start is the way back: it tears the process down instead of talking to the guest.
    print("      locale did not stick, restarting through the API")
    try:
        emutray.stop(dev_id)
        dev = emutray.start(dev_id, wait=True, timeout=BOOT_WAIT)
        serial = emutray.connect(dev)
    except emutray.Absent as e:
        print("      restart failed: %s" % e)
        return ""
    return serial if locale_of(serial).lower().startswith("zh") else ""


def install(serial):
    r = subprocess.run([emutray.adb_exe(), "-s", serial, "install", "-r", str(APK)],
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       timeout=600)
    out = ((r.stdout or "") + (r.stderr or "")).strip()
    return "Success" in out, out[:300]


def run_ui(dev_id, serial):
    """Run the instrumentation suite on one device; returns (ok, xml summary dict)."""
    if RESULTS.exists():
        shutil.rmtree(RESULTS, ignore_errors=True)   # never read a previous device's XML
    g, jh = device_ui.gradle(), device_ui.java_home()
    if not g or not jh:
        raise RuntimeError("need Gradle and a JDK 17+ (set java_home_gradle / sdk in AGENTS.local.md)")
    env = dict(os.environ)
    env["JAVA_HOME"] = jh
    env["ANDROID_SERIAL"] = serial
    env.setdefault("ANDROID_HOME", str(device_ui.sdk_dir() or ""))
    env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
    log = OUT / ("emulator-%s.log" % dev_id.replace(".", "_"))
    with open(log, "w", encoding="utf-8", errors="replace") as fh:
        rc = subprocess.run([g, "--no-daemon", "-q", ":app:connectedDebugAndroidTest"],
                            cwd=str(ROOT / "android"), env=env, stdout=fh,
                            stderr=subprocess.STDOUT).returncode
    return rc == 0, read_xml(log)


def read_xml(log):
    """Gradle's JUnit XML for the run: totals plus the names of the failing cases."""
    files = sorted(RESULTS.rglob("*.xml")) if RESULTS.exists() else []
    if not files:
        tail = ""
        if log.exists():
            tail = "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-6:])
        return {"tests": 0, "failures": 0, "skipped": 0, "failed": [],
                "error": "no JUnit XML; gradle tail: %s" % tail.strip()}
    totals = {"tests": 0, "failures": 0, "skipped": 0, "failed": []}
    for f in files:
        root = ET.parse(f).getroot()
        for suite in ([root] if root.tag == "testsuite" else root.iter("testsuite")):
            totals["tests"] += int(suite.get("tests") or 0)
            totals["failures"] += int(suite.get("failures") or 0)
            totals["skipped"] += int(suite.get("skipped") or 0)
            for case in suite.iter("testcase"):
                if case.find("failure") is not None or case.find("error") is not None:
                    totals["failed"].append(case.get("name"))
    return totals


def main(argv):
    record = "--no-record" not in argv
    want = [a for a in argv if not a.startswith("--")]
    if not APK.exists():
        print("no %s — build first: python test\\gate.py --level pre-push" % APK)
        return 2
    if not emutray.base_url():
        print("no emulator.url in AGENTS.local.md")
        return 2
    ids = want or [d["id"] for d in emutray.devices()]
    rows = []
    for dev_id in ids:
        print("\n== %s ==" % dev_id)
        row = {"id": dev_id, "state": "absent", "why": ""}
        rows.append(row)
        # The lab hosts one AVD at a time; leave the previous one stopped instead of hoping the
        # next start is accepted alongside it.
        try:
            emutray.stop_all()
        except emutray.Absent:
            pass
        try:
            dev, serial = emutray.ensure(dev_id)
        except emutray.Absent as e:
            row["why"] = str(e)
            print("   absent: %s" % e)
            continue
        row["api"] = dev.get("androidapi")
        print("   booted  api=%s  %s" % (row["api"], serial))
        serial = set_chinese(dev_id, serial)
        if not serial:
            row["why"] = "could not put the device into zh-CN (UI cases assert Chinese text)"
            print("   absent: %s" % row["why"])
            continue
        ok, out = install(serial)
        if not ok:
            row["why"] = "install failed: %s" % out
            print("   absent: %s" % row["why"])
            continue
        print("   installed %s, running the UI suite" % APK.name)
        passed, xml = run_ui(dev_id, serial)
        row.update(xml)
        row["state"] = "pass" if passed else "fail"
        row["why"] = "" if passed else ("%d of %d cases failed: %s"
                                        % (len(xml["failed"]), xml["tests"],
                                           ", ".join(xml["failed"])))
        print("   %s  %d tests, %d failed, %d skipped  %s"
              % (row["state"].upper(), xml["tests"], xml["failures"], xml["skipped"],
                 row["why"]))
    print("\n%-12s %-6s %-6s %-7s %s" % ("device", "api", "state", "tests", "note"))
    for r in rows:
        print("%-12s %-6s %-6s %-7s %s" % (r["id"], r.get("api", "?"), r["state"],
                                           r.get("tests", 0), r["why"] or "-"))
    if record:
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / "emulator-matrix.json").write_text(
            json.dumps({"time": time.strftime("%Y-%m-%d %H:%M:%S"), "rows": rows},
                       ensure_ascii=False, indent=2), encoding="utf-8")
        print("\n-> %s" % (OUT / "emulator-matrix.json"))
    return 0 if all(r["state"] == "pass" for r in rows) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))