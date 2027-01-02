"""Check the things a device run needs before it starts, and say what a person has to do.

Run it alone with `python test/preflight.py`, or let gate.py call it ahead of the device
layer. Exit code 0 means every item that can be checked is ready; 2 means someone has to
touch hardware first. It never returns 0 to mean "probably fine" -- an unchecked item is
printed as a manual one, not silently counted as ready.

Why this exists: two whole pre-release runs went red for reasons that had nothing to do
with the code (the phone screen asleep, the app left on the English language slot, the
iPad locked with the app suspended). Each cost ten minutes and was only visible in the
tail of the failure output. Whoever is about to run device cases should see the state of
the bench first, on one screen, before any case runs.
"""

import os
import re
import socket
import subprocess
import sys
from pathlib import Path

TEST = Path(__file__).resolve().parent
ROOT = TEST.parent
sys.path.insert(0, str(TEST))

import leases  # noqa: E402
import localenv  # noqa: E402
import phone  # noqa: E402  (test/phone.py: the app's files and the accessibility switch)

DATA_PORT = 9000
WHOAMI = b"WHOAMI "

OK, TODO, MANUAL, ABSENT = "ok", "todo", "manual", "absent"
MARK = {OK: "[ ok ]", TODO: "[todo]", MANUAL: "[?   ]", ABSENT: "[ -- ]"}


def _adb():
    return localenv.get("ADB") or str(Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe")


def _sh(cmd, timeout=20):
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=timeout)
    return (r.stdout or "") + (r.stderr or "")


def phone_serial():
    """One attached machine, or None. Two transports (USB and TCP) mean the same handset.

    Order is the project's: a local AVD first, then the handset. An AVD is the machine a mapping
    or macro change is developed on — it resets in a minute and allows the accessibility switch to
    be set from adb — so naming the handset first sent a person to fix the wrong machine on
    2026-12-09, when emulator-5554 sat on the same adb server. `ANDROID_SERIAL` or `phone.serial`
    in `.env` (`PHONE_SERIAL`, `ANDROID_SERIAL`) still decides when one of them names a serial.
    """
    want = (os.environ.get("ANDROID_SERIAL") or localenv.get("PHONE_SERIAL") or "").strip()
    out = _sh([_adb(), "devices"])
    serials = [l.split("\t")[0] for l in out.splitlines()[1:] if "\tdevice" in l]
    if want:
        return want if want in serials else None
    avds = [s for s in serials if is_avd(s)]
    if avds:
        return avds[0]
    phones = [s for s in serials if not s.startswith("emulator-")]
    if not phones:
        return None
    usb = [s for s in phones if ":" not in s]
    return usb[0] if usb else phones[0]


def is_avd(serial):
    """Whether this serial is an emulator, asked of the device rather than of its name."""
    qemu = _sh([_adb(), "-s", serial, "shell", "getprop", "ro.kernel.qemu"]).strip()
    chars = _sh([_adb(), "-s", serial, "shell", "getprop", "ro.build.characteristics"]).strip()
    return qemu == "1" or chars.lower() == "emulator"


def _enable_accessibility(serial):
    """Put the app's accessibility switch back when the machine allows it: an AVD, or a phone with
    root. One implementation, in `test/phone.py`, so this doctor and the suites repair it the same
    way; a helper that cannot be imported is a "no" rather than a crash."""
    try:
        return bool(phone.enable_accessibility(serial))
    except Exception:                              # noqa: BLE001
        return False


def check_phone(serial):
    """Screen, stay-awake and the language slot -- the three that silently ruined a run."""
    items = []
    if not serial:
        items.append((ABSENT, "手机", "没连上：插 USB，或 adb connect <手机地址>:5555"))
        return items
    items.append((OK, "手机", "在 adb 上：%s" % serial))
    avd = is_avd(serial)

    power = _sh([_adb(), "-s", serial, "shell", "dumpsys power"])
    awake = "mWakefulness=Awake" in power
    items.append((OK if awake else TODO, "手机 · 屏幕",
                  "亮着" if awake else "灭着：按一下电源键点亮，别用音量键凑"))

    # 0 means the phone sleeps even while charging; the device suites then screenshot black. An
    # AVD has no battery and no such setting, so the item is not a blocker there.
    stay = _sh([_adb(), "-s", serial, "shell", "settings", "get", "global",
                "stay_on_while_plugged_in"]).strip()
    awake_forever = stay not in ("", "0", "null")
    if avd:
        items.append((OK, "手机 · 充电不休眠", "AVD 无电池，不适用"))
    else:
        items.append((OK if awake_forever else TODO, "手机 · 充电不休眠",
                      "已开（%s）" % stay if awake_forever
                      else "没开：开发者选项 -> 充电时保持唤醒"))

    # The pad is only listened to from two places: the activity's own window while it is in
    # front, and this service when it is not. A reinstall drops the service registration, and
    # then the card still says online (the bus keeps beating) while every button does nothing.
    svc = _sh([_adb(), "-s", serial, "shell", "settings", "get", "secure",
               "enabled_accessibility_services"]).strip()
    on = _sh([_adb(), "-s", serial, "shell", "settings", "get", "secure",
              "accessibility_enabled"]).strip()
    # An AVD allows this switch to be set from adb, and so does a rooted phone; where neither is
    # true the item stays a blocker, because then only a person can put it back. The attempt lives
    # in `paddev` so this doctor and the BDD suite repair it the same way.
    repaired = False
    if not ("PadAccessibilityService" in svc and on == "1"):
        repaired = _enable_accessibility(serial)
        if repaired:
            svc = _sh([_adb(), "-s", serial, "shell", "settings", "get", "secure",
                       "enabled_accessibility_services"]).strip()
            on = _sh([_adb(), "-s", serial, "shell", "settings", "get", "secure",
                      "accessibility_enabled"]).strip()
    served = "PadAccessibilityService" in svc and on == "1"
    items.append((OK if served else TODO, "手机 · 无障碍服务",
                  "已接管手柄输入（刚由 adb / root 补回）" if repaired
                  else "已接管手柄输入" if served
                  else "没开（读回 %r）：设置 -> 无障碍 -> DSiPad 打开；装包会把它清掉，"
                       "这台机器没有 root，adb 补不回来" % (svc or on)))

    # Second source: what the app itself answered, the same number the home-screen bar is drawn
    # from. The system switch above says what was asked for; acc.json says what the app saw.
    # They disagree only when the service was killed after registration, and then the bar is
    # telling the user the opposite of the truth — silently, because a bar that is wrong looks
    # exactly like a bar that is right.
    acc = phone.read(serial, "files/acc.json").strip()
    m = re.search(r'"on"\s*:\s*(\d+)', acc)
    if not m:
        items.append((MANUAL, "手机 · 无障碍（App 侧）",
                      "还没有 acc.json：App 起来之后才有这一份，先打开 App 一次"))
    elif (m.group(1) == "1") != served:
        items.append((TODO, "手机 · 无障碍（App 侧）",
                      "App 记的是 %s，系统开关是 %s：两边不一致时首页那条提示会说反——"
                      "重开 App 再看一次" % (acc, "开" if served else "关")))
    else:
        items.append((OK, "手机 · 无障碍（App 侧）", "与系统开关一致"))

    prefs = phone.read(serial, "shared_prefs/ds4ipad.xml")
    m = re.search(r'name="lang">([^<]*)<', prefs)
    lang = m.group(1) if m else "(读不到)"
    # Every instrumented case asserts Chinese labels on screen, so "en" turns eighteen of
    # them red for a reason that reads like a code bug.
    if lang == "en":
        items.append((TODO, "手机 · 界面语言", "en：在 App 里切回中文再跑"))
    elif lang in ("auto", "zh"):
        items.append((OK, "手机 · 界面语言", "%s（中文界面）" % lang))
    else:
        items.append((MANUAL, "手机 · 界面语言", "读到「%s」，确认界面是中文" % lang))
    return items


def ipad_foreground():
    """Whether the app is still writing its log, read in one ssh call.

    iOS suspends the app the moment the screen goes off, and a sleeping iPad looks exactly
    like a locked one from here: the theme scenarios then skip with "iPad 锁着屏" while the
    person in front of it insists it is not locked.

    The foreground/background lines cannot answer this: a cold start never writes 回到前台,
    so after a restart the last such line is the 进入后台 of an earlier instance and the check
    reports the wrong thing. The log's own heartbeat is the honest signal — the app probes the
    phone every 5 s and logs each probe, so a log that has not grown for 20 s means suspended,
    whatever the screen looks like.
    """
    ipad = {"ip": localenv.get("IPAD_IP"), "hostkey": localenv.get("IPAD_HOSTKEY"),
            "password": localenv.get("IPAD_PASSWORD")}
    plink = localenv.get("PLINK", r"C:\Program Files\PuTTY\plink.exe")
    if not (ipad.get("ip") and Path(plink).exists()):
        return None, "读不到日志心跳（缺 plink 或 IPAD_IP）"
    # Pick the newest container by log mtime: reinstalls leave old containers behind, and a
    # glob-first match would read a stale log that stopped growing after the previous install.
    cmd = ('date +%H:%M:%S; f=$(ls -t /var/mobile/Containers/Data/Application/*/Documents/dsipad.log '
           '2>/dev/null | head -1); [ -n "$f" ] && tail -n 1 "$f"')
    try:
        out = _sh([plink, "-ssh", "-hostkey", ipad["hostkey"], "-pw", ipad["password"],
                   "-batch", "root@" + ipad["ip"], cmd], timeout=45)
    except (subprocess.TimeoutExpired, OSError) as e:
        return None, "读不到日志心跳：%s" % e
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    # plink still prints its own chatter ("End of keyboard-interactive prompts from host") on
    # the last line; only the stamped lines are ours.
    lines = [l for l in lines if re.match(r"^\d{2}:\d{2}:\d{2}", l)]
    if len(lines) < 2:
        return None, "iPad 上找不到 dsipad.log（App 没起过或没装）"

    def secs(hms):
        try:
            h, m, s = [int(x) for x in hms.split(":")]
        except ValueError:
            return None
        return h * 3600 + m * 60 + s

    now = secs(lines[0][:8])
    last = secs(lines[-1][:8])
    if now is None or last is None:
        return None, "日志时间读不出来：%r" % lines[-1][:40]
    age = (now - last) % 86400
    if age <= 20:
        return True, "App 在前台，日志 %d 秒前还在长" % age
    return False, ("App 已经 %d 秒没写日志，画面睡了或被锁着：点亮屏幕，"
                   "设置 -> 显示与亮度 -> 自动锁定 = 永不" % age)


def check_ipad():
    """Reachability by the same packet the app uses, then whether the app is still awake."""
    items = []
    ip = localenv.get("IPAD_IP")
    if not ip:
        items.append((ABSENT, "iPad", "`.env` 里没有 IPAD_IP"))
        return items
    reachable = False
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(2.5)
    try:
        s.sendto(WHOAMI, (ip, DATA_PORT))
        data, _ = s.recvfrom(256)
        reply = data.decode("utf-8", "replace").strip()
        name = reply[4:].strip() if reply.startswith("HERE") else ""
        items.append((OK, "iPad · 应答", "%s 回了「%s」" % (ip, name or reply)))
        reachable = True
    except OSError as e:
        items.append((ABSENT, "iPad · 应答",
                      "%s:9000 没回 WHOAMI：%s（确认连着同一个 Wi-Fi、dsipadd 在跑）" % (ip, e)))
    finally:
        s.close()

    # The daemon answers on 9000 whether the app is awake or suspended, so reachability alone
    # says nothing about the theme scenarios; only the app's own log does.
    if not reachable:
        return items
    awake, detail = ipad_foreground()
    if awake is True:
        items.append((OK, "iPad · 前台", detail))
    elif awake is False:
        items.append((TODO, "iPad · 前台", detail))
    else:
        items.append((MANUAL, "iPad · 前台", detail))
    return items


def report():
    """Print the checklist; return the reasons device cases cannot run (empty when ready)."""
    serial = phone_serial()
    items = check_phone(serial) + check_ipad()
    for state, name, detail in items:
        print("  %s %-16s %s" % (MARK[state], name, detail))
    blockers = ["%s：%s" % (n, d) for s, n, d in items if s in (TODO, ABSENT)]
    manual = [n for s, n, _ in items if s == MANUAL]
    if blockers:
        # One numbered list someone can work through in order, with the menu path in the line itself.
        # It is printed by require_env() too, so a refused run says what to do instead of what broke.
        print("\n  先做完这些，真机用例才有意义：")
        for i, b in enumerate(blockers, 1):
            print("    %d. %s" % (i, b))
    if manual:
        print("  无法远程判断，请本人确认：%s" % "、".join(manual))
    return blockers


def main():
    print("真机前置检查")
    try:
        with leases.hold(["phone", "ipad"], "preflight.py"):
            blockers = report()
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        return 3
    if blockers:
        print("\n前置未就绪：%d 项要人先做" % len(blockers))
        return 2
    print("\n前置就绪")
    return 0


if __name__ == "__main__":
    sys.exit(main())