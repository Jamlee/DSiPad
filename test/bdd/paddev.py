# Device plumbing for the BDD suite: real iPad over SSH, real phone over adb.
#
# Addresses, passwords and host keys come from `.env` through localenv, so nothing
# secret lives in the repository. Every helper raises pytest.skip with a named reason when a
# device is absent: an absent environment is a skip, never a pass.

import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
TEST = HERE.parent
ROOT = TEST.parent
sys.path.insert(0, str(TEST))

import rootshell  # noqa: E402  (test/rootshell.py: where the root binary is, or that there is none)
import localenv  # noqa: E402
import phone  # noqa: E402  (test/phone.py: the app's files and the accessibility switch)

IPAD = {
    "ip": localenv.get("IPAD_IP"),
    "hostkey": localenv.get("IPAD_HOSTKEY"),
    "password": localenv.get("IPAD_PASSWORD"),
}
PLINK = localenv.get("PLINK", r"C:\Program Files\PuTTY\plink.exe")
if localenv.get("ADB"):
    ADB = localenv.get("ADB")
elif os.name == "nt":
    ADB = str(Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe")
else:
    ADB = shutil.which("adb") or "adb"

THEME_SRC = ROOT / "ios" / "DsiPad" / "DsiPad.m"


def need_ipad():
    """Skip unless the iPad answers on 22. A sleeping iPad answers nothing, so probe once."""
    if not IPAD.get("ip"):
        pytest.skip("`.env` 里没有 IPAD_IP（地址和口令不进仓库）")
    if not Path(PLINK).exists():
        pytest.skip("找不到 plink：%s" % PLINK)
    s = socket.socket()
    s.settimeout(3)
    try:
        s.connect((IPAD["ip"], 22))
    except OSError as e:
        pytest.skip("iPad %s 连不上：%s（息屏断 Wi-Fi 时就是这样）" % (IPAD["ip"], e))
    finally:
        s.close()


def ssh(cmd, timeout=60):
    """Run one remote command and return stdout with plink's auth chatter filtered out.

    Sixty seconds, not thirty: on this iPad (2014 model, jailbroken, DSiPad running) a bare
    `true` costs 21–31 s end to end, and almost all of it is plink's keyboard-interactive
    round trip — the shell itself starts in 40 ms. A 30 s default sat right on that margin and
    turned ordinary scenarios red at random. Still bounded: an iPad that drops off Wi-Fi fails
    with a named reason instead of hanging the run. Callers that need longer pass their own.
    """
    if not IPAD.get("ip") or not IPAD.get("hostkey"):
        pytest.fail("`.env` 里没有 IPAD_IP / IPAD_HOSTKEY：这台机器连不到 iPad"
                    "（不是产品缺陷，也不是本机该跑的用例）")
    r = subprocess.run([PLINK, "-ssh", "-hostkey", IPAD["hostkey"], "-pw", IPAD.get("password", ""),
                        "-batch", "root@" + IPAD["ip"], cmd],
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       timeout=timeout)
    return "\n".join(l for l in (r.stdout or "").splitlines()
                     if not re.search("authentication|prompts", l, re.I))


_docs_cache = {}


def ipad_docs():
    """Locate the app's Documents directory instead of pinning a container UUID.

    Cached for the run: every ssh call costs 20–30 s on this iPad, and the container UUID does
    not change while the app stays installed. Re-installing the app mid-run clears nothing here
    because the path is the same until the bundle id changes.
    """
    if "path" in _docs_cache:
        return _docs_cache["path"]
    # Newest container by log mtime: reinstalls leave old containers behind, and a glob-first
    # match would read the stale log from a previous install.
    out = ssh('f=$(ls -t /var/mobile/Containers/Data/Application/*/Documents/dsipad.log 2>/dev/null | head -1); '
              '[ -n "$f" ] && dirname "$f"')
    path = out.strip().splitlines()[-1].strip() if out.strip() else ""
    if not path:
        pytest.skip("iPad 上找不到装着 dsipad.log 的 Documents 目录（App 没装或没起过）")
    _docs_cache["path"] = path
    return path


def adb(serial, *args, timeout=60):
    r = subprocess.run([ADB, "-s", serial] + list(args), capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout)
    return r.stdout or ""


def phone_serial():
    """The Android machine under test: a local AVD if one is up, else the handset.

    Order is the project's: AVD, then phone, then the lab AVDs. An AVD costs a minute to reset
    and answers `adb root`, while the handset's install path is a person tapping a ROM screen —
    so a scenario that has to be edited and run again belongs on the AVD. A cross-machine
    scenario is not slower there: the AVD reaches the iPad over the same LAN the phone uses.
    """
    if not Path(ADB).exists():
        pytest.skip("找不到 adb：%s" % ADB)
    r = subprocess.run([ADB, "devices"], capture_output=True, text=True)
    serials = [l.split("\t")[0].strip() for l in (r.stdout or "").splitlines()
               if l.strip().endswith("device") and "\t" in l]
    # `ANDROID_SERIAL` first: it is the one way to point a run at a machine, and honouring the
    # config over it meant `ANDROID_SERIAL=emulator-5554` still drove the handset — which is how a
    # bench step ended up on a phone that cannot create pads.
    want = (os.environ.get("ANDROID_SERIAL") or localenv.get("PHONE_SERIAL") or "").strip()
    if want and want in serials:
        return want
    if not serials:
        pytest.skip("adb 里没有设备")
    avds = [s for s in serials if is_avd(s)]
    if avds:
        return avds[0]
    for serial in serials:
        model = adb(serial, "shell", "getprop", "ro.product.model").strip()
        if model.startswith("sdk_") or "emulator" in model.lower():
            continue
        return serial
    pytest.skip("adb 里没有真机（只有：%s）" % (", ".join(serials) or "无"))


def is_avd(serial):
    """Whether this serial is an emulator, asked of the device rather than of its name."""
    return (adb(serial, "shell", "getprop", "ro.kernel.qemu").strip() == "1"
            or adb(serial, "shell", "getprop", "ro.build.characteristics").strip().lower()
            == "emulator")


def su(serial, cmd, timeout=15):
    """Stdout of one command run as root, or None when this machine has no root.

    The binary is searched for rather than assumed: it is `su` on most phones and
    `/data/local/tmp/su` on this handset, where `su` is not on PATH at all. `rootshell` owns that
    search and the short timeout that turns an unanswered prompt into a plain "no".
    """
    got = rootshell.run(serial, cmd, timeout)
    return got[1] if got and got[0] == 0 else None


def enable_accessibility(serial):
    """Turn the app's accessibility service on from the outside; True when it is on afterwards.

    Two machines answer this: an AVD, where the shell uid holds WRITE_SECURE_SETTINGS, and a rooted
    phone, where the same `settings put` runs as uid 0. A phone without root has no way in, and then
    the switch is the one thing a person has to put back by hand. Every force-stop takes the switch
    away and a scenario that restarts the app has to leave the bench able to receive keys, so this
    sits in `test/phone.py` where `preflight` and the UI suite reach the same one.
    """
    return phone.enable_accessibility(serial)


def phone_focused(serial):
    """Is our app in front?

    `mCurrentFocus` alone answers no whenever something narrow holds focus over our window — the
    IME after a tap into a field, the status bar while a notification lands, the ROM's own dialog.
    The app is still the resumed activity in all of those, and being the resumed activity is what
    the scenarios need, so the second source is asked before saying the app cannot be raised. That
    wrong answer used to cost a scenario: it skipped as "the app cannot be brought to the front"
    while a screenshot showed it in front.
    """
    out = adb(serial, "shell", "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
    if "com.jamlee.ds4ipad" in (out or ""):
        return True
    top = adb(serial, "shell", "dumpsys activity activities | grep topResumedActivity")
    return "com.jamlee.ds4ipad" in (top or "")


def theme_bg(key):
    """The background file the iPad uses for a theme key, read from the theme table in source."""
    text = THEME_SRC.read_text(encoding="utf-8", errors="replace")
    m = re.search(r'\.key\s*=\s*@"%s";(.{0,600}?)bgName\s*=\s*@"([^"]+)"' % re.escape(key),
                  text, re.S)
    if not m:
        raise AssertionError("源码里找不到主题 %s 的 bgName" % key)
    block = m.group(1)
    return "(不铺插画)" if "hideBg = YES" in block else m.group(2)


def theme_keys():
    text = THEME_SRC.read_text(encoding="utf-8", errors="replace")
    return re.findall(r'\.key\s*=\s*@"([a-z0-9_]+)"', text)


def tap(docs, ident, wait=20.0, segment=None):
    """Make the app press one control by accessibilityIdentifier; return its report.

    The app resolves the view by name, hit-tests its own centre, and only then fires the control
    action — so `landed: false` means something is drawn on top of the button and `sent: false`
    means the control has no handler. Neither is visible in a screenshot.

    `segment` picks a segment on a segmented control (0-based): a segmented control has no
    per-segment view, and a person's tap there is "select this segment, report a change".
    """
    ssh('rm -f "%s/tap.out.json"' % docs)
    body = '{"id":"%s"' % ident
    if segment is not None:
        body += ',"segment":%d' % segment
    body += "}"
    # printf's own %s is doubled, the rest are Python's: two format layers in one line
    line = "printf '%%s' '%s' > \"%s/tap.json\"" % (body, docs)
    ssh(line)
    path = "%s/tap.out.json" % docs
    deadline = time.time() + wait
    while time.time() < deadline:
        body = _json_of(ssh('cat "%s" 2>/dev/null' % path))
        if body and body.get("found") is not None:
            # The app writes twice: the press, then what it opened 0.8s later. Wait for the second.
            if "modal" in body:
                return body
        time.sleep(0.8)
    raise AssertionError("iPad %d 秒内没写出 tap.out.json（按 %s）：App 没在跑，或者这版没有自检口子"
                         % (wait, ident))


def pick_theme(docs, key, wait=12.0):
    """Same path the on-screen tile takes: drop the flag file, the app picks it up within 3s."""
    ssh('printf %s > "%s/picktheme"' % (key, docs))
    deadline = time.time() + wait
    while time.time() < deadline:
        left = ssh('ls "%s/picktheme" 2>/dev/null' % docs).strip()
        if not left:
            return
        time.sleep(0.8)
    raise AssertionError("iPad 12 秒内没消费掉 picktheme=%s：App 在后台（锁屏时就是这样），"
                         "换肤轮询停摆了" % key)


def theme_index(docs):
    out = ssh('cat "%s/dsipad.theme" 2>/dev/null' % docs).strip()
    return out.splitlines()[-1].strip() if out.strip() else ""


def wait_index(docs, want, timeout=8.0):
    """The pick flag is deleted before the index is written, so give the write a moment to land."""
    deadline = time.time() + timeout
    got = ""
    while time.time() < deadline:
        got = theme_index(docs)
        if got == str(want):
            return got
        time.sleep(0.7)
    return got


def log_tail(docs, lines=200):
    return ssh('tail -n %d "%s/dsipad.log"' % (lines, docs))


def _json_of(text):
    """First JSON object in a blob, or {} when there is none. Probe files hold exactly one line."""
    for line in (text or "").splitlines():
        line = line.strip()
        if line.startswith("{"):
            try:
                return json.loads(line)
            except ValueError:
                continue
    return {}


def ipad_state(docs):
    """The probe file the app writes on start, theme change and language change. {} before the
    first write, which is how a build without the probe shows up."""
    return _json_of(ssh('cat "%s/state.json" 2>/dev/null' % docs))


PHONE_PKG = "com.jamlee.ds4ipad"


def accessibility_on(serial):
    """Whether this app's accessibility service is switched on right now: 1 or 0.

    Only two places feed the bus — the activity's window and this service. With the service off the
    pad still reads "online" (the heartbeat keeps going) while every button does nothing, so a
    bench check has to read the switch itself.
    """
    return 1 if phone.accessibility_on(serial) else 0


def phone_acc(serial):
    """What the app believes about its own accessibility service: {"on": 0|1, "ts": ...}.

    Written on the same resume pass that decides whether the top bar shows, so a scenario can hold
    the app's opinion next to `settings get secure` instead of trusting either one alone.
    """
    return _json_of(phone.read(serial, "files/acc.json"))


def phone_state(serial):
    """Same probe on the phone: `files/` is read as root, so any build answers it."""
    return _json_of(phone.read(serial, "files/state.json"))


def phone_ui(serial):
    """What the app itself says is on screen: {"page", "texts": [[text, x, y]], "desc": [...]}.

    `uiautomator dump` starts a JVM per call — 1.7 s on the phone, 4.6 s on an AVD — and a scenario
    taps ten labelled controls, so the suite was spending its minutes in that JVM. The app walks
    its own window on a 300 ms tick and writes this file, which costs one `cat` instead.
    """
    return _json_of(phone.read(serial, "files/ui.json"))


def phone_page_state(serial):
    """The mapping page cannot answer questions through uiautomator (it is drawn, so the dump
    comes back as the previous window). The app writes page.json instead: tab, the twelve values
    it would save, and whether save ran.

    An empty answer is an empty answer. The app publishes the file by renaming a finished one into
    place, so a reader can see the previous frame or the new one and never a half-written body; a
    read that comes back empty is the app not having written it, and the caller should say so.
    """
    return _json_of(phone.read(serial, "files/page.json"))


def phone_cfg_ip(serial):
    """The address the phone sends to, as the app has it saved.

    Read from the preferences rather than the screen: a card can say "connected" while the target
    is loopback, and that is exactly the state a killed instrumented run leaves behind.
    """
    out = phone.read(serial, "shared_prefs/ds4ipad.xml")
    m = re.search(r'name="ip">([^<]*)<', out or "")
    return (m.group(1) if m else "").strip()


def phone_running(serial):
    """Whether the app process exists. `am kill` on this ROM is refused, so a kill is only real
    when this says so."""
    return bool((adb(serial, "shell", "pidof %s" % PHONE_PKG) or "").strip())


def clear_flags(docs):
    """Remove screenshot/pick/tap flags left over from an earlier round: a leftover shot.theme keeps
    the theme sheet presented and every later pick lands behind it."""
    ssh('rm -f "%s/shot.theme" "%s/shot.on" "%s/picktheme" "%s/tap.json" "%s/tap.out.json"'
        % (docs, docs, docs, docs, docs))


def app_running():
    out = ssh('ps ax | grep -c "[D]siPad"')
    digits = re.findall(r"\d+", out)
    return bool(int(digits[-1])) if digits else False


def log_mark(docs):
    """Wall clock on the device; only lines written after this marker count for one scenario.

    Empty output means the iPad stopped answering (locked, asleep, off Wi-Fi), not that the
    scenario is wrong: say so and skip. Taking `[-1]` of nothing used to surface as an
    IndexError traceback, which reads like a product bug and hides the real cause.
    """
    for _ in range(2):
        out = ssh('date +%H:%M:%S').strip().splitlines()
        if out:
            return out[-1].strip()
    pytest.skip("iPad 没回话：连 `date` 都读不到（锁屏休眠或掉 Wi-Fi），解锁并保持亮屏后再跑")


def log_since(docs, mark="00:00:00", lines=400):
    def secs(hms):
        try:
            h, m, s = [int(x) for x in hms.split(":")]
            return h * 3600 + m * 60 + s
        except ValueError:
            return -1

    floor = secs(mark)
    out = []
    for line in log_tail(docs, lines).splitlines():
        head = line[:8]
        if secs(head) >= floor:
            out.append(line)
    return "\n".join(out)


def app_awake(docs, mark, attempts=2, pause=8.0):
    """True once the app has logged anything beyond going to the background.

    The app probes the phone every 5 s and logs each probe, so a live log means a foreground
    app. A suspended one writes nothing at all after 进入后台. Two attempts, not a tight loop:
    each one costs an ssh round trip of 20-30 s on this iPad.
    """
    for i in range(attempts):
        lines = [l for l in log_since(docs, mark, lines=80).splitlines() if l.strip()]
        if any("进入后台" not in l for l in lines):
            return True
        if i + 1 < attempts:
            time.sleep(pause)
    return False


def restart_app(docs, wait=9.0, timeout=90):
    ssh('killall -9 DsiPad 2>/dev/null; sleep 1; uiopen -b com.example.dsipad; sleep %d' % int(wait),
        timeout=timeout)
    time.sleep(1.0)


def phone_theme_events(serial):
    """Everything the phone logged about themes since the last logcat clear."""
    return adb(serial, "logcat", "-d", "-s", "DSiPad")


_LABELS = {}


def ipad_label():
    """How the report should name this iPad: "iPad 12.5.8". One SSH, then cached."""
    if "ipad" not in _LABELS:
        out = ssh('cat /System/Library/CoreServices/SystemVersion.plist')
        m = re.search(r"<key>ProductVersion</key>\s*<string>([^<]+)</string>", out)
        _LABELS["ipad"] = "iPad %s" % (m.group(1) if m else "?")
    return _LABELS["ipad"]


def phone_label(serial):
    """How the report should name the phone: "PBDM00 / Android 10". Read off the device."""
    if serial not in _LABELS:
        out = adb(serial, "shell", "getprop ro.product.model; getprop ro.build.version.release")
        bits = [x.strip() for x in out.splitlines() if x.strip()]
        model = bits[0] if bits else serial
        rel = bits[1] if len(bits) > 1 else "?"
        _LABELS[serial] = "%s / Android %s" % (model, rel)
    return _LABELS[serial]


APP_DIR = "/Applications/DsiPad.app"
ASSETS = ROOT / "ios" / "DsiPad" / "assets"


def shipped_art():
    """Theme art in the repository: file name -> md5, exactly what a build installs."""
    return {p.name: hashlib.md5(p.read_bytes()).hexdigest()
            for p in sorted(ASSETS.glob("bg*.jpg"))}


def device_art():
    """Theme art actually sitting in the installed app bundle: file name -> md5."""
    out = ssh("cd %s && md5sum bg*.jpg" % APP_DIR)
    art = {}
    for line in out.splitlines():
        parts = line.split()
        if len(parts) == 2 and re.fullmatch(r"[0-9a-f]{32}", parts[0]):
            art[parts[1]] = parts[0]
    return art
