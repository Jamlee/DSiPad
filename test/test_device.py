# End-to-end on real hardware: two devices, no build step.
#
#   python -m pytest test\test_device.py
#
# Device addresses, passwords and host keys live in `.env` at the repo root (gitignored);
# none of them belongs in the repository. When a device is absent the suite skips and names
# what is missing — a skip is never a pass.

import json
import os
import re
import shutil
import socket
import subprocess
import time
from pathlib import Path

import pytest

import localenv

ROOT = Path(__file__).resolve().parent.parent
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
CONTRACT = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))


def need_ipad():
    if not IPAD.get("ip"):
        pytest.skip("no IPAD_IP in `.env` (addresses and passwords are not in the repo)")
    if not Path(PLINK).exists():
        pytest.skip("找不到 plink：%s" % PLINK)
    # A sleeping iPad answers nothing and plink burns its whole timeout per command, so probe
    # port 22 once and skip instead of failing on an absent device.
    s = socket.socket()
    s.settimeout(3)
    try:
        s.connect((IPAD["ip"], 22))
    except OSError as e:
        pytest.skip("iPad %s unreachable: %s" % (IPAD["ip"], e))
    finally:
        s.close()


def ssh(cmd, timeout=60):
    """Run one remote command, return stdout with plink's auth chatter filtered out.

    Same contract as bdd/paddev.ssh: a bounded wait, because an iPad that drops off Wi-Fi
    mid-run otherwise hangs every later call and turns one dead device into a stuck suite.
    Sixty seconds, not thirty: on this iPad a bare `true` costs 21–31 s end to end and almost
    all of it is plink's keyboard-interactive round trip (the shell itself starts in 40 ms).
    At 30 s ordinary `cat`/`ls` calls went red at random. A timeout is still reported as a
    failed check with a reason, never an endless wait.
    """
    try:
        r = subprocess.run([PLINK, "-ssh", "-hostkey", IPAD["hostkey"], "-pw", IPAD["password"],
                            "-batch", "root@" + IPAD["ip"], cmd],
                           capture_output=True, text=True, encoding="utf-8", errors="replace",
                           timeout=timeout)
    except subprocess.TimeoutExpired:
        raise RuntimeError("ssh to the iPad timed out after %ds (device asleep or off Wi-Fi?): %s"
                           % (timeout, cmd[:80]))
    return "\n".join(l for l in (r.stdout or "").splitlines()
                     if not re.search("authentication|prompts", l, re.I))


def udp_round_trip(ip, port, text, timeout=1.5):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    start = time.time()
    try:
        s.sendto(text.encode("utf-8"), (ip, port))
        data, _ = s.recvfrom(4096)
        return data.decode("utf-8", "replace").strip(), int((time.time() - start) * 1000)
    except OSError:
        return "", -1
    finally:
        s.close()


def icmp_ms(ip, tries=3):
    """Smallest ICMP round trip to the phone, or None when ping does not answer.

    This is the link floor, not a target: on this WiFi the phone answers ICMP in 295-446 ms
    because of power save, so a UDP budget taken from the wire alone would be measuring the
    access point rather than the app.
    """
    cmds = (["ping", "-n", str(tries), "-w", "1000", ip],
            ["ping", "-c", str(tries), "-W", "1", ip])
    for cmd in cmds:
        try:
            r = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
        except (FileNotFoundError, subprocess.TimeoutExpired):
            continue
        vals = [int(float(m)) for m in re.findall(r"time[=<]([\d.]+)\s*ms", r.stdout or "")]
        if vals:
            return min(vals)
    return None


@pytest.fixture(scope="module")
def phone():
    if not Path(ADB).exists():
        pytest.skip("找不到 adb：%s" % ADB)
    r = subprocess.run([ADB, "devices"], capture_output=True, text=True)
    serials = [line.split("\t")[0].strip() for line in (r.stdout or "").splitlines()
               if line.strip().endswith("device") and "\t" in line]
    want = localenv.get("PHONE_SERIAL")
    if want and want in serials:
        return want
    # An emulator on the same adb server would otherwise be taken for the phone. Its 9000 port
    # sits behind the emulator's NAT, so every case here would fail on the network instead of on
    # the app. AVD cases run in their own BDD section; this file wants the real handset.
    for serial in serials:
        model = subprocess.run([ADB, "-s", serial, "shell", "getprop", "ro.product.model"],
                               capture_output=True, text=True).stdout.strip()
        if (model.startswith("sdk_") or model.startswith("Android SDK built")
                or "emulator" in model.lower()):
            continue
        return serial
    pytest.skip("adb 里没有真机（只有模拟器：%s）" % (", ".join(serials) or "无"))


@pytest.fixture(scope="module")
def phone_ip(phone):
    r = subprocess.run([ADB, "-s", phone, "shell", "ip", "-f", "inet", "addr", "show", "wlan0"],
                       capture_output=True, text=True)
    m = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)", r.stdout or "")
    if not m:
        pytest.skip("手机上拿不到 wlan0 的 IP")
    return m.group(1)


@pytest.mark.epic("真机联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("真机场景")
@pytest.mark.title("iPad 守护进程活着")
@pytest.mark.description("dsipadd 进程数应为 1，rdmfi 插件在位。守护进程死了，iPad 一个包都收不到。")
@pytest.mark.description("dsipadd 进程数应为 1，rdmfi 插件在位。守护进程死了，iPad 一个包都收不到。")
def test_iPad守护进程活着():
    """iPad 上的转发守护进程活着：进程数 1，插件在位。"""
    need_ipad()
    txt = ssh('ps ax | grep "[c]himera/demo/dsipadd" | wc -l; '
              'ls /Library/MobileSubstrate/DynamicLibraries/rdmfi.dylib 2>/dev/null')
    nums = [l.strip() for l in txt.splitlines() if re.fullmatch(r"\s*\d+\s*", l)]
    assert nums and nums[0] == "1", "dsipadd 进程数应为 1，实际 %s" % (nums[0] if nums else "查不到")
    assert "rdmfi.dylib" in txt, "rdmfi 插件不在位"


@pytest.mark.epic("真机联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("真机场景")
@pytest.mark.title("iPad 9000 端口会应答")
@pytest.mark.description("向 iPad 的 9000 发 WHOAMI 加一个尾随空格（守护进程只认「前缀后面还有东西」），"
                    "应回 HERE …。手机就是靠这一步找到 iPad 的。")
def test_iPad_9000端口会应答():
    """手机要靠 9000 端口找到 iPad，找不到就一直停在「等待设备上线」。

    七个字节，不是六个：d_starts 要求前缀后面至少还有一个字节，六个字节的裸 WHOAMI
    会被当杂包扔掉，手机端看到的就是「没有回应」。"""
    need_ipad()
    reply, _ = udp_round_trip(IPAD["ip"], 9000, "WHOAMI ")
    assert reply.startswith("HERE "), "期望 HERE …，实际 %s" % (reply or "无应答")


@pytest.fixture(scope="module")
def installed(phone):
    """Skip the phone-side cases when the app is not installed at all.

    "Nothing answering on 9000" reads exactly like a broken protocol, but with no package on
    the phone there is nothing to answer with. That is an absent environment, not a defect,
    so it must skip and say why instead of turning the gate red.
    """
    r = subprocess.run([ADB, "-s", phone, "shell", "pm", "list", "packages", "com.jamlee.ds4ipad"],
                       capture_output=True, text=True)
    if "package:com.jamlee.ds4ipad" not in (r.stdout or ""):
        pytest.skip("com.jamlee.ds4ipad is not installed on the phone"
                    " (see docs/build.md: ColorOS refuses adb installs until it allows them)")
    return phone


@pytest.fixture(scope="module")
def foreground(installed):
    """Bring the app to the front: its UDP listener only runs while the process is visible.

    This file usually runs right after the UI cases, which close the activity, so the app is
    not in front when these cases get their turn. Wake the panel, start the app, then confirm
    through the window manager that it really is in front — an activity stuck behind a lock
    screen answers nothing, and that would read as a protocol failure instead of a setup one.
    """
    def focus():
        r = subprocess.run([ADB, "-s", installed, "shell", "dumpsys", "window"],
                           capture_output=True, text=True)
        for ln in (r.stdout or "").splitlines():
            if "mCurrentFocus" in ln:
                return ln
        return ""

    def sh(*args):
        subprocess.run([ADB, "-s", installed, "shell"] + list(args),
                       capture_output=True, text=True)

    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    sh("monkey", "-p", "com.jamlee.ds4ipad", "-c", "android.intent.category.LAUNCHER", "1")
    for _ in range(20):
        if "com.jamlee.ds4ipad" in focus():
            time.sleep(1.0)
            return installed
        time.sleep(0.5)
    pytest.skip("could not bring com.jamlee.ds4ipad to the foreground (panel off or a dialog"
                " on top); the UDP listener only runs while the app is visible")


@pytest.mark.epic("真机联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("真机场景")
@pytest.mark.title("手机 PING 回 PONG")
@pytest.mark.description("手机前台时 PING 0 必须回 PONG 0；最快往返不得超过 ICMP 链路基线加 150ms，"
                    "这条看的是应用没被卡住，而不是 WiFi 本身有多快。")
def test_手机PING回PONG(foreground, phone_ip):
    """手机前台时 PING 0 必须回 PONG 0，且不带额外卡顿。"""
    # The first datagram after the app reaches the foreground pays for ARP, socket wake-up and
    # a doze exit (measured 862 ms), so the best of three is compared, not the first one.
    best = -1
    for _ in range(3):
        reply, ms = udp_round_trip(phone_ip, 9000, "PING 0")
        assert reply == "PONG 0", "期望 PONG 0，实际 %s" % (reply or "无应答")
        if ms >= 0 and (best < 0 or ms < best):
            best = ms
    base = icmp_ms(phone_ip)
    # This WiFi link answers ICMP in 295-446 ms (power save), so the budget is the measured
    # floor plus room for the app, never a bare 200 ms that no reply could ever meet.
    budget = base + 150 if base is not None else 600
    assert best <= budget, "最快往返 %d ms，超过预算 %d ms（ICMP 基线 %s ms）" % (best, budget, base)


@pytest.mark.epic("真机联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("真机场景")
@pytest.mark.title("手机上装的就是这一版")
@pytest.mark.description("手机上装的 versionName 要等于仓库登记值。改完忘了重装时表现和没改一样，最容易自我误判。")
def test_手机上装的就是这一版(installed):
    """改完代码忘了重装，表现和没改一样，极容易自我误判。"""
    r = subprocess.run([ADB, "-s", installed, "shell", "dumpsys", "package", "com.jamlee.ds4ipad"],
                       capture_output=True, text=True)
    m = re.search(r"versionName=(\S+)", r.stdout or "")
    assert m, "手机上读不到 versionName"
    assert m.group(1) == CONTRACT["version"]["name"], \
        "手机上装的是 %s，仓库是 %s" % (m.group(1), CONTRACT["version"]["name"])

def app_log_lines():
    """Full DsiPad app log on the iPad, or None when the app has never run.

    The container UUID changes whenever the app is reinstalled, so the path is discovered
    instead of hard-coded.
    """
    path = ssh('ls -t /var/mobile/Containers/Data/Application/*/Documents/dsipad.log '
               '2>/dev/null | head -1').strip()
    if not path:
        return None, ""
    return path, ssh('cat "%s"' % path)


def send_packets(ip, port, lines, gap=0.12):
    """Fire plain text datagrams, no reply expected (these are one-way mirror frames)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        for ln in lines:
            s.sendto(ln.encode("utf-8"), (ip, port))
            time.sleep(gap)
    finally:
        s.close()


@pytest.mark.epic("真机联调")
@pytest.mark.feature("屏幕手柄")
@pytest.mark.suite("真机场景")
@pytest.mark.title("屏幕手柄的包会在 iPad 上长出一张卡")
@pytest.mark.description("从测试机向 iPad 的 9000 发一串 V 口的 DS4P 帧，iPad 的「卡片集合」日志里必须出现 "
                    "virtV。这条盯的就是「打开虚拟手柄，iPad 上什么都没有」：包到了却没建卡。")
def test_屏幕手柄会在iPad上建卡():
    """虚拟手柄的帧到达 iPad 后必须进入卡片集合，而不是只被转发。"""
    need_ipad()
    if ssh('ps ax | grep "[D]siPad.app/DsiPad" | wc -l').strip() in ("", "0"):
        pytest.skip("DsiPad 没有在 iPad 上运行，卡片集合不会刷新（App 只能手点启动）")
    path, before = app_log_lines()
    if path is None:
        pytest.skip("iPad 上没有 dsipad.log（DsiPad 从未启动过）")

    frames = ["DS4P 1 %d 0 0.000 0.000 0.000 0.000 0.000 0.000 0 0 V" % i for i in range(6)]
    send_packets(IPAD["ip"], 9000, frames)

    deadline = time.time() + 5
    last = ""
    while time.time() < deadline:
        _, now = app_log_lines()
        hits = [l for l in now.splitlines() if "卡片集合" in l and "virtV" in l]
        if hits:
            last = hits[-1].strip()
            break
        time.sleep(0.5)
    assert last, ("iPad 的卡片集合日志里没有 virtV，V 口帧没有建卡。"
                  "最近一条卡片集合：%s" % (_recent_card_line() or "无"))


def _recent_card_line():
    _, now = app_log_lines()
    hits = [l.strip() for l in now.splitlines() if "卡片集合" in l]
    return hits[-1] if hits else ""


@pytest.mark.epic("真机联调")
@pytest.mark.feature("设备应答")
@pytest.mark.suite("真机场景")
@pytest.mark.title("OPEN 包由守护进程执行")
@pytest.mark.description("向 9000 发 OPEN com.example.dsipad，守护进程日志必须记一条 -> ok。"
                    "PS / Xbox 键开关 RetroArch 走的就是这条路，这是它能用的下限。")
def test_OPEN包由守护进程执行():
    """PS / Xbox 键靠守护进程拉前台，先把这条路钉住。"""
    need_ipad()
    mark = ssh('wc -l < /chimera/demo/dsipadd.log 2>/dev/null').strip()
    if not mark.isdigit():
        pytest.skip("iPad 上没有 dsipadd.log（守护进程从未启动过）")
    send_packets(IPAD["ip"], 9000, ["OPEN com.example.dsipad"], gap=0)

    deadline = time.time() + 5
    got = ""
    while time.time() < deadline:
        tail = ssh('tail -n +%d /chimera/demo/dsipadd.log' % (int(mark) + 1))
        hits = [l for l in tail.splitlines() if "OPEN com.example.dsipad" in l]
        if hits:
            got = hits[-1].strip()
            break
        time.sleep(0.5)
    assert got.endswith("-> ok"), "守护进程没有执行 OPEN，日志：%s" % (got or "无新增行")
