# Emulator lab: the same device the phone is, but one the API can boot.
#
#   python -m pytest test\test_emulator.py
#
# The lab machine runs one JSON service that owns the AVDs (Android7.1 .. Android17) and hands out
# their adb endpoints over the LAN; test/emutray.py is the client. The address lives in
# AGENTS.local.md (`emulator.url`) and never in the repository.
#
# This file is the cheap layer: boot, connect, install, launch, first screen. The UI cases
# themselves are the instrumentation suite in android/app/appTest, which runs on the same emulator
# through `gradlew :app:connectedDebugAndroidTest` -- Gradle installs both APKs there, so the
# ColorOS install workaround is not involved at all.
#
# Android has one thing to get right before any of that: the cases assert Chinese UI text, so a
# freshly created AVD (en-US) turns every one of them red for the wrong reason. The locale case
# below fails loudly instead of letting that look like a defect.

import json
import re
import subprocess
import time
from pathlib import Path

import pytest

import emutray

ROOT = Path(__file__).resolve().parent.parent
CONTRACT = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))
PACKAGE = "com.jamlee.ds4ipad"


def sh(serial, *args, timeout=60):
    return subprocess.run([emutray.adb_exe(), "-s", serial, "shell"] + list(args),
                          capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=timeout)


def dump(serial):
    """The current screen as uiautomator's XML dump (one string, empty when it failed)."""
    sh(serial, "uiautomator", "dump", "/sdcard/ui.xml")
    return sh(serial, "cat", "/sdcard/ui.xml").stdout or ""


def tap_text(serial, text):
    """Tap the centre of the node whose text is exactly `text`. True when it was there.

    uiautomator only dumps bounds, so the centre is computed here rather than pulled from a
    resource id: the dialog belongs to the app and its ids are not part of the contract.
    """
    xml = dump(serial)
    m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), xml)
    if not m:
        return False
    x1, y1, x2, y2 = (int(v) for v in m.groups())
    sh(serial, "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    return True


@pytest.fixture(scope="module")
def lab():
    """The device this run uses, booted and adb-connected. Absent lab or absent device skips."""
    if not emutray.base_url():
        pytest.skip("no emulator.url in AGENTS.local.md (the lab address is not in the repo)")
    try:
        dev, serial = emutray.ensure()
    except emutray.Absent as e:
        pytest.skip(str(e))
    return {"id": dev.get("id"), "serial": serial, "dev": dev}


@pytest.fixture(scope="module")
def installed(lab):
    """Install out/DSiPad.apk when the package is absent.

    connectedDebugAndroidTest uninstalls both APKs when it finishes, so a lab device is routinely
    empty right after the instrumentation run. An emulator takes a plain `adb install` (no ROM
    blocking it), so the suite puts back what the gate just built rather than skipping.
    """
    if PACKAGE in (sh(lab["serial"], "pm", "list", "packages", PACKAGE).stdout or ""):
        return lab
    apk = ROOT / "out" / "DSiPad.apk"
    if not apk.exists():
        pytest.skip("no %s (build it first: python test\\gate.py --level pre-push)" % apk)
    r = subprocess.run([emutray.adb_exe(), "-s", lab["serial"], "install", "-r", str(apk)],
                       capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=300)
    out = ((r.stdout or "") + (r.stderr or "")).strip()
    if "Success" not in out:
        pytest.skip("adb install on %s failed: %s" % (lab["id"], out[:200]))
    return lab


@pytest.fixture(scope="module")
def foreground(installed):
    """Bring the app to the front; the UDP listener only runs while it is visible."""
    lab = installed
    sh(lab["serial"], "input", "keyevent", "KEYCODE_WAKEUP")
    sh(lab["serial"], "wm", "dismiss-keyguard")
    sh(lab["serial"], "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    # A fresh install always brings the accessibility prompt ("需要打开无障碍"), and it sits on
    # top of the first screen. `adb install -r` does the same on the phone. Dismiss it here so a
    # reinstall does not turn into a screenful of missing text.
    for _ in range(5):
        if not tap_text(lab["serial"], "稍后"):
            break
        time.sleep(0.8)
    for _ in range(20):
        r = sh(lab["serial"], "dumpsys", "activity", "activities")
        for line in (r.stdout or "").splitlines():
            if "mResumedActivity" in line and PACKAGE in line:
                time.sleep(1.0)
                return lab
        time.sleep(0.5)
    pytest.skip("could not bring %s to the foreground on %s" % (PACKAGE, lab["id"]))


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("环境自检")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("实验机服务在应答")
@pytest.mark.description("GET /api/v1/health 要回 status=ok。服务不通时后面全部 SKIP，"
                    "因为那是环境不在场，不是 App 出错。")
def test_实验机服务在应答():
    """服务不通就没有设备可借，必须 SKIP 并写明，不能算通过。"""
    if not emutray.base_url():
        pytest.skip("no emulator.url in AGENTS.local.md")
    try:
        body = emutray.health()
    except emutray.Absent as e:
        pytest.skip(str(e))
    assert body.get("status") == "ok", "health 返回 %s" % body


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("环境自检")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("目标设备能开机并连上 adb")
@pytest.mark.description("按 emulator.url 起一台设备，等到 booted，再 adb connect 它的 LAN 端口。"
                    "这步过了，后面的 adb 用例才有意义。")
def test_目标设备能开机并连上adb(lab):
    """开机 + adb 连接是本套件的地基，它失败后面每条都是假红。"""
    r = sh(lab["serial"], "getprop", "sys.boot_completed")
    assert (r.stdout or "").strip() == "1", "%s 没有报 boot_completed=1" % lab["id"]
    want = str(lab["dev"].get("androidapi"))
    got = (sh(lab["serial"], "getprop", "ro.build.version.sdk").stdout or "").strip()
    assert got == want, "%s 登记 API %s，实际 %s" % (lab["id"], want, got)


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("环境自检")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("系统语言是中文")
@pytest.mark.description("界面用例断言的是中文文案。en-US 的 AVD 会让 18 条界面用例一起变红，"
                    "原因却和代码无关，所以这条单独钉住，失败信息里直接给修法。")
def test_系统语言是中文(lab):
    """界面用例按中文文案断言；语言不对，红灯指的是环境而不是代码。"""
    loc = (sh(lab["serial"], "getprop", "persist.sys.locale").stdout or "").strip()
    assert loc.lower().startswith("zh"), (
        "设备语言是 %r，界面用例要中文。修法：adb -s %s root && "
        "adb -s %s shell setprop persist.sys.locale zh-CN && adb -s %s reboot"
        % (loc or "未设置", lab["serial"], lab["serial"], lab["serial"]))


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("模拟器上装的就是这一版")
@pytest.mark.description("读设备上的 versionName，和 test/contract.json 比。包不在位会先被 installed 夹具装上；"
                    "装完版本还对不上，说明产物过期，界面用例会指向错的代码。")
def test_模拟器上装的就是这一版(installed):
    """装了旧包再跑界面用例，红灯会指向代码，其实只是没重装。"""
    lab = installed
    r = sh(lab["serial"], "dumpsys", "package", PACKAGE)
    txt = r.stdout or ""
    if PACKAGE not in txt:
        pytest.skip("%s 上没有 %s，且自动安装没成功" % (lab["id"], PACKAGE))
    m = re.search(r"versionName=(\S+)", txt)
    assert m, "读不到 versionName"
    assert m.group(1) == CONTRACT["version"]["name"], \
        "设备上是 %s，仓库是 %s" % (m.group(1), CONTRACT["version"]["name"])


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("冷启动不崩")
@pytest.mark.description("清空 crash 缓冲后冷启动 MainActivity：必须 ok，且 crash 缓冲里不出现本包。"
                    "x86 镜像上的崩溃和真机不是一回事，所以这条单独看。")
def test_冷启动不崩(installed):
    """模拟器是 x86 镜像，原生库和 JNI 的坑只在这里露头。"""
    lab = installed
    sh(lab["serial"], "logcat", "-b", "crash", "-c")
    r = sh(lab["serial"], "am", "start", "-W", "-n", PACKAGE + "/.MainActivity", timeout=120)
    out = (r.stdout or "") + (r.stderr or "")
    assert "Status: ok" in out, "启动没有返回 ok：%s" % out.strip()[:400]
    crash = sh(lab["serial"], "logcat", "-d", "-b", "crash").stdout or ""
    hits = [l for l in crash.splitlines() if PACKAGE in l]
    assert not hits, "crash 缓冲里有本包：%s" % hits[-1]


@pytest.mark.epic("模拟器联调")
@pytest.mark.feature("界面用例")
@pytest.mark.suite("模拟器场景")
@pytest.mark.title("首页该有的文案都在")
@pytest.mark.description("前台时 uiautomator 里要能看到「iPad 地址」和「手柄源」。这条不比坐标，"
                    "只比文案在不在：坐标是 R17 Pro 的事，文案是代码的事。")
def test_首页文案在位(foreground):
    """界面文案来自资源，和 ROM 无关，所以模拟器上也能断言。"""
    lab = foreground
    for _ in range(10):
        sh(lab["serial"], "uiautomator", "dump", "/sdcard/ui.xml")
        xml = (sh(lab["serial"], "cat", "/sdcard/ui.xml").stdout or "")
        if "iPad 地址" in xml:
            break
        time.sleep(0.5)
    for want in ("iPad 地址", "手柄源"):
        assert want in xml, "首页上找不到「%s」（语言 %s）" % (
            want, (sh(lab["serial"], "getprop", "persist.sys.locale").stdout or "").strip())