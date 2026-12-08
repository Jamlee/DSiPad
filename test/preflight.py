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

import re
import socket
import subprocess
import sys
from pathlib import Path

TEST = Path(__file__).resolve().parent
ROOT = TEST.parent
sys.path.insert(0, str(TEST))

import localenv  # noqa: E402

PHONE_PKG = "com.jamlee.ds4ipad"
DATA_PORT = 9000
WHOAMI = b"WHOAMI "

OK, TODO, MANUAL, ABSENT = "ok", "todo", "manual", "absent"
MARK = {OK: "[ ok ]", TODO: "[todo]", MANUAL: "[?   ]", ABSENT: "[ -- ]"}


def _cfg():
    return localenv.load()


def _adb(cfg):
    if cfg.get("adb"):
        return cfg["adb"]
    return str(Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe")


def _sh(cmd, timeout=20):
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=timeout)
    return (r.stdout or "") + (r.stderr or "")


def phone_serial(cfg):
    """One attached phone, or None. Two transports (USB and TCP) mean the same handset."""
    out = _sh([_adb(cfg), "devices"])
    serials = [l.split("\t")[0] for l in out.splitlines()[1:] if "\tdevice" in l]
    if not serials:
        return None
    usb = [s for s in serials if ":" not in s]
    return usb[0] if usb else serials[0]


def check_phone(cfg, serial):
    """Screen, stay-awake and the language slot -- the three that silently ruined a run."""
    items = []
    if not serial:
        items.append((ABSENT, "手机", "没连上：插 USB，或 adb connect <手机地址>:5555"))
        return items
    items.append((OK, "手机", "在 adb 上：%s" % serial))

    power = _sh([_adb(cfg), "-s", serial, "shell", "dumpsys power"])
    awake = "mWakefulness=Awake" in power
    items.append((OK if awake else TODO, "手机 · 屏幕",
                  "亮着" if awake else "灭着：按一下电源键点亮，别用音量键凑"))

    # 0 means the phone sleeps even while charging; the device suites then screenshot black.
    stay = _sh([_adb(cfg), "-s", serial, "shell", "settings", "get", "global",
                "stay_on_while_plugged_in"]).strip()
    awake_forever = stay not in ("", "0", "null")
    items.append((OK if awake_forever else TODO, "手机 · 充电不休眠",
                  "已开（%s）" % stay if awake_forever
                  else "没开：开发者选项 -> 充电时保持唤醒"))

    prefs = _sh([_adb(cfg), "-s", serial, "shell", "run-as", PHONE_PKG, "cat",
                 "shared_prefs/ds4ipad.xml"])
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


def ipad_foreground(cfg):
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
    ipad = cfg.get("ipad") or {}
    plink = cfg.get("plink") or r"C:\Program Files\PuTTY\plink.exe"
    if not (ipad.get("ip") and Path(plink).exists()):
        return None, "读不到日志心跳（缺 plink 或 ipad.ip）"
    cmd = ('date +%H:%M:%S; for d in /var/mobile/Containers/Data/Application/*/Documents; do '
           'if [ -f "$d/dsipad.log" ]; then tail -n 1 "$d/dsipad.log"; break; fi; done')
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


def check_ipad(cfg):
    """Reachability by the same packet the app uses, then whether the app is still awake."""
    items = []
    ip = (cfg.get("ipad") or {}).get("ip")
    if not ip:
        items.append((ABSENT, "iPad", "AGENTS.local.md 里没有 ipad.ip"))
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
    awake, detail = ipad_foreground(cfg)
    if awake is True:
        items.append((OK, "iPad · 前台", detail))
    elif awake is False:
        items.append((TODO, "iPad · 前台", detail))
    else:
        items.append((MANUAL, "iPad · 前台", detail))
    return items


def report(cfg=None):
    """Print the checklist; return the reasons device cases cannot run (empty when ready)."""
    cfg = cfg or _cfg()
    serial = phone_serial(cfg)
    items = check_phone(cfg, serial) + check_ipad(cfg)
    for state, name, detail in items:
        print("  %s %-16s %s" % (MARK[state], name, detail))
    blockers = ["%s：%s" % (n, d) for s, n, d in items if s in (TODO, ABSENT)]
    manual = [n for s, n, _ in items if s == MANUAL]
    if blockers:
        print("\n  先做完这些，真机用例才有意义：")
        for b in blockers:
            print("    - %s" % b)
    if manual:
        print("  无法远程判断，请本人确认：%s" % "、".join(manual))
    return blockers


def main():
    print("真机前置检查")
    blockers = report()
    if blockers:
        print("\n前置未就绪：%d 项要人先做" % len(blockers))
        return 2
    print("\n前置就绪")
    return 0


if __name__ == "__main__":
    sys.exit(main())