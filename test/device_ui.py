#!/usr/bin/env python3
"""Device UI suite: install the APKs, run the androidTest cases with `am instrument`,
and write the same `test-results/v1` records the other suites write.

    python test\\device_ui.py                  # every UI case
    python test\\device_ui.py --filter=MainScreenTest
    python test\\device_ui.py --filter=InstallSmokeTest,MapAppliedTest
    python test\\device_ui.py --smoke           # the four classes worth a look on every turn
    python test\\device_ui.py --force-install   # reinstall even when the bytes match
    python test\\device_ui.py --install-only    # build and install, run nothing

Installing is one `pm install -r` run as root against a copy in `/data/local/tmp`. Nothing about
the phone's own screens is involved and nothing on it has to be tapped: the shell uid cannot write
a package itself, `adb install` is refused by this ROM ("PC install attack detected", Failure
[-99]), and a rooted `pm` is the caller that gets through. It takes about two seconds and — unlike
the file-manager route this used to drive — it leaves the app's accessibility switch alone. An
emulator needs none of that: `adb install` answers there.

APKs are installed only when their sha256 differs from what the phone already holds, so
`--install-only` followed by a suite run rebuilds nothing and installs nothing twice.

The cases are started with `adb shell am instrument`, not with Gradle's connected task: AGP
uninstalls and reinstalls both APKs on every run even when the bytes are identical.

Why a separate script instead of a gate step: the UI cases need a real phone, CI has none,
so wiring them into pre-commit would keep the gate red. They belong to `--level device`.

Real phone is OPPO R17 Pro, model PBDM00, ColorOS V7.1 (Android 10). An emulator runs the cases
that assert on what the app decided; the pixel cases are only meaningful on the phone.

Returns 2 ("environment absent") when there is no usable device, no root to install with, or the
panel will not wake, so the caller can treat that as neither a pass nor a failure.
"""

import hashlib
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import leases
import localenv
import phone
import rootshell
import testresults

ROOT = Path(__file__).resolve().parent.parent      # repository root
ANDROID = ROOT / "android"
RESULTS_OUT = ROOT / "out" / "test-results"
SRC = ANDROID / "app" / "appTest" / "java" / "com" / "jamlee" / "ds4ipad" / "ui"

# What `am instrument` starts; the package halves are the test APK and its runner.
RUNNER = "com.jamlee.ds4ipad.test/androidx.test.runner.AndroidJUnitRunner"

# The classes `--smoke` runs: the funnel a person walks through before anything else is worth
# checking (the app opens, a pick lands in the file, a combo leaves the phone, a theme switches).
# About a minute of cases, so an agent can run it on every turn instead of once a release.
SMOKE = ("InstallSmokeTest", "MapAppliedTest", "MacroTriggerTest", "ThemeActivityTest")


def no_daemon():
    """The Gradle daemon flag, or nothing.

    Measured on this tree, the test task takes 16-20 s with the daemon warm against 37-48 s without,
    and `--install-only` followed by a suite run is one build. `DSIPAD_NO_DAEMON=1` is the way back on
    a machine that cannot spare the daemon; the idle timeout lives in `android/gradle.properties`.
    """
    return ["--no-daemon"] if os.environ.get("DSIPAD_NO_DAEMON") else []

# Which machine the cases run on, written into every record as a label. Filled in by main() once
# the device is known; the fallback only keeps a malformed run from crashing the report.
HOST = "android"

# Class name -> feature label written into every record. A class without an entry here falls back to
# its own name, so the report still names it, just not in human words.
FEATURES = {
    "MainScreenTest": "Home and settings",
    "MapScreenTest": "Key mapping",
    "MapAppliedTest": "Key mapping",
    "VirtualPadTest": "On-screen pad",
    "MacroTriggerTest": "Macro trigger",
    "PadMacroPressTest": "Macro press",
    "ThemeActivityTest": "Theme picker",
    "InstallSmokeTest": "Install and entry",
    "FullscreenTest": "Window and system bars",
    "BackKeyTest": "Window and system bars",
}


# APK file name -> package it installs, used to tell whether the phone already has it.
PACKAGES = {
    "app-debug.apk": "com.jamlee.ds4ipad",
    "app-debug-androidTest.apk": "com.jamlee.ds4ipad.test",
    # the release artefact: `dist/v<version>/DSiPad.apk`, installed by `scripts/install.py`
    "DSiPad.apk": "com.jamlee.ds4ipad",
    "app-release.apk": "com.jamlee.ds4ipad",
}

# Where a pushed APK is installed from. The shell uid can write here; `/sdcard` is denied to
# `pm` by SELinux.
REMOTE_TMP = "/data/local/tmp"


def is_avd(sdk, dev):
    """Whether this transport is an emulator.

    Asked of the device, not of the serial: a lab AVD and one started here both answer `1` to
    `ro.kernel.qemu`, and a USB phone never does. The serial prefix would also be true, but it
    would hide the difference between "the AVD I started" and "an AVD a service owns".
    """
    return (_getprop(sdk, dev, "ro.kernel.qemu") == "1"
            or _getprop(sdk, dev, "ro.build.characteristics").lower() == "emulator")


def local_avd(serial):
    """Whether this serial is an emulator started on this machine.

    `emulator-5556` and the like; the lab AVD arrives as `host:port`, so the prefix is enough to tell
    the two apart without asking the device twice.
    """
    return (serial or "").startswith("emulator-")


def local_avd_refusal(serial):
    """Why this serial may not be driven, or None when it may.

    An emulator started here is never a target. It shares a userdata image with the lab's `Android10`
    and paints a different status bar, so a green on it is a verdict about neither the lab nor the
    phone. There is no override: the rule is in `.env`, and the AVD these levels drive is
    the lab's `Android10`, named through `ANDROID_SERIAL`.
    """
    if local_avd(serial):
        return ("%s 是本机 AVD，不进测试（`.env` 的规则）：AVD 用实验室的 Android10" % serial)
    return None


def local_cfg():
    # Machine values come from `.env` (gitignored) or the environment, never from a repo file.
    return localenv.load()


def sdk_dir():
    for c in (localenv.get("ANDROID_HOME"), os.environ.get("ANDROID_HOME"),
              os.environ.get("ANDROID_SDK_ROOT"),
              str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk")):
        if c and Path(c).exists():
            return Path(c)
    return None


def java_major(home):
    """Read the major version out of `java -version`. Returns 0 when it cannot be read."""
    exe = Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not exe.exists():
        return 0
    try:
        r = subprocess.run([str(exe), "-version"], capture_output=True, text=True, timeout=30)
        txt = (r.stderr or "") + (r.stdout or "")
        m = re.search(r'version "(\d+)(?:\.(\d+))?', txt)
        if not m:
            return 0
        major = int(m.group(1))
        return major if major > 1 else int(m.group(2) or 0)
    except Exception:
        return 0


def java_home():
    """Gradle 9 needs a JVM 17+.

    The ambient JAVA_HOME is often an old JDK kept around for other tooling, so it is only
    accepted when its version actually qualifies. Candidates, in order: `JAVA_HOME_GRADLE` from
    `.env`, the ambient JAVA_HOME, a JDK shipped with Android Studio, then the usual install roots.
    """
    cands = [localenv.get("JAVA_HOME_GRADLE"), os.environ.get("JAVA_HOME"),
             os.environ.get("JDK17"), os.environ.get("JDK21")]
    for base in (os.environ.get("LOCALAPPDATA"), os.environ.get("ProgramFiles"),
                 os.environ.get("ProgramFiles(x86)")):
        if not base:
            continue
        for rel in ("Programs/Android Studio/jbr", "Android/Android Studio/jbr",
                    "Java", "Eclipse Adoptium", "Microsoft"):
            cands.append(str(Path(base) / rel))
    for c in cands:
        if c and java_major(c) >= 17:
            return c
    return None


def gradle():
    """Use the project wrapper: gradle-wrapper.properties pins the version.

    Scanning the local wrapper cache instead would silently pick whatever distribution
    happens to be on this machine, which is how a build starts failing on someone else's.
    """
    w = ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if w.exists():
        return str(w)
    return shutil.which("gradle")



def adb(sdk, *args, timeout=60, stdin=None):
    # Pushing a 1.4 MB APK over wireless adb measured 3 minutes on this phone, so callers
    # that install must pass a generous timeout.
    exe = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    # ANDROID_SERIAL: this suite shares the adb server with the emulator lab, and once an AVD is
    # left connected every bare `adb shell` fails with "more than one device" — which used to show
    # up as "phone model unknown". Pick the target once, then let adb use it everywhere.
    env = dict(os.environ)
    if TARGET.get("serial"):
        env["ANDROID_SERIAL"] = TARGET["serial"]
    return subprocess.run([str(exe)] + list(args), capture_output=True, text=True, timeout=timeout,
                          env=env, input=stdin)


# Serial of the phone under test, filled by pick_target(). Empty means "whatever adb defaults to".
TARGET = {}


def devices(sdk):
    r = adb(sdk, "devices")
    return [ln.split("\t")[0] for ln in (r.stdout or "").splitlines()[1:]
            if ln.strip().endswith("device")]


def _getprop(sdk, dev, key):
    r = subprocess.run([str(sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")),
                        "-s", dev, "shell", "getprop", key],
                       capture_output=True, text=True, timeout=60)
    return (r.stdout or "").strip()


def pick_target(sdk):
    """Choose the machine among however many transports adb has.

    `ANDROID_SERIAL` wins whenever it names an online device. Otherwise exactly one phone is taken:
    an AVD is only ever used when it is named, because this machine keeps one for hand work and the
    lab keeps `Android10` behind EmulatorTray — driving whichever answered first would report on a
    machine nobody chose. Two real phones is an ask for a human, not a guess.
    """
    want = (os.environ.get("ANDROID_SERIAL") or "").strip()
    have = devices(sdk)
    if want and want in have:
        why = local_avd_refusal(want)
        if why:
            return why
        TARGET["serial"] = want
        return ""
    phones = [d for d in have
              if not (_getprop(sdk, d, "ro.product.model").startswith("sdk_")
                      or "emulator" in _getprop(sdk, d, "ro.product.model").lower())]
    if len(phones) == 1:
        TARGET["serial"] = phones[0]
        return ""
    if not phones:
        return ("device environment absent: no phone on adb (%d transport(s); an AVD is only used "
                "when ANDROID_SERIAL names it)" % len(have))
    return ("device environment absent: %d phones on adb (%s); set ANDROID_SERIAL to choose one"
            % (len(phones), ", ".join(phones)))


def model(sdk):
    """`ro.product.model` of the attached phone, or "" when it cannot be read."""
    r = adb(sdk, "shell", "getprop", "ro.product.model")
    return (r.stdout or "").strip()


def serial(sdk):
    """adb serial of the device in use: the LAN address on a wireless link, else USB id."""
    return (adb(sdk, "get-serialno").stdout or "").strip()


def android_release(sdk):
    """Android release of the attached device, e.g. "10 (API 29)", or "" when unreadable.

    Read off the device, not off a config line: the same suite runs against 10, 12, 13, 14 and the
    lab AVDs, and a report that only says "the phone" cannot be compared with the one before it.
    """
    rel = (adb(sdk, "shell", "getprop", "ro.build.version.release").stdout or "").strip()
    api = (adb(sdk, "shell", "getprop", "ro.build.version.sdk").stdout or "").strip()
    if not rel:
        return ""
    return "%s (API %s)" % (rel, api) if api else rel


def host_label(sdk):
    """One line naming the machine a case ran on; used as the host label and the environment row."""
    m, rel, ser = model(sdk), android_release(sdk), serial(sdk)
    return " / ".join(x for x in (m or "android", rel, ser) if x)


def apk_sha(path):
    """sha256 of a local APK, streamed so a large package does not have to fit in memory."""
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def installed_sha(sdk, package):
    """sha256 of the base.apk installed for `package`, or "" when it is not installed.

    Only an answer from the phone counts as "not installed": an answer of the wrong kind would
    make the suite install a package the phone already holds.
    """
    out = ""
    for _ in range(3):
        r = adb(sdk, "shell", "pm", "path", package, timeout=30)
        out = (r.stdout or "") + (r.stderr or "")
        # `Error: package ... not found` is an answer, not a lost reply: the phone looked and the
        # package is not there.
        if "not found" in out or "Unknown package" in out:
            return ""
        if r.returncode == 0 and "error:" not in out.lower():
            break
        # ColorOS exits 1 with no output for an absent package: a valid
        # "not installed" answer, not a dropped transport.
        if not out.strip():
            break
        time.sleep(2)
    else:
        raise RuntimeError("could not ask the phone whether %s is installed: %s"
                           % (package, out.strip() or "no answer"))
    paths = [ln.split(":", 1)[1].strip()
             for ln in out.splitlines() if ln.startswith("package:")]
    if not paths:
        return ""
    base = next((p for p in paths if p.endswith("base.apk")), paths[0])
    r = adb(sdk, "shell", "sha256sum", base)
    fields = (r.stdout or "").split()
    return fields[0] if fields else ""


def awake(sdk):
    """Wake the panel and report whether the phone ended up awake.

    A sleeping screen breaks the suite: activities cannot be started on it, and the cases assert on
    windows that never come up. Keyguard being off is not enough — `mWakefulness=Asleep` with
    `isStatusBarKeyguard=false` is exactly the state that reads as ready and is not.
    """
    def wakefulness():
        r = adb(sdk, "shell", "dumpsys", "power")
        for ln in (r.stdout or "").splitlines():
            if "mWakefulness=" in ln:
                return ln.split("mWakefulness=")[1].split()[0]
        return ""

    if wakefulness() == "Awake":
        return True
    adb(sdk, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
    for _ in range(5):
        time.sleep(0.6)
        if wakefulness() == "Awake":
            return True
    return False


def locked(sdk):
    """True when the keyguard is up.

    A locked phone cannot start activities, so every UI case would fail on the lock screen
    instead of on the code under test. Report it as a skip, not as a red build.
    """
    r = adb(sdk, "shell", "dumpsys", "window")
    txt = r.stdout or ""
    return "isStatusBarKeyguard=true" in txt or "mDreamingLockscreen=true" in txt


def install_apks(sdk, apks, force=False):
    """Install each APK the phone does not already hold; "ok", "noroot" or "failed".

    An emulator takes `adb install` and needs nothing else. This ROM refuses it ("PC install attack
    detected", Failure [-99]) and answers a rooted `pm install` instead, from a copy in
    `/data/local/tmp`: `pm install` pointed at `/sdcard` is denied by SELinux and the shell uid
    cannot write a package at all.

    Bytes already on the phone are left alone unless `force`. "noroot" is an absent environment, not
    a broken build — a phone with no root cannot be installed on from here, and the caller has to
    say that rather than report a red suite.
    """
    phone = not is_avd(sdk, TARGET.get("serial") or serial(sdk))
    for apk in apks:
        pkg = PACKAGES.get(apk.name, "")
        try:
            have = installed_sha(sdk, pkg) if pkg else ""
        except RuntimeError as e:
            print(str(e), file=sys.stderr)
            return "failed"
        if have and not force and have == apk_sha(apk):
            print("  %s unchanged on the phone, skipping install" % pkg)
            continue
        if not phone:
            r = adb(sdk, "install", "-r", "-t", str(apk), timeout=300)
            out = (r.stdout or "") + (r.stderr or "")
            if r.returncode != 0 or "Success" not in out:
                print("install failed: %s\n%s" % (apk.name, out.strip()), file=sys.stderr)
                return "failed"
            print("  installed %s" % apk.name)
            continue
        remote = "%s/%s" % (REMOTE_TMP, apk.name)
        adb(sdk, "push", str(apk), remote, timeout=300)
        got = rootshell.run(serial(sdk), "pm install -r -t %s" % remote, timeout=180)
        if got is None:
            print("This phone has no root, and that is the only caller this ROM lets install:"
                  " `adb install` is refused and `pm install` from the shell uid is refused too."
                  " Nothing was installed.", file=sys.stderr)
            return "noroot"
        if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in got[1] or "signatures do not match" in got[1]:
            # A package signed with another key cannot be replaced in place: a debug APK over a
            # release build answers this. `pm uninstall -k` is not the way out on this ROM: it keeps
            # the data but leaves the old signing record, and the next install is refused with the
            # same words. A plain uninstall clears it and takes the address, the maps and the macros
            # with it, so those three xml files are copied out first and put back after.
            print("%s is signed with a key the installed %s does not have. `pm uninstall -k` keeps"
                  " the data but leaves the old signature behind, and the next install is refused all"
                  " the same. A plain `pm uninstall` clears it and drops the bound address, the maps"
                  " and the macros: copy `%s/shared_prefs` out before it and put it back after."
                  % (apk.name, pkg, pkg), file=sys.stderr)
            return "failed"
        if "Success" not in got[1]:
            print("install failed: %s\n%s" % (apk.name, got[1].strip()), file=sys.stderr)
            return "failed"
        adb(sdk, "shell", "rm", "-f", remote)
        print("  installed %s" % apk.name)
    return "ok"


def doc_of(class_name, method_name):
    """Pull the @Doc("...") text for one case out of its test source.

    The description is long, so it is written as several concatenated string constants and
    may span lines; the pieces are joined back into the final sentence. Returns "" when the
    annotation is missing, which is what the gate reports.
    """
    f = SRC / (class_name + ".java")
    if not f.exists():
        return ""
    text = f.read_text(encoding="utf-8")
    m = re.search(r'\b' + re.escape(method_name) + r'\s*\(', text)
    if not m:
        return ""
    head = text[:m.start()]
    idx = head.rfind("@Doc(")
    if idx < 0:
        return ""

    seg = head[idx + len("@Doc("):]
    # Walk to the matching bracket, skipping string literals (descriptions contain brackets).
    depth, i, in_str = 1, 0, False
    end = len(seg)
    while i < len(seg):
        ch = seg[i]
        if in_str:
            if ch == "\\":
                i += 2
                continue
            if ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
                if depth == 0:
                    end = i
                    break
        i += 1

    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', seg[:end])
    return "".join(parts).replace('\\"', '"').replace("\\n", "\n")


def declared_cases():
    """Every instrumented case, read off the sources: one entry per `@Test` method."""
    cases = []
    for cls in sorted(FEATURES):
        src = SRC / (cls + ".java")
        if not src.exists():
            continue
        text = src.read_text(encoding="utf-8", errors="replace")
        for m in re.finditer(r"@Test\b[\s\S]{0,600}?public void (\w+)\s*\(", text):
            cases.append({"class": cls, "name": m.group(1), "status": "failed",
                          "time": 0, "message": None})
    return cases


def absent(why):
    """The phone went away after the gate promised it: every declared case is a failure.

    Not a skip: a skipped row is a third state the reader has to interpret, and this project now
    answers "did it run" with yes or no. Exit 2 says the environment vanished mid-run; the gate
    turns that into a red step, and the rows say which cases nobody exercised.
    """
    cases = declared_cases()
    for c in cases:
        c["message"] = why
    write_results(cases)
    print(why + " -> every declared case recorded as failed")
    return 2


def write_results(cases):
    """One JSONL record per instrumentation case, in the shared result model."""
    rows = []
    for c in cases:
        cls = c["class"]
        name = c["name"]
        case_id = "ui:%s#%s" % (cls, name)
        status = c.get("status") or "failed"
        if status == "broken":
            status = "failed"
        if status not in ("passed", "failed"):
            status = "failed"
        rows.append(testresults.record(
            case_id, name, status=status,
            duration_ms=int(max(1, c.get("time", 0)) * 1000),
            layer="ui",
            mounts=[cls, FEATURES.get(cls, cls)],
            labels={"sub_suite": [cls], "feature": [FEATURES.get(cls, cls)]},
            error=c.get("message") if status == "failed" else None,
            title=name,
            description=c.get("description") or "instrumented 用例 %s" % name,
            source="device-ui",
        ))
    testresults.write_jsonl(RESULTS_OUT / "device-ui.jsonl", rows)


# INSTRUMENTATION_STATUS_CODE as AndroidJUnitRunner reports it: 1 started, 0 passed,
# -1 error, -2 failure, -3 ignored, -4 assumption failure. Ignored and assumed count as failures:
# the case never ran, and the report has no third state to park it in.
RESULT_STATUS = {"0": "passed", "-1": "broken", "-2": "failed", "-3": "failed", "-4": "failed"}

ANIMATIONS = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")


def app_prefs(sdk, pkg):
    """The app's own settings file, as text, or "" when it cannot be read."""
    out = phone.read(serial(sdk), "shared_prefs/ds4ipad.xml", pkg=pkg)
    return out if out.lstrip().startswith("<?xml") else ""


def prefs_restore(sdk, pkg, text):
    """Put the app's settings back after the cases.

    `PadMacroPressTest` points `Cfg.ip` at 127.0.0.1 to listen on a local socket and restores it in
    `@After`. A run that is killed — a mutant, Ctrl-C, the ROM's UiAutomation crash — never reaches
    `@After`, and the phone keeps talking to itself: the next cross-machine scenario fails as "the
    phone never got the theme" with a healthy card on screen. This is the only place that sees
    every ending, so the snapshot lives here rather than in the case.
    """
    if not text:
        return
    if not phone.write(serial(sdk), "shared_prefs/ds4ipad.xml", text, pkg=pkg):
        print("could not put the prefs back; a run killed in the middle may have left"
              " 127.0.0.1 in place", file=sys.stderr)


def animation_scales_off(sdk):
    """Set the three animation scales to 0 and return the values they had.

    AGP disables animations for its own connected run; started from `am instrument` the scales
    are still whatever the owner left them at, and an animated screen turns "wait until it
    settles" into a coin flip. They are put back afterwards: they are the owner's phone
    setting, not ours.
    """
    saved = {}
    for key in ANIMATIONS:
        value = (adb(sdk, "shell", "settings", "get", "global", key).stdout or "").strip()
        saved[key] = value
        adb(sdk, "shell", "settings", "put", "global", key, "0")
    return saved


def animation_scales_restore(sdk, saved):
    for key, value in saved.items():
        if value and value != "null":
            adb(sdk, "shell", "settings", "put", "global", key, value)


def parse_instrument(out):
    """Turn the `am instrument -r` stream into one case per test method.

    Gradle used to produce JUnit XML here, but the only thing its connected task added was an
    install per run, so the runner is started directly and its status stream is read instead.
    Status blocks are "key=value" lines, a value may continue on the lines below it (stack
    traces do), and a block ends at its status code.
    """
    cases = []
    block = {}
    key = None
    last = {"class": "", "test": ""}
    started = {}
    for raw in out.splitlines():
        line = raw.rstrip()
        if line.startswith("INSTRUMENTATION_STATUS: "):
            body = line[len("INSTRUMENTATION_STATUS: "):]
            if "=" in body:
                key, _, value = body.partition("=")
                block[key] = value
            else:
                key = body
                block[key] = ""
            if key in last:
                last[key] = block[key]
            continue
        if line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            code = line.split(":", 1)[1].strip()
            cls = block.get("class") or last["class"]
            name = block.get("test") or last["test"]
            if code == "1":
                started[(cls, name)] = time.time()
            elif cls and name:
                short = cls.split(".")[-1]
                cases.append({
                    "class": short,
                    "name": name,
                    "status": RESULT_STATUS.get(code, "broken"),
                    "message": (block.get("stack") or "").strip()[:500],
                    "time": max(0.1, time.time() - started.pop((cls, name), time.time())),
                    "device": HOST,
                    "description": doc_of(short, name),
                })
            block, key = {}, None
            continue
        if key:
            block[key] = (block.get(key, "") + "\n" + line).strip("\n")
    return cases


def _wait_gone(sdk, pkg, cap):
    """Poll `pidof` until the package has no process; True when it is gone within `cap` seconds.

    The point is the check, not the wait: a kill that is refused prints nothing a caller can see,
    so "the app was restarted" has to be read back from the device.
    """
    end = time.time() + cap
    while time.time() < end:
        r = adb(sdk, "shell", "pidof", pkg)
        if r.returncode != 0 or not (r.stdout or "").strip():
            return True
        time.sleep(0.3)
    return False


def run_instrumented(sdk, cls_fq):
    """Run the cases with `am instrument`; return (log text, cases).

    Not `connectedDebugAndroidTest`: its install step uninstalls and reinstalls both APKs on
    every run even when the bytes are identical, so a run through Gradle ends with both packages
    gone and every later BDD scenario skipping for "app cannot be brought to the front".
    """
    # Leave first, then kill. `am kill` is the gentler shell command, but this ROM refuses it (the
    # shell uid has no KILL_BACKGROUND_PROCESSES) and prints the refusal as ordinary output, so
    # force-stop is the only kill available. It takes the app's accessibility service with it, and
    # `restore_accessibility` below puts it back — writing it is also what starts the app again,
    # which is wanted here: the instrumentation is about to drive it.
    adb(sdk, "shell", "input", "keyevent", "3")
    time.sleep(0.6)
    pkg = PACKAGES["app-debug.apk"]
    adb(sdk, "shell", "am", "force-stop", pkg)
    _wait_gone(sdk, pkg, 5.0)
    restore_accessibility(sdk)
    # force-stop returns before the kill has actually landed on this ROM. Starting the
    # instrumentation straight away lets the pending kill hit the freshly started process,
    # and `am instrument` reports that as "Process crashed" halfway through the suite —
    # random test, always green when run alone. Give the kill a moment to finish.
    time.sleep(1.5)
    saved = animation_scales_off(sdk)
    pkg = PACKAGES["app-debug.apk"]
    prefs = app_prefs(sdk, pkg)
    cmd = ["shell", "am", "instrument", "-w", "-r"]
    if cls_fq:
        cmd += ["-e", "class", cls_fq]
    cmd += [RUNNER]
    try:
        r = adb(sdk, *cmd, timeout=3600)
        out = (r.stdout or "") + (r.stderr or "")
    finally:
        animation_scales_restore(sdk, saved)
        prefs_restore(sdk, pkg, prefs)
    (ROOT / "out" / "ui-instrument.log").write_text(out, encoding="utf-8")
    return out, parse_instrument(out)


def accessibility_on(sdk):
    """Whether the app's accessibility service is in the system's enabled list right now."""
    return phone.accessibility_on(serial(sdk))


def restore_accessibility(sdk):
    """Put that entry back after a kill took it away; True when it is on afterwards.

    `am force-stop` marks the package stopped, and the system answers that by dropping the service
    from the enabled list — every case that presses a pad through the service then measures nothing
    while the card still reads online. Root on the phone, or an AVD's shell, is what puts it back;
    writing it is also what makes the system bind the service and start the app again, so this runs
    before the cases and never where the app is meant to stay dead.
    """
    return phone.enable_accessibility(serial(sdk))


def install(sdk, g, env, force):
    """Build both APKs and put them on the phone; an exit code, 0 when they are there.

    Separate from `main` because the gate's device level installs once at the front and then runs
    three suites against that one build: `--install-only` is how it asks for exactly this half.
    """
    print("Building app and test APKs ...")
    r = subprocess.run([g] + no_daemon() + ["-q", "assembleDebug", "assembleDebugAndroidTest"],
                       cwd=str(ANDROID), env=env, capture_output=True, text=True, timeout=1800)
    if r.returncode != 0:
        print("\n".join(((r.stdout or "") + (r.stderr or "")).strip().splitlines()[-20:]))
        return 1

    print("Installing APKs ...")
    app_apk = ANDROID / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    test_apk = ANDROID / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "app-debug-androidTest.apk"
    for apk in (app_apk, test_apk):
        if not apk.exists():
            print("Missing %s (run gradlew assembleDebug assembleDebugAndroidTest)" % apk,
                  file=sys.stderr)
            return 1
    rc = install_apks(sdk, (app_apk, test_apk), force=force)
    if rc == "noroot":
        return 2
    if rc != "ok":
        return 1

    # Installing can take the accessibility service out of the enabled list; putting it back is
    # what lets the instrumented cases press a pad, and what the next suite in the same run needs.
    if restore_accessibility(sdk):
        print("Accessibility service: on")
    else:
        print("Accessibility service: OFF, and this phone has no root to put it back — flip it by"
              " hand (设置 -> 无障碍 -> 已下载的服务 -> DSiPad), or the pad cases assert nothing",
              file=sys.stderr)
    return 0


def main(argv):
    global HOST
    sdk = sdk_dir()
    if not sdk:
        return absent("Android SDK not found (set ANDROID_HOME in `.env`)")
    if not devices(sdk):
        return absent("No device: nothing attached over adb")
    why = pick_target(sdk)
    if why:
        return absent(why)
    if not awake(sdk):
        return absent("Panel stays off: wake the phone and rerun")
    if locked(sdk):
        return absent("Device is locked: UI cases need the phone on an unlocked home screen")

    g = gradle()
    jh = java_home()
    if not g or not jh:
        return absent("Gradle or a JDK 17+ is missing, so the UI suite cannot be built")

    global HOST
    HOST = host_label(sdk)

    env = dict(os.environ)
    env["JAVA_HOME"] = jh
    env["ANDROID_HOME"] = str(sdk)
    env["ANDROID_SDK_ROOT"] = str(sdk)

    install_rc = install(sdk, g, env, force=any(a == "--force-install" for a in argv))
    if install_rc == 2:
        return absent("This phone has no root: `pm install` as root is the only install this ROM"
                      " allows")
    if install_rc:
        return 1
    if any(a == "--install-only" for a in argv):
        return 0

    cls = ""
    for a in argv:
        if a.startswith("--filter"):
            cls = a.split("=", 1)[1] if "=" in a else ""
    if any(a == "--smoke" for a in argv):
        cls = ",".join(SMOKE)
    # The runner needs the fully qualified name, and takes a comma-separated list as one filter.
    # A bare class passes through unchanged only when the caller already wrote it out.
    fq = ",".join(c if "." in c else "com.jamlee.ds4ipad.ui." + c
                  for c in (cls.split(",") if cls else []) if c.strip())

    print("Running device UI cases%s (adb shell am instrument) ..."
          % (" (only %s)" % cls if cls else ""))
    t0 = time.time()
    out, cases = run_instrumented(sdk, fq)
    # This ROM's UiAutomation bootstrap fails now and then: the runner dies in onStart with
    # "UiAutomation not connected" and `am instrument` reports "Process crashed" after a random
    # number of cases. Nothing in the app or the cases is involved — the same suite goes green
    # on the very next run. Retry once, say so, and if it dies again the suite is red.
    if "Process crashed" in out:
        print("The app process died partway through (UiAutomation bootstrap on this ROM does"
              " that occasionally); running the same suite once more.", file=sys.stderr)
        out, cases = run_instrumented(sdk, fq)
    print("\n".join(out.strip().splitlines()[-25:]))

    # A crash ends the run early: the cases that reported before it are green, the rest never
    # ran, and the summary line alone would call that a pass. Report it as a red suite, with
    # the reason, so a half-run can never be mistaken for a full one.
    if "Process crashed" in out:
        print("The run died partway (the app process crashed), so the %d cases above are only"
              " the ones that reported; the rest never ran." % len(cases), file=sys.stderr)
        return 1

    if not cases:
        if "INSTRUMENTATION_FAILED" in out:
            print("The runner did not start: %s"
                  % (out.strip().splitlines() or ["no output"])[-1], file=sys.stderr)
        elif "INSTRUMENTATION_RESULT" in out:
            print("The runner reported a crash instead of cases", file=sys.stderr)
        else:
            print("The instrumentation produced no cases", file=sys.stderr)
        return 1

    write_results(cases)

    ok = sum(1 for c in cases if c["status"] == "passed")
    bad = [c for c in cases if c["status"] in ("failed", "broken")]
    print("\nDevice UI cases: %d total, %d passed, %d failed, %.1fs"
          % (len(cases), ok, len(bad), time.time() - t0))
    for c in bad:
        first = (c["message"] or "").splitlines()
        print("  x %s . %s  %s" % (c["class"], c["name"], first[0][:120] if first else ""))
    return 0 if not bad else 1

if __name__ == "__main__":
    try:
        with leases.hold(["phone"], "device_ui.py"):
            sys.exit(main(sys.argv[1:]))
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        sys.exit(3)
