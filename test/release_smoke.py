# The shipped package, on a device, read off its own screen.
#
#   python test\release_smoke.py            # first non-emulator on `adb devices`, else an AVD
#   python test\release_smoke.py --replace   # uninstall a differently signed build first
#
# Everything else runs the debug APK, so the package people actually install would have nothing but
# `aapt2 badging` and `apksigner` behind it: two static checks that say which class of package it is,
# not whether it starts. These five cases install the artefact and read the screen, which is the only
# reading that belongs to the artefact rather than to a probe. They run on the AVD the gate names,
# which is disposable, so it replaces whatever was there without asking; a phone is not, and there
# `--replace` is what says the app's data may go. With root that permission costs little: the
# preferences are read before the uninstall and written back after (`prefs_snapshot`), so what a
# replace really takes is the package.
#
# Exit 2 when no device answers, the package cannot be installed, or the machine cannot give root:
# each is the environment, not the artefact.

import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path

import leases
import testresults

ROOT = Path(__file__).resolve().parent.parent
RESULTS_OUT = ROOT / "out" / "test-results"
SHIPPED = ROOT / "out" / "DSiPad.apk"
PKG = "com.jamlee.ds4ipad"
ACTIVITY = PKG + "/.MainActivity"
CFG = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))
VERSION = CFG["version"]["name"]

SERIAL = ""
REPLACE = False

# What a replace takes with it.
PREF_FILES = ("ds4ipad.xml", "dsipad.ui.xml", "macros.xml")


def adb(*args, timeout=120):
    import pads
    cmd = [pads.adb()] + (["-s", SERIAL] if SERIAL else []) + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=timeout)
    return (r.stdout or "") + (r.stderr or "")


def sh(*args, timeout=120):
    """One shell round trip; the trailing newline of `adb shell` is not part of the answer."""
    return adb("shell", *args, timeout=timeout).replace("\r", "").strip()


class Absent(Exception):
    """The machine cannot take this run. Exit 2, with the reason, before any case counts."""


def pick_device():
    """The device to install on: a real phone first, otherwise the AVD the gate named.

    Everything these cases read is on the screen, so an emulator answers just as well as the phone —
    and an AVD is disposable, which is why `--replace` is harmless there. A real phone is preferred
    only because it is the thing people actually run it on.

    A local AVD is never a candidate: `EMULATOR_SERIAL` keeps the AVD on the lab's `Android10`, and a
    green on an emulator started here would be read as a verdict about that one. Naming it through
    `ANDROID_SERIAL` does not lift this.
    """
    import device_ui
    import pads
    env = SERIAL.strip()
    if env:
        why = device_ui.local_avd_refusal(env)
        if why:
            raise Absent(why)
        return env
    serials = pads._device_serials()
    real = [s for s in serials if not pads._is_emulator(s)]
    if real:
        return real[0]
    avds = [s for s in serials if device_ui.local_avd_refusal(s) is None]
    if avds:
        return avds[0]
    raise Absent("没有可用的设备：真机没插，AVD 也没指名（实验室的 Android10 走 `ANDROID_SERIAL`）")


def is_emulator():
    import pads
    return bool(SERIAL) and pads._is_emulator(SERIAL)


def package_info(field):
    out = sh("dumpsys", "package", PKG)
    hit = re.search(r"^\s*%s=(\S+)" % field, out, re.M)
    return hit.group(1) if hit else ""


def screen_text():
    """Every text attribute uiautomator reports, joined. The one reading these cases are built on."""
    sh("uiautomator", "dump", "/sdcard/release-smoke.xml", timeout=180)
    xml = sh("cat", "/sdcard/release-smoke.xml", timeout=60)
    if "<hierarchy" not in xml:
        raise Absent("uiautomator dump produced nothing (screen off, or the phone locked)")
    return xml


def screen_size():
    """`wm size` as (width, height); a swipe has to stay inside the panel it is sent to."""
    hit = re.search(r"(\d+)\s*x\s*(\d+)", sh("wm", "size"))
    return (int(hit.group(1)), int(hit.group(2))) if hit else (1080, 2340)


def find_text(wants, tries=3):
    """The hierarchy, scrolled until `wants` shows up.

    On a 320x640 AVD the address card and the build line sit below the fold, and `uiautomator dump`
    only reports what the layout has placed. Scrolling is part of reading a phone, not a retry of a
    failed assertion: the claim is "this text is on the page", not "it is above the fold".
    """
    w, h = screen_size()
    xml = ""
    for attempt in range(tries):
        xml = screen_text()
        if any(want in xml for want in wants):
            return xml
        if attempt + 1 < tries:
            sh("input", "swipe", str(w // 2), str(int(h * 0.75)), str(w // 2), str(int(h * 0.35)),
               "300", timeout=60)
            time.sleep(0.8)
    return xml


def prefs_snapshot():
    """The app's preference files, read before a replace takes them; {} when there are none.

    An uninstall drops `/data/data`, and with it the bound address, every per-pad map and the
    language the cases read. On a disposable AVD that is the point; on a phone it is a loss, and
    `--replace` used to mean exactly that loss. The three files are read first and written back
    afterwards, so a replace costs the package and nothing else.
    """
    import phone
    kept = {}
    for name in PREF_FILES:
        text = phone.read(SERIAL, "shared_prefs/" + name)
        if text.strip():
            kept[name] = text
    return kept


def prefs_restore(kept):
    """Write the snapshot into the freshly installed package; True when every file landed."""
    import phone
    landed = [n for n in PREF_FILES
              if n in kept and phone.write(SERIAL, "shared_prefs/" + n, kept[n])]
    return bool(kept) and len(landed) == len(kept)


def install():
    """Install the artefact; return the install output so a failure names its own cause."""
    replace = REPLACE or is_emulator()
    kept = prefs_snapshot()
    out = adb("install", "-r", "-d", str(SHIPPED), timeout=300)
    if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out:
        if not replace:
            raise Absent("手机上装的是调试包，签名不同，所以这一版装不上去。"
                         "先手动卸载 DSiPad 再跑，或者加 --replace 让脚本卸掉重装"
                         "（开关会清掉并在启动前补回来；地址和映射表先备份再写回）。")
        print("   签名不同：卸掉现有包再装（AVD 上直接卸，手机要加 --replace）")
        adb("uninstall", PKG, timeout=180)
        out = adb("install", "-r", "-d", str(SHIPPED), timeout=300)
        if kept:
            back = prefs_restore(kept)
            print("   偏好写回 %d 份：%s" % (len(kept), "成功" if back else "没全写回去"))
    if "Success" not in out:
        raise Absent("装不上：%s" % out.strip()[-300:])
    return out


def launch():
    # An AVD can be sitting with a dark screen and the keyguard up; on a phone the gate's preflight
    # has already read `mWakefulness`. Both are cheap to ask for and neither changes the verdict.
    sh("input", "keyevent", "224", timeout=60)
    sh("wm", "dismiss-keyguard", timeout=60)
    sh("am", "force-stop", PKG)
    # `am force-stop` drops the accessibility service from the enabled list on this Android, and the
    # app answers that by putting a dialog over the page these cases are read off. The dialog is
    # shown once per version code, so it is always up on the first start after a fresh install —
    # every run of this suite. Put the switch back before the start, the order the BDD driver uses
    # to restart a pad in (`domain.restart`): kill, repair, start. A machine that cannot is refused
    # here, because the alternative is reading five cases through a dialog.
    import phone
    if not phone.enable_accessibility(SERIAL):
        raise Absent("这台机器给不了 root：开关补不回来，提示框会盖住要读的那一屏")
    adb("shell", "am", "start", "-W", "-n", ACTIVITY, timeout=120)
    deadline = time.time() + 20
    while time.time() < deadline:
        if PKG in sh("dumpsys", "activity", "activities"):
            return
        time.sleep(0.5)
    raise Absent("20 秒内没进到 DSiPad 界面（%s 没成前台）" % ACTIVITY)


CASES = []


def case(cid, title, description):
    def keep(fn):
        CASES.append((cid, title, description, fn))
        return fn
    return keep


@case("release-smoke:install", "发行包装得上，装的是这一版",
      "前提：包在手机上装成功且版本号等于 contract.json。判据：装不上或版本不对，"
      "人拿到的那份字节就是错的，而静态检查看不出来。")
def c_install(state):
    assert state["install_out"].strip().endswith("Success"), state["install_out"].strip()[-300:]
    got = package_info("versionName")
    assert got == VERSION, "装上的是 %s，登记的是 %s" % (got or "（读不到）", VERSION)


@case("release-smoke:not-debug", "装上去的是发行包，不是调试包",
      "判据：dumpsys 的 flags 里带 DEBUGGABLE 就红。带着调试标记的包交给别人，"
      "等于把 run-as 和任意代码执行一起交出去。")
def c_not_debug(state):
    flags = sh("dumpsys", "package", PKG)
    line = re.search(r"^\s*pkgFlags=\[(.*?)\]", flags, re.M)
    assert line, "dumpsys 里读不到 pkgFlags"
    assert "DEBUGGABLE" not in line.group(1), "发行包里带着 DEBUGGABLE：%s" % line.group(1)


@case("release-smoke:boots", "起得来，停在前台，进程没有在几秒后退出",
      "判据：am start 之后进程号在，界面在前台。起不来的发行包在设备上只表现为"
      "「点了图标闪一下就没了」。")
def c_boots(state):
    pid = sh("pidof", PKG)
    assert pid, "拉起之后没有 %s 的进程" % PKG
    time.sleep(2)
    again = sh("pidof", PKG)
    assert again, "两秒后进程没了（装上就崩）"
    top = sh("dumpsys", "activity", "activities")
    assert PKG in top, "%s 不是前台活动" % PKG


@case("release-smoke:build-line", "屏幕底部写着这一版",
      "判据：首页最下面一行等于 v<versionName>。那是设备上唯一说明装的是哪一版的地方，"
      "读的是包里的 versionName 而不是常量，所以它错了就说明打包那一步错了。")
def c_build_line(state):
    want = "v" + VERSION
    text = find_text([want])
    assert want in text, "屏幕上找不到 %s；这一版显示的构建行不是它" % want


@case("release-smoke:address", "首页有 iPad 地址那一行",
      "判据：界面上有「iPad 地址」卡片标题。少了这一行，装上去就没法绑地址，"
      "而静态检查对「首页画出来没有」一无所知。")
def c_address(state):
    text = find_text(["iPad 地址", "iPad address"])
    assert ("iPad 地址" in text) or ("iPad address" in text), \
        "首页上没有地址卡片的标题（语言档位可能既不是中文也不是英文）"


def write_results(state, absent=None):
    """One record per declared case. `absent` marks them all failed with the reason: the phone was
    not there is an environment answer, and an environment answer is never a pass."""
    rows = []
    for cid, title, description, fn in CASES:
        started = time.time()
        if absent:
            status, why = "failed", "环境不在场：%s" % absent
        else:
            try:
                fn(state)
                status, why = "passed", None
            except AssertionError as e:
                status, why = "failed", str(e)
            except Absent as e:
                status, why = "failed", "环境不在场：%s" % e
        rows.append(testresults.record(
            cid, title, status=status,
            duration_ms=int((time.time() - started) * 1000),
            layer="release-smoke",
            mounts=["交付包", "iPad 交付包"],
            labels={"feature": ["Shipped package"]},
            error=why, title=title, description=description, source="release-smoke",
        ))
    testresults.write_jsonl(RESULTS_OUT / "release-smoke.jsonl", rows)
    bad = [r for r in rows if r["status"] != "passed"]
    for r in rows:
        print("   %s %s%s" % ("[OK]  " if r["status"] == "passed" else "[FAIL]", r["name"],
                              "" if r["status"] == "passed" else "：" + (r["error"] or "")))
    return 1 if bad else 0


def main():
    global SERIAL, REPLACE
    ap = argparse.ArgumentParser()
    ap.add_argument("--replace", action="store_true",
                    help="uninstall a differently signed build first (drops app data)")
    ap.add_argument("--serial", default="")
    args = ap.parse_args()
    REPLACE = args.replace
    if not SHIPPED.exists():
        print("没有 %s：先跑 --level pre-release 让门禁把它编出来" % SHIPPED)
        return 2
    state = {}
    try:
        SERIAL = args.serial.strip() or pick_device()
    except Absent as e:
        print(e)
        write_results(state, absent=str(e))
        return 2
    import device_ui
    sdk = device_ui.sdk_dir()
    resource = "avd" if sdk and device_ui.is_avd(sdk, SERIAL) else "phone"
    try:
        with leases.hold([resource], "release_smoke.py"):
            try:
                state["install_out"] = install()
                launch()
            except Absent as e:
                print(e)
                write_results(state, absent=str(e))
                return 2
            return write_results(state)
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
