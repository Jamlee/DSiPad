#!/usr/bin/env python3
"""Device UI suite: install what changed, run the androidTest cases with `am instrument`,
and write the same `test-results/v1` records the other suites write.

Real phone only — OPPO R17 Pro, model PBDM00, ColorOS V7.1 (Android 10). Emulators use
`gradlew :app:connectedDebugAndroidTest` instead.

    python test\\device_ui.py                 # every UI case
    python test\\device_ui.py --filter=MainScreenTest
    python test\\device_ui.py --force-install  # reinstall even when the bytes match

APKs are installed only when their sha256 differs from what the phone already holds. A first
install goes through the phone's own file manager, always, and that includes
`app-debug-androidTest.apk`: `adb install` is refused by the ROM ("PC install attack detected",
Failure [-99]), `pm install` from `/sdcard` is denied by SELinux, and `pm install` from
`/data/local/tmp` is not the route this project uses. An upgrade over adb is allowed, so it
needs no tap; only the first install does, and it asks once per package. Both APKs share that
one path — `install_via_filemanager` is the only implementation, so a new package or a new
runner must call it rather than grow a second copy in a scratch script.

The cases are started with `adb shell am instrument`, not with Gradle's connected task: AGP
uninstalls and reinstalls both APKs on every run even when the bytes are identical, which is a
fresh installer session per run and, on ColorOS, a guard page to tap through every time. That
also means a `connectedDebugAndroidTest` run on this phone ends with both packages gone, so
every later BDD scenario skips for "app cannot be brought to the front". The package manager is
only touched when the APK really changed.

This script refuses every other model and ColorOS build: the install path is driven by that
ROM's own screens (its labels, its component names, its button geometry), so anything else
exits 2 with a message rather than hanging on screens it does not know. docs/build.md says how
to run the cases by hand on another phone.

Why a separate script instead of a gate step: the UI cases need a real phone, CI has none,
so wiring them into pre-commit would keep the gate red. They belong to `--level device`.

Returns 2 ("environment absent") when there is no usable device, so the caller can treat
that as neither a pass nor a failure.
"""

import hashlib
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import testresults

ROOT = Path(__file__).resolve().parent.parent      # repository root
ANDROID = ROOT / "android"
RESULTS_OUT = ROOT / "out" / "test-results"
SRC = ANDROID / "app" / "appTest" / "java" / "com" / "jamlee" / "ds4ipad" / "ui"

# What `am instrument` starts; the package halves are the test APK and its runner.
RUNNER = "com.jamlee.ds4ipad.test/androidx.test.runner.AndroidJUnitRunner"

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
    phone. There is no override: the rule is in `AGENTS.local.md`, and the AVD these levels drive is
    the lab's `Android10`, named through `ANDROID_SERIAL`.
    """
    if local_avd(serial):
        return ("%s 是本机 AVD，不进测试（AGENTS.local.md）：AVD 用实验室的 Android10" % serial)
    return None


def local_cfg():
    # Machine values come from AGENTS.local.md (gitignored), never from a repo file.
    import localenv
    return localenv.load()


def sdk_dir():
    cfg = local_cfg()
    for c in (cfg.get("sdk"), os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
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
    accepted when its version actually qualifies. Candidates, in order: the AGENTS.local.md
    java_home_gradle key, the ambient JAVA_HOME, a JDK shipped with Android Studio, then the
    usual install roots.
    """
    cfg = local_cfg()
    cands = [cfg.get("java_home_gradle"), os.environ.get("JAVA_HOME"),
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


# The only build the install automation knows: its labels, its component names and its button
# geometry are all this ROM's. Anything else is an absent environment, not a defect.
SUPPORTED_MODELS = ("PBDM00",)
SUPPORTED_ROM = "V7.1"


def model(sdk):
    """`ro.product.model` of the attached phone, or "" when it cannot be read."""
    r = adb(sdk, "shell", "getprop", "ro.product.model")
    return (r.stdout or "").strip()


def rom(sdk):
    """`ro.build.version.opporom` of the attached phone, or "" when it cannot be read."""
    r = adb(sdk, "shell", "getprop", "ro.build.version.opporom")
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


def unsupported(sdk):
    """Message to print when the machine cannot run this suite, else ""."""
    m = model(sdk)
    if m.startswith("sdk_") or m.startswith("Android SDK built") or "emulator" in m.lower():
        # An AVD runs the cases that assert on what the app decided — the mapping table it read
        # back, the packet it put on a loopback socket — and the pixel cases only when its locale
        # and insets happen to match the phone's. `main()` installs with adb there, so no ROM
        # screen is involved; the report says which machine a row came from.
        return ""
    if m not in SUPPORTED_MODELS:
        return ("phone model %s is not one this suite is verified on (%s): the install automation "
                "taps that ROM's own screens. Install the APKs by hand and run the instrumentation "
                "directly (docs/build.md)" % (m or "unknown", ", ".join(SUPPORTED_MODELS)))
    v = rom(sdk)
    if v != SUPPORTED_ROM:
        # Same model can run another ColorOS build; the install pages are not the same pages.
        return ("phone runs ColorOS %s, not %s: the install automation is driven by %s screens. "
                "Install the APKs by hand and run the instrumentation directly (docs/build.md)"
                % (v or "unknown", SUPPORTED_ROM, SUPPORTED_ROM))
    return ""


def apk_sha(path):
    """sha256 of a local APK, streamed so a large package does not have to fit in memory."""
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def installed_sha(sdk, package):
    """sha256 of the base.apk installed for `package`, or "" when it is not installed.

    Only an answer from the phone counts as "not installed". A wireless link that drops between
    the question and the reply looks identical on stdout, and reading it as absent sends an
    already-installed app down the first-install path — the file manager's 安装包 tab, which for
    an app that is in fact there has nothing to install.
    """
    out = ""
    for _ in range(3):
        r = adb(sdk, "shell", "pm", "path", package, timeout=30)
        out = (r.stdout or "") + (r.stderr or "")
        # `Error: package ... not found` is an answer, not a lost reply: the phone looked and the
        # package is not there. Read as "no answer" it sent every first install down the blocked
        # path and the file manager — the only route this ROM allows — was never tried.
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

    A sleeping screen breaks this suite twice over: activities cannot be started, and the
    ROM's install-guard page cannot be tapped, so the install waits until it times out
    instead of failing fast. Keyguard being off is not enough — `mWakefulness=Asleep` with
    `isStatusBarKeyguard=false` is exactly the state that hangs.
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


def screen_text(sdk):
    """Visible text of the current screen, via a uiautomator dump.

    screencap is useless here: the ROM's install dialogs carry FLAG_SECURE, so the PNG comes
    back as 0 bytes, while the accessibility tree still shows the labels.
    """
    dump = "/data/local/tmp/ds4ipad-ui.xml"
    adb(sdk, "shell", "uiautomator", "dump", dump)
    return (adb(sdk, "shell", "cat", dump).stdout or "")


def install_blocker(sdk):
    """Name of the ROM screen that is stopping the install, or "" when there is none.

    ColorOS has two different gates and they need different handling: the "install guard"
    page, which is just a tap-through, and the owner-identity prompt, which needs the lock
    screen password and therefore cannot be scripted at all. Treating both as "wait and
    retry" is what turns a five-second install into a five-minute hang.
    """
    txt = screen_text(sdk)
    if "需要您验证身份" in txt or "verify your identity" in txt.lower():
        return "identity"
    if "安装" in txt and ("InstallGuide" in txt or "继续安装" in txt):
        return "guard"
    return ""


def node_bounds(sdk, needle):
    """Bounds of the accessibility node whose text matches `needle`, else None.

    An exact match wins over a substring match. "完成" also matches the "安装完成" title, and
    tapping the title leaves the install page open waiting for a human, which is exactly the
    tap this suite exists to avoid.
    """
    txt = screen_text(sdk)
    exact = None
    loose = None
    for m in re.finditer(r'<node[^>]*text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', txt):
        box = tuple(int(m.group(i)) for i in range(2, 6))
        if m.group(1) == needle and exact is None:
            exact = box
        elif needle in m.group(1) and loose is None:
            loose = box
    return exact or loose


def dismiss_install_guard(sdk):
    """Tap the confirm link on OPPO's "install guard" page, if that page is up.

    The confirm label ("继续安装", the literal UI text for "continue installing") is a
    ClickableSpan inside a TextView, so the node bounds describe the whole paragraph
    ([96,654][984,749] on this ROM) and tapping the middle hits nothing; only the tail of the
    text, on the second line, reacts. Blind tapping is not an option either: a stray tap can
    land on "cancel" and leave the package manager session half-committed, which then answers
    every later install with Failure [-99]. So: find the node, tap its tail, re-check.
    """
    awake(sdk)
    for _ in range(3):
        b = node_bounds(sdk, "继续安装")
        if not b:
            return False
        x1, y1, x2, y2 = b
        adb(sdk, "shell", "input", "tap", str(x2 - 34), str(y2 - 24))
        time.sleep(1.2)
        if install_blocker(sdk) != "guard":
            return True
    return False


def wait_node(sdk, needle, timeout=10):
    """Bounds of a node once it shows up, or None after `timeout` seconds.

    A page that was just opened dumps the previous screen until it renders, so one dump is not
    a reliable "is it there" test and the tap that follows it lands on the old layout.
    """
    end = time.time() + timeout
    while time.time() < end:
        b = node_bounds(sdk, needle)
        if b:
            return b
        time.sleep(1.0)
    return None


def tap_node(sdk, needle, timeout=10):
    """Tap the node whose text matches `needle`; falls back to the node's tail.

    The tail fallback exists because some OPPO labels are ClickableSpans inside a paragraph,
    where only the end of the line reacts to a tap.
    """
    b = wait_node(sdk, needle, timeout)
    if not b:
        return False
    x1, y1, x2, y2 = b
    adb(sdk, "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1.2)
    if node_bounds(sdk, needle):
        adb(sdk, "shell", "input", "tap", str(x2 - 40), str(y2 - 24))
        time.sleep(1.2)
    return True


def screen_size(sdk):
    """Screen size in pixels, from `wm size` (Physical size: 1080x2400)."""
    r = adb(sdk, "shell", "wm", "size")
    m = re.search(r"(\d+)x(\d+)", r.stdout or "")
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)


def tap_bottom_button(sdk):
    """Tap the wide action button OPPO draws without an accessibility label.

    The installer's confirm button ("安装", literal UI text) is drawn: it is visible in a
    screenshot and absent from the accessibility dump, so no text tap can reach it and a dump
    alone makes the page look empty. It is a full-width bar near the bottom.

    93 % of the reported height, not 88 %: `wm size` reports 1080x2400 while the rendered
    surface is 1080x2340 (the navigation bar is outside it), and the button's centre sits at
    y 2236 of 2400. Tapping the old 88.5 % landed 19 px above the bar, on white space, and the
    install silently did nothing — the page never changed, so it looked like a missing prompt
    rather than a missed tap. The fallback keeps the older ratio for a build that draws higher.
    """
    for ratio in (0.930, 0.885):
        before = screen_text(sdk)
        w, h = screen_size(sdk)
        adb(sdk, "shell", "input", "tap", str(w // 2), str(int(h * ratio)))
        time.sleep(2.0)
        if screen_text(sdk) != before:
            return True
    return False


def install_via_filemanager(sdk, apk, package):
    """Install an APK through the phone's own file manager, the only path ColorOS allows.

    Every computer-initiated install is refused here ("PC install attack detected" in
    logcat, Failure [-99] on the wire) and the one prompt that does show up wants the
    lock-screen password. The file manager holds REQUEST_INSTALL_PACKAGES and installs as
    itself, so neither gate applies; it asks once per source, and "以后都允许" answers it for
    good. Verified on PBDM00 / ColorOS V7.1.

    Returns True when the package is installed afterwards.
    """
    remote = "/sdcard/Download/" + apk.name
    adb(sdk, "push", str(apk), remote, timeout=180)
    # The 安装包 tab is not a directory listing: the file manager keeps its own index and a
    # pushed APK stays invisible to it — the page reads 无文件 on both sub-tabs — until the
    # process is restarted and rebuilds that index from disk. The MEDIA_SCANNER broadcast is
    # still sent first because a media-rescan is enough on some builds, but on this ROM it is
    # not, so the restart below is what actually makes the file appear.
    adb(sdk, "shell", "am", "broadcast", "-a",
        "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + remote)
    time.sleep(1.5)
    awake(sdk)
    adb(sdk, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
    # A leftover identity prompt from an earlier adb attempt sits on top and would eat the taps
    # below; it is the one dialog that wants the lock-screen password, so cancel it.
    if "需要您验证身份" in screen_text(sdk):
        tap_node(sdk, "取消")
        time.sleep(1.0)
    adb(sdk, "shell", "am", "force-stop", "com.coloros.filemanager")
    time.sleep(1.0)
    adb(sdk, "shell", "am", "start", "-n", "com.coloros.filemanager/.Main", timeout=60)
    time.sleep(3.0)
    # From the home page the category page is one tap away; a re-opened manager may also land
    # straight on 安装包, so both are tried and the second one is allowed to fail.
    tap_node(sdk, "全部文件")
    time.sleep(1.5)
    if not tap_node(sdk, "安装包"):
        return False
    time.sleep(2)
    # The 安装包 tab opens on 「已安装」, and a freshly pushed APK is only listed under
    # 「未安装」. Without this tap the page reads 无文件, `tap_node(apk.name)` answers False and
    # the install looks like a missing prompt. Same for the test APK: it is never installed
    # yet, so it is always in that tab.
    if not node_bounds(sdk, apk.name):
        tap_node(sdk, "未安装")
        time.sleep(1.5)
    if not tap_node(sdk, apk.name):
        return False
    time.sleep(2.5)

    # Walk the prompts: unknown-source consent, the "no launcher icon" risk page that test
    # APKs always hit, then the confirm page and its completion page.
    prompts = ("以后都允许", "无视风险安装", "继续安装", "仍然安装")
    deadline = time.time() + 90
    while time.time() < deadline:
        txt = screen_text(sdk)
        if "安装完成" in txt or "已安装" in txt or "应用已安装" in txt:
            # "完成" is a button here while "安装完成" is the title; node_bounds' exact match
            # picks the button, a substring match would tap the title and leave the page up.
            tap_node(sdk, "完成")
            break
        moved = False
        for p in prompts:
            if p in txt and tap_node(sdk, p):
                moved = True
                break
        if moved:
            continue
        if "来自“文件管理”" in txt:
            # The confirm button on this page is drawn, not declared: it shows in a screenshot
            # and is missing from the accessibility dump, so no text tap can reach it.
            tap_bottom_button(sdk)
            continue
        time.sleep(1.5)
    # Ground truth is the package, not the page: the completion screen is cosmetic and leaving
    # it never needs a human, which is the whole point of this path.
    end = time.time() + 30
    while time.time() < end and not installed_sha(sdk, package):
        time.sleep(1.0)
    adb(sdk, "shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(1.0)
    awake(sdk)
    return bool(installed_sha(sdk, package))


def install_apks(sdk, apks, force=False):
    """Install the app and test APKs ourselves instead of letting UTP hang on them.

    Both APKs take the same route, and the test APK is not an exception: it is pushed and
    installed by the file manager exactly like `app-debug.apk`. Anything that installs over
    adb — `adb install`, `pm install`, or Gradle's `connectedDebugAndroidTest` — is refused
    or blocked by this ROM, so a test package that a Gradle task installs is a package that
    never lands.

    Three cases, and the difference between them is what the ROM allows:
    - bytes already match the phone: nothing to do, so nothing is touched;
    - package absent: go straight to the file manager. The adb path cannot succeed here — it
      ends in the owner-identity dialog, which wants the lock-screen password and stays on the
      screen until a human answers it;
    - package present: adb install is an upgrade, which ColorOS does allow, so try it first and
      fall back to the file manager if the ROM still refuses. The test APK reaches this case
      after its first install, and an upgrade keeps the instrumentation target in place.

    Returns "ok", "blocked" (the owner has to approve on the phone) or "failed". A blocked
    install is an absent environment, not a broken build, so the caller must not report it
    as a red suite.
    """
    for apk in apks:
        pkg = PACKAGES.get(apk.name, "")
        # Whether the package is there is asked every time: --force-install overrides only the
        # byte comparison, never this. Skipping the question sent a forced reinstall of an
        # installed package down the file-manager path, which is the first-install path.
        try:
            have = installed_sha(sdk, pkg) if pkg else ""
        except RuntimeError as e:
            print(str(e), file=sys.stderr)
            return "blocked"
        if have and not force and have == apk_sha(apk):
            print("  %s unchanged on the phone, skipping install" % pkg)
            continue
        if pkg and not have:
            print("  %s is not on the phone, installing through the file manager" % pkg)
            if install_via_filemanager(sdk, apk, pkg):
                print("  installed %s from the file manager" % apk.name)
                continue
            print("The file manager install did not land; install %s by hand from the"
                  " phone's 安装包 tab." % apk.name, file=sys.stderr)
            return "blocked"
        for attempt in (1, 2):
            # A clean --no-streaming install measured 2-5 s; anything past a minute is the
            # ROM holding the request behind a dialog, so stop waiting and look at the screen.
            try:
                r = adb(sdk, "install", "-r", "-t", "--no-streaming", str(apk), timeout=90)
                out = (r.stdout or "") + (r.stderr or "")
            except subprocess.TimeoutExpired:
                out = "timed out after 90 s"
            if "Success" in out:
                print("  installed %s" % apk.name)
                break
            blocker = install_blocker(sdk)
            if attempt == 1 and blocker == "guard" and dismiss_install_guard(sdk):
                print("  cleared the install guard, retrying %s" % apk.name)
                continue
            if blocker == "identity" or "-99" in out or "PC install attack" in out:
                # ColorOS anti-fraud refuses any computer-initiated install; the reason only
                # shows up in logcat, never in the adb output.
                print("  adb install refused by the ROM, installing %s through the file"
                      " manager" % apk.name)
                if pkg and install_via_filemanager(sdk, apk, pkg):
                    print("  installed %s from the file manager" % apk.name)
                    break
                print("The ROM refuses computer-initiated installs (logcat:"
                      " \"PC install attack detected\") and the file manager path failed;"
                      " install %s by hand from the phone's 安装包 tab." % apk.name,
                      file=sys.stderr)
                return "blocked"
            print("install failed: %s\n%s" % (apk.name, out), file=sys.stderr)
            return "failed"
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
    r = adb(sdk, "shell", "run-as", pkg, "cat", "shared_prefs/ds4ipad.xml")
    out = (r.stdout or "") if r.returncode == 0 else ""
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
    local = ROOT / "out" / "prefs-backup.xml"
    local.parent.mkdir(parents=True, exist_ok=True)
    local.write_text(text, encoding="utf-8")
    remote = "/data/local/tmp/dsipad-prefs.xml"
    adb(sdk, "push", str(local), remote)
    adb(sdk, "shell", "run-as", pkg, "cp", remote, "shared_prefs/ds4ipad.xml")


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
    every run even when the bytes are identical. On this ROM each install is a fresh installer
    session, and a fresh session is exactly the guard page the install automation exists to
    survive. The package manager is now entered only when an APK really changed.
    """
    # Leave first, then kill: `am force-stop` marks the package as stopped and the system clears
    # this app's accessibility service, so the pad reads "online" while every button does nothing
    # until a person flips that switch again. `am kill` is the gentler one, but this ROM refuses it
    # (the shell uid has no KILL_BACKGROUND_PROCESSES) and prints the refusal as ordinary output —
    # so the kill is checked, and force-stop is the fallback rather than the first move.
    adb(sdk, "shell", "input", "keyevent", "3")
    time.sleep(0.6)
    pkg = PACKAGES["app-debug.apk"]
    adb(sdk, "shell", "am", "kill", pkg)
    if not _wait_gone(sdk, pkg, 3.0):
        adb(sdk, "shell", "am", "force-stop", pkg)
        _wait_gone(sdk, pkg, 5.0)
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


def main(argv):
    global HOST
    sdk = sdk_dir()
    if not sdk:
        return absent("Android SDK not found (set sdk in AGENTS.local.md)")
    if not devices(sdk):
        return absent("No device: nothing attached over adb")
    why = pick_target(sdk)
    if why:
        return absent(why)
    why = unsupported(sdk)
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

    # Install only what changed: upgrading a package over adb is allowed, its first install is
    # not, so install_apks picks the path. Nothing is touched when the bytes already match.
    print("Building app and test APKs ...")
    r = subprocess.run([g, "--no-daemon", "-q", "assembleDebug", "assembleDebugAndroidTest"],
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
    if is_avd(sdk, TARGET["serial"]):
        # An AVD's package manager is not behind the ROM gate, so the file-manager path would be
        # a slower way to do what `adb install` does in two seconds.
        for apk in (app_apk, test_apk):
            r = adb(sdk, "install", "-r", "-t", str(apk), timeout=300)
            if r.returncode != 0:
                print("Install failed for %s: %s" % (apk.name, (r.stdout or "") + (r.stderr or "")),
                      file=sys.stderr)
                return 1
    else:
        blocked = install_apks(sdk, (app_apk, test_apk),
                               force=any(a == "--force-install" for a in argv))
        if blocked == "blocked":
            return absent("Install blocked on the phone side; docs/build.md lists the two ColorOS"
                          " gates")
        if blocked == "failed":
            return 1

    cls = ""
    for a in argv:
        if a.startswith("--filter"):
            cls = a.split("=", 1)[1] if "=" in a else ""
    # The runner needs the fully qualified name; a bare class passes through unchanged only
    # when the caller already wrote it out.
    fq = (cls if "." in cls else "com.jamlee.ds4ipad.ui." + cls) if cls else ""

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
    sys.exit(main(sys.argv[1:]))
