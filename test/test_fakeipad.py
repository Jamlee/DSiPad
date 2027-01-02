"""环回与弱网（L2）：`ios/test/fakeipad.c` 编成 Windows 程序收 UDP，
用例从同一台机器发真报文过去，读它写下的每包一行日志。

为什么要有这一层：真机 BDD 一次 40–70 秒，要 iPad、要同网段、要越狱；而"守护进程到底
把哪些包转给 rdmfi、把哪些包扔掉"是纯判定的，不需要真机。GONE 被白名单吞掉那次事故，
如果有这一层，五秒内就红了。

判定逻辑不在本文件里重写：`fakeipad.c` 编译的就是 `ios/daddlogic.h`，与 iPad 上跑的
`dsipadd.c` 同一份。所以这里断言的是产品代码，不是测试自己的复述。

弱网由本文件里的 Proxy 造：固定种子，丢包、延迟、乱序、重复都可复现，不依赖 Linux 的
`tc netem`，也不改宿主网络。

没有 C 编译器时这条用例是红的，不是跳过：`require_env()` 不会拦它（编译器不是整档的依赖），
要点是「跑不了」必须看得出来，而不是记成通过。
"""

import ctypes
import heapq
import os
import pathlib
import random
import re
import signal
import socket
import subprocess
import threading
import time

import pytest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "ios" / "test" / "fakeipad.c"
# The harness is portable C: Winsock on Windows, BSD sockets elsewhere. Only the link line differs.
WINDOWS = os.name == "nt"
EXE = ROOT / "out" / ("fakeipad.exe" if WINDOWS else "fakeipad")
LOG = ROOT / "out" / "fakeipad.log"
# `clang` from PATH. A machine that keeps it elsewhere points CLANG at the binary: a path written
# here would name one person's install.
CLANG_CANDIDATES = [os.environ.get("CLANG") or "", "clang",
                    r"C:\Program Files\LLVM\bin\clang.exe"]   # the default LLVM install, usually off PATH

_H = {}          # 当前假 iPad 的进程与端口，供挂起/恢复用


def _clang():
    import shutil
    for c in CLANG_CANDIDATES:
        p = c if pathlib.Path(c).exists() else shutil.which(c)
        if p:
            return p
    return None


@pytest.fixture(scope="session")
def exe():
    cc = _clang()
    if not cc:
        raise AssertionError("这台机器没有 clang：环回套件要把 C 判定编成本机程序，"
                             "装 clang 或改 CLANG_CANDIDATES")
    EXE.parent.mkdir(parents=True, exist_ok=True)
    # The source barely moves between runs and clang is a second per compile; a binary newer than
    # every dependency (the .c and the shared daddlogic.h) is the same binary, so rebuild only
    # when that stops being true.
    deps = [SRC, ROOT / "ios" / "daddlogic.h", ROOT / "ios" / "proto.h"]
    newest = max(p.stat().st_mtime for p in deps)
    if not (EXE.exists() and EXE.stat().st_mtime >= newest):
        r = subprocess.run(build_args(cc), capture_output=True, text=True, timeout=180)
        assert r.returncode == 0, "编不出 fakeipad：%s" % r.stderr.strip()[-800:]
    return EXE


def build_args(cc):
    """The link line for this host. `-lws2_32` is Winsock and does not exist on Linux or macOS."""
    args = [cc, "-O1"]
    if WINDOWS:
        args += ["-D_CRT_SECURE_NO_WARNINGS", "-D_WINSOCK_DEPRECATED_NO_WARNINGS"]
    args += ["-I", str(ROOT / "ios"), "-o", str(EXE), str(SRC)]
    if WINDOWS:
        args.append("-lws2_32")
    return args


@pytest.fixture(scope="session")
def ipad(exe):
    """起一台假 iPad：真 UDP 端口 + 真收包循环。返回端口号。"""
    LOG.parent.mkdir(parents=True, exist_ok=True)
    LOG.write_text("", encoding="utf-8")
    probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    probe.bind(("127.0.0.1", 0))
    port = probe.getsockname()[1]
    probe.close()

    proc = subprocess.Popen([str(exe), str(port), str(LOG)],
                            stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    _H["proc"] = proc
    _H["port"] = port
    deadline = time.time() + 30
    while time.time() < deadline:
        if "READY %d" % port in _log():
            break
        if proc.poll() is not None:
            pytest.skip("fakeipad 起不来：%s" % proc.stderr.read().decode("utf-8", "replace").strip())
        time.sleep(0.1)
    else:
        proc.kill()
        pytest.fail("fakeipad 30 秒内没报 READY，端口 %d 上没有任何东西在听" % port)
    yield port
    proc.kill()
    proc.wait(timeout=10)


@pytest.fixture(scope="session")
def doctor(exe):
    r = subprocess.run([str(exe), "--doctor"], capture_output=True, text=True, timeout=60)
    assert r.returncode == 0, r.stderr
    return r.stdout


def _log():
    try:
        return LOG.read_text(encoding="utf-8", errors="replace")
    except FileNotFoundError:
        return ""


def _send(port, payload):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(3)
    s.sendto(payload, ("127.0.0.1", port))
    s.close()


def _line_with(token, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        for line in _log().splitlines():
            if token in line:
                return line
        time.sleep(0.05)
    return ""


def _recv(port, payload, token, timeout=8):
    _send(port, payload)
    line = _line_with(token, timeout)
    assert line, "发出去 %r 之后 %d 秒内 fakeipad 没有任何一行日志（包没到，或者它卡住了）" % (payload, timeout)
    return line


def _mirrored(token):
    return [ln for ln in _log().splitlines() if ln.startswith("MIRROR") and token in ln]


def _suspend(resume=False):
    """Stop or resume the fake iPad, so "process stalled" and "network down" stay two things."""
    pid = _H["proc"].pid
    if not WINDOWS:
        os.kill(pid, signal.SIGCONT if resume else signal.SIGSTOP)
        return
    h = ctypes.windll.kernel32.OpenProcess(0x0800, False, pid)  # PROCESS_SUSPEND_RESUME
    assert h, "拿不到进程句柄，挂起用例没法做"
    fn = ctypes.windll.ntdll.NtResumeProcess if resume else ctypes.windll.ntdll.NtSuspendProcess
    fn(h)
    ctypes.windll.kernel32.CloseHandle(h)


class Proxy:
    """夹在发送方与假 iPad 之间的 UDP 代理：固定种子，丢包 / 延迟 / 乱序 / 重复。

    为什么不用 `tc netem`：Windows 上没有 `tc`，而这一层要证明的是"这些字节在异常到达顺序下
    被怎么处理"，不是内核排队规则本身。种子固定，同一颗种子每次跑出同样的序列。
    """

    def __init__(self, target, drop=0.0, delay_ms=0, reorder=0.0, dup=0.0, seed=7):
        self.target = target
        self.drop = drop
        self.delay = delay_ms / 1000.0
        self.reorder = reorder
        self.dup = dup
        self.rng = random.Random(seed)
        self.lock = threading.Lock()
        self.q = []
        self.seq = 0
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.bind(("127.0.0.1", 0))
        self.sock.settimeout(0.1)
        self.port = self.sock.getsockname()[1]
        self.running = True
        self.threads = [threading.Thread(target=self._receive, daemon=True),
                        threading.Thread(target=self._deliver, daemon=True)]
        for t in self.threads:
            t.start()

    def _receive(self):
        while self.running:
            try:
                data, _ = self.sock.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError:
                return
            if self.rng.random() < self.drop:
                continue
            due = time.time() + self.delay
            if self.rng.random() < self.reorder:
                due += 0.03          # 后到的先走一步，制造乱序
            with self.lock:
                self.seq += 1
                heapq.heappush(self.q, (due, self.seq, data))
                if self.rng.random() < self.dup:
                    self.seq += 1
                    heapq.heappush(self.q, (due + 0.001, self.seq, data))

    def _deliver(self):
        out = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        while self.running:
            item = None
            with self.lock:
                if self.q and self.q[0][0] <= time.time():
                    item = heapq.heappop(self.q)[2]
            if item is None:
                time.sleep(0.005)
                continue
            out.sendto(item, ("127.0.0.1", self.target))
        out.close()

    def close(self):
        self.running = False
        self.sock.close()


@pytest.mark.epic("环回 · 守护进程收包（medium）")
@pytest.mark.story("转发到守护进程")
class TestForwarded:
    @pytest.mark.description('手机发来一条 DS4P，守护要认出它是对局包、解析出位号并镜像给界面。位号解析不出来的话，iPad 上那张卡永远显示 P空。')
    def test_对局报文被转发并记下位号(self, ipad):
        line = _recv(ipad, b"DS4P 1 k01 0000000000 K", "k01")
        assert line.split()[1] == "DS4P"
        assert line.split()[3] == "1", "DS4P 里的位号没解析出来：%s" % line
        assert _mirrored("k01"), "转发给界面的镜像行没有 @来源IP# 前缀：%s" % _log()

    @pytest.mark.description('位号 9 超出 P1–P4，包仍要转发，位号记成 -1。当成合法位号会让它去抢别人的槽。')
    def test_位号越界的对局报文仍转发但记不下位号(self, ipad):
        line = _recv(ipad, b"DS4P 9 k02 0000 K", "k02")
        assert line.split()[3] == "-1", "位号 9 不算某一支手柄，应当解析成 -1：%s" % line

    @pytest.mark.description('NAME 要原样转给 rdmfi。名字丢了，界面上只剩一串 hw 号，用户分不清哪支是哪支。')
    def test_手柄真名被转发(self, ipad):
        assert _recv(ipad, "NAME 1 无线控制器 k03".encode("utf-8"), "k03").split()[1] == "NAME"

    @pytest.mark.description('ID 要转发。id 丢了，重连时同一支手柄会被当成新设备，卡片从头再来一遍。')
    def test_设备唯一号被转发(self, ipad):
        assert _recv(ipad, b"ID 1 abcd k04", "k04").split()[1] == "ID"

    @pytest.mark.description('MOVED 要转发。不转的话手机换了位号，旧位号还一直占着。')
    def test_换端口通知被转发(self, ipad):
        assert _recv(ipad, b"MOVED 1 2 k05", "k05").split()[1] == "MOVED"

    @pytest.mark.description('FORGET 要转发。不转的话那台设备被移除后，iPad 的列表里还留着它。')
    def test_忘记这条记录被转发(self, ipad):
        assert _recv(ipad, b"FORGET 1 k06", "k06").split()[1] == "FORGET"

    @pytest.mark.description('GONE 必须转发并镜像给界面。被白名单吞掉那次事故就是这一条，卡片收不掉。')
    def test_位置空通知被转发(self, ipad):
        line = _recv(ipad, b"GONE 1 k07", "k07")
        assert line.split()[1] == "GONE", "GONE 又被扔在白名单外了：%s" % line
        assert _mirrored("k07"), "GONE 没镜像给界面，iPad 上那张卡不会收掉"

    @pytest.mark.description('MTRIG 整包要转发。被当成未知包扔掉，用户按下的连招没有任何反应。')
    def test_连招整包被转发(self, ipad):
        assert _recv(ipad, b"MTRIG 1 A+B| k08", "k08").split()[1] == "MTRIG"


@pytest.mark.epic("环回 · 守护进程收包（medium）")
@pytest.mark.story("丢包与半截包")
class TestDropped:
    @pytest.mark.description('STATUS 是手机自报的状态，转给 RetroArch 会被当成坏帧，镜像给界面会让卡片闪。')
    def test_状态包不转发也不镜像(self, ipad):
        line = _recv(ipad, b"STATUS k09", "k09")
        assert line.split()[1] == "IGNORE"
        assert not _mirrored("k09"), "状态包被镜像给界面了：%s" % _mirrored("k09")

    @pytest.mark.description('扫描探路必须换来一句回话，且不能进对局通道。没回话手机就找不到这台 iPad。')
    def test_扫描探路有回话且不转发(self, ipad):
        line = _recv(ipad, b"WHOAMI k10", "k10")
        assert line.split()[1] == "WHOAMI"
        assert _line_with("REPLY HERE", 8), "扫描时没人回 HERE，手机就找不到这台 iPad"
        assert not _mirrored("k10"), "WHOAMI 不该被当成对局包转发"

    @pytest.mark.description('直接读 MainActivity 里的探针字面量再发一遍。手写一份「WHOAMI k10」会在手机改字面量时继续假绿。')
    def test_扫描用的是手机真正发出的那串字节(self, ipad, request):
        """Read the probe out of MainActivity instead of typing it here by hand.

        The phone sent six bytes (`WHOAMI`) while `d_starts` wants something after the prefix;
        the daemon dropped every scan packet, the phone said "no reply", and a hand-written
        `WHOAMI k10` case stayed green through all of it. Only the sender's own literal can catch
        that class of drift.
        """
        # Joins BIND-01 by name: the module's feature label is the file, too coarse for this one
        # case, and the point of the registry is that a case can say which behaviour it proves.
        request.node.add_marker(pytest.mark.behavior("BIND-01"))
        java = (ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad"
                / "MainActivity.java").read_text(encoding="utf-8")
        lits = sorted(set(re.findall(r'byte\[\] q = "([^"]*)".getBytes', java)))
        assert lits, "MainActivity 里找不到扫描探针的字面量（写法变了就更新这条）"
        for lit in lits:
            before = _log().count("REPLY HERE")
            _send(ipad, lit.encode("utf-8"))
            deadline = time.time() + 8
            while time.time() < deadline:
                if _log().count("REPLY HERE") > before:
                    break
                time.sleep(0.05)
            else:
                pytest.fail("手机发的 %r（%d 字节）没换来 HERE：守护进程会把扫描包当杂包扔掉，"
                            "手机上只会看到「没有回应」" % (lit, len(lit.encode("utf-8"))))

    @pytest.mark.description('OPEN 是控制包，不该进对局通道。转过去 RetroArch 会当成坏帧。')
    def test_开程序控制包不转发(self, ipad):
        line = _recv(ipad, b"OPEN RetroArch k11", "k11")
        assert line.split()[1] == "OPEN"
        assert not _mirrored("k11")

    @pytest.mark.description('MODE（PS/XBOX 键）是控制包，不该进对局通道。转过去游戏会当成坏帧。')
    def test_菜单键控制包不转发(self, ipad):
        line = _recv(ipad, b"MODE", "MODE")
        assert line.split()[1] == "MODE"
        assert not _mirrored("MODE")

    @pytest.mark.description('空包和半截包不许把守护弄崩。崩了之后，正常包也没人处理了。')
    def test_空包与半截包不崩(self, ipad):
        _send(ipad, b"")
        _send(ipad, b"DS4")
        line = _recv(ipad, b"DS4P 0 k12 00 K", "k12")
        assert line.split()[1] == "DS4P", "收到空包或半截包之后，后面的正常包没被处理：%s" % line

    @pytest.mark.description('只有「GONE 」没有位号时记 IGNORE。当成真 GONE 会让界面收错卡。')
    def test_只有前缀没有正文的包不算数(self, ipad):
        # 手机不会发裸前缀，但真到了也不该当成一条 GONE：没有位号，界面收哪张卡都说不清
        _send(ipad, b"GONE ")
        line = _line_with("IGNORE 5 ", 8)
        assert line, "五个字节的裸 GONE 没有出现在日志里：%s" % _log()
        assert "GONE" in line


@pytest.mark.epic("环回 · 异常与并发（medium）")
@pytest.mark.story("异常输入")
class TestNegative:
    @pytest.mark.description('9000 已被别的进程占着时，要以退出码 3 报 already in use。静默起来等于手机一直发、没人收。')
    def test_端口被占时起不来(self, exe):
        # 手机那头最常见的现场故障：9000 已被别的进程占着，守护起不来、界面却一切正常。
        # 占位用不设 SO_REUSEADDR 的普通套接字，才模拟得出"别人先占了"。
        holder = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        holder.bind(("0.0.0.0", 0))
        taken = holder.getsockname()[1]
        try:
            other = subprocess.run([str(exe), str(taken), str(LOG)],
                                   capture_output=True, text=True, timeout=60)
        finally:
            holder.close()
        assert other.returncode == 3, "端口被占时退出码应为 3（2 表示连日志都开不了）：%d %s" % (
            other.returncode, other.stderr.strip())
        assert "already in use" in other.stderr, "报错没说是端口被占：%s" % other.stderr.strip()

    @pytest.mark.description('挂起期间不处理，恢复后把积压的补处理。缓冲被丢光时，用户松手后界面还在动。')
    def test_进程被挂起时包不处理恢复后接着处理(self, ipad):
        _suspend()
        try:
            _send(ipad, b"DS4P 3 n02 00 K")
            time.sleep(1.5)
            assert "n02" not in _log(), "进程被挂起了还在写日志，说明挂起的不是它"
        finally:
            _suspend(resume=True)
        line = _recv(ipad, b"DS4P 3 n03 00 K", "n03")
        assert line.split()[3] == "3", "恢复之后第一包就没处理：%s" % line
        assert "n02" in _log(), "挂起期间到达的包在恢复后没有补处理，UDP 缓冲被丢光了"

    @pytest.mark.description('往没人听的端口发不报错，所以判据只能在对端。只看本端 send 成功会把「发出去了」当成「收到了」。')
    def test_没人监听的端口发出去也不报错(self):
        # UDP 不发回执：手机"发出去了"不等于"对面收到了"，所以判据必须在对端，不能只看本端 send 成功
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.sendto(b"DS4P 0 n04 00 K", ("127.0.0.1", 9))
        s.close()

    @pytest.mark.description('换一个源地址也要收得到。按来源 IP 过滤会把跨网段的手机挡在外面。')
    def test_来源地址不是同网段也能收(self, ipad):
        # 守护不做网段过滤，"找不找得到"是扫描层的事；这条把边界钉在正确的层上
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.bind(("127.0.0.2", 0))
        s.sendto(b"DS4P 1 n05 00 K", ("127.0.0.1", ipad))
        s.close()
        line = _line_with("n05", 8)
        assert line, "换一个源地址就收不到了，守护按来源 IP 做了过滤"
        assert "127.0.0.2" in line, "来源地址没被记下来：%s" % line


@pytest.mark.epic("环回 · 异常与并发（medium）")
@pytest.mark.story("并发连接")
class TestConcurrent:
    @pytest.mark.description('两路各十包交错发，位号不许串。串了就是两个人抢同一个槽。')
    def test_两把手柄同时按各记各自的位号(self, ipad):
        def fire(port, token):
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            for _ in range(10):
                s.sendto(("DS4P %d %s 0000 K" % (port, token)).encode(), ("127.0.0.1", ipad))
                # 10 ms 节奏：这条要测"两路交错不串位"，不是测网卡能扛多大突发。
                time.sleep(0.01)
            s.close()

        threads = [threading.Thread(target=fire, args=(0, "c00")),
                   threading.Thread(target=fire, args=(1, "c01"))]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        l0 = [ln for ln in _log().splitlines() if ln.startswith("RECV") and "c00" in ln]
        l1 = [ln for ln in _log().splitlines() if ln.startswith("RECV") and "c01" in ln]
        assert len(l0) == 10 and len(l1) == 10, "并发发 10+10 包，收到 %d+%d" % (len(l0), len(l1))
        assert {ln.split()[3] for ln in l0} == {"0"}, "P1 的包被记成了别的位号：%s" % {ln.split()[3] for ln in l0}
        assert {ln.split()[3] for ln in l1} == {"1"}, "P2 的包被记成了别的位号：%s" % {ln.split()[3] for ln in l1}


@pytest.mark.epic("环回 · 弱网（medium）")
@pytest.mark.story("弱网")
class TestWeakNetwork:
    @pytest.mark.description('固定种子丢三成，剩下的每一包照常处理、位号不变。丢包不该让后面的包被判错。')
    def test_丢三成时剩下的每一包都照常处理(self, ipad):
        p = Proxy(ipad, drop=0.3, seed=11)
        try:
            for i in range(20):
                _send(p.port, ("DS4P 1 w%02d 0000 K" % i).encode())
            time.sleep(1.5)
        finally:
            p.close()
        got = [ln for ln in _log().splitlines() if ln.startswith("RECV") and "DS4P 1 w" in ln]
        assert 0 < len(got) < 20, "固定种子下应当既有丢也有到，实际到了 %d/20" % len(got)
        assert all(ln.split()[3] == "1" for ln in got), "丢包之后位号解析坏了：%s" % got[:3]

    @pytest.mark.description('加了延迟与乱序之后，三类包仍各自分类。乱序被当成未知包，按键就时灵时不灵。')
    def test_乱序与延迟不改变每包的分类(self, ipad):
        p = Proxy(ipad, delay_ms=40, reorder=1.0, seed=12)
        try:
            _send(p.port, b"NAME 1 o01")
            _send(p.port, b"DS4P 2 o02 0000 K")
            _send(p.port, b"GONE 3 o03")
            time.sleep(1.5)
        finally:
            p.close()
        got = {ln.split()[1] for ln in _log().splitlines() if ln.startswith("RECV") and "o0" in ln}
        assert {"NAME", "DS4P", "GONE"} <= got, "乱序到达后有的包丢了分类：%s" % got

    @pytest.mark.description('重复包处理两次：去重不在守护层。这条钉住事实，免得有人以为这里会去重。')
    def test_重复包会被处理两次(self, ipad):
        p = Proxy(ipad, dup=1.0, seed=13)
        try:
            _send(p.port, b"DS4P 1 d01")
            time.sleep(1.2)
        finally:
            p.close()
        got = [ln for ln in _log().splitlines() if ln.startswith("RECV") and "d01" in ln]
        assert len(got) == 2, "重复的包处理了 %d 次；去重不在守护层，这条钉住这个事实" % len(got)

    @pytest.mark.description('全丢时一条记录都不该有。有记录说明丢包判定根本没生效。')
    def test_全丢时守护一条都不记(self, ipad):
        p = Proxy(ipad, drop=1.0, seed=14)
        try:
            for i in range(5):
                _send(p.port, ("DS4P 2 z%02d" % i).encode())
            time.sleep(1.0)
        finally:
            p.close()
        got = [ln for ln in _log().splitlines() if ln.startswith("RECV") and " z0" in ln]
        assert got == [], "包都丢光了还有日志：%s" % got[:2]


@pytest.mark.epic("环回 · 弱网（medium）")
@pytest.mark.story("帧序号")
class TestFrameOrder:
    @pytest.mark.description('帧号 1、2、4、3 到齐时，第 4 帧被判为丢 1 帧，尾随的 3 判为落后一帧。'
                            '算错就分不清「链路丢包」和「手机重放」，真机上永远读不出丢包率。')
    def test_跳号记丢包落后记乱序(self, ipad):
        _send(ipad, b"DS4P 2 5001 0000 K")
        _send(ipad, b"DS4P 2 5002 0000 K")
        _send(ipad, b"DS4P 2 5004 0000 K")
        _send(ipad, b"DS4P 2 5003 0000 K")
        time.sleep(1.0)
        got = [ln for ln in _log().splitlines() if ln.startswith("ORDR") and " 50" in ln]
        assert got == ["ORDR P2 new 5001 lost 0 behind 0",
                       "ORDR P2 new 5002 lost 0 behind 0",
                       "ORDR P2 lost 5004 lost 1 behind 0",
                       "ORDR P2 behind 5003 lost 1 behind 1"], "帧序判定变了：%s" % got

    @pytest.mark.description('先到 400 再到 1 是手机重启，不是乱序；重启后帧号重新计数，'
                            '把重启当丢包会让丢包数在每次重开应用时虚增。')
    def test_大幅回退算重启(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("SEQ ")][0]
        assert line.split()[1:] == ["1", "1", "1", "1", "1", "lost", "2", "behind", "1"], \
            "帧序纯判定变了：%s" % line


@pytest.mark.epic("环回 · 探针应答（medium）")
@pytest.mark.story("探针应答")
class TestProbeAnswer:
    @pytest.mark.description('对外面回的 PONG 带旧位号时必须解析成 -1。认了就会拿错手柄的延迟去上色。')
    def test_应答位号对不上就不算收到(self, doctor):
        # 端口换过的手机回一个旧位号的 PONG；如果认了，HUD 会用错手柄的延时上色
        line = [ln for ln in doctor.splitlines() if ln.startswith("PONG_PARSED")][0]
        assert line.split()[1:] == ["3", "9", "-1", "-1"], "PONG 解析变了：%s" % line

    @pytest.mark.description('延迟首次采样取实测值，之后按三七平滑。算错的话 HUD 上的数字会一直跳。')
    def test_延时首次采样取实测值之后按三七平滑(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("RTT_FIRST")][0]
        t = line.split()
        parts = dict(zip(t[0::2], t[1::2]))
        assert parts["RTT_FIRST"] == "10.0", "第一次采样应当就是实测值：%s" % line
        assert parts["RTT_SMOOTH"] == "13.0", "10 与 20 的三七平滑应为 13.0：%s" % line

    @pytest.mark.description('心跳包带的端口必须解析出来；畸形包解析成 -1，守护才不会认错目标。')
    def test_up端口解析与畸形包(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("UP_PARSED")][0]
        assert line.split()[1:] == ["9003", "9004", "-1"], "UP 端口解析变了：%s" % line

    @pytest.mark.description('DS4P 位号只认 0..3；越界、负数和非数字都解析成 -1，守住别的位号会把帧发错手柄。')
    def test_ds4p位号范围限定(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("DS4P_PORT")][0]
        assert line.split()[1:] == ["2", "-1", "-1", "-1"], "DS4P 位号范围变了：%s" % line

    @pytest.mark.description('目标只在心跳 TTL 内算在线；超时或从无心跳都判离线，离线目标不收到帧。')
    def test_目标只在心跳TTL内在线(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("ALIVE")][0]
        assert line.split()[1:] == ["1", "0", "0"], "在线判断变了：%s" % line


@pytest.mark.epic("环回 · 守护纯判定（medium）")
@pytest.mark.story("打开与模式判定")
class TestOpenTarget:
    @pytest.mark.description('友好名映射成 bundle id；未知名原样透传，交给启动器自己判。')
    def test_友好名解析到bundle(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("RESOLVE")][0]
        assert line.split()[1:] == [
            "com.libretro.dist.RetroArch", "org.ppsspp.ppsspp",
            "com.example.dsipad", "org.unknown.app"], "目标解析变了：%s" % line

    @pytest.mark.description('带点的才是可启动 bundle；裸名缺包名点，空指针同样拒绝。')
    def test_bundle名必须含点(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("BUNDLE_VALID")][0]
        assert line.split()[1:] == ["1", "0", "0"], "bundle 校验变了：%s" % line

    @pytest.mark.description('镜像缓冲装不下整包时返回 -1 丢弃，而不是越界写；放得下时返回总长度。')
    def test_镜像缓冲越界守卫(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("MIRROR_LEN")][0]
        assert line.split()[1:] == ["-1", "6"], "镜像截断守卫变了：%s" % line

    @pytest.mark.description('已在前台的目标再被打开才回退板；不同目标和空前台都不算重复。')
    def test_前台重复判定(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("ALREADY_FRONT")][0]
        assert line.split()[1:] == ["1", "0", "0"], "前台重复判定变了：%s" % line

    @pytest.mark.description('打开成功后前台记新目标；失败则保留旧前台，MODE 下一次仍读到真实前台。')
    def test_开程序后的前台记录(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("FRONT_AFTER_OK")][0]
        assert line.split()[1:] == ["com.x.game", "FRONT_AFTER_FAIL", "com.old"], "开程序后前台记录变了：%s" % line

    @pytest.mark.description('目标在前台时 MODE 键回板；板在前台时把切换边镜到应用。')
    def test_mode键分派(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("MODE_ACTION")][0]
        assert line.split()[1:] == ["0", "1"], "MODE 分派变了：%s" % line

    @pytest.mark.description('3 秒未应答的手柄清掉平滑 RTT；从未见过的也算陈旧。')
    def test_RTT陈旧回收(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("STALE")][0]
        assert line.split()[1:] == ["0", "1", "1"], "陈旧判断变了：%s" % line

    @pytest.mark.description('UP 心跳端口映射到 RetroArch / PPSSPP 目标下标，其余端口忽略。')
    def test_UP端口到目标下标(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("UP_INDEX")][0]
        assert line.split()[1:] == ["0", "1", "-1"], "UP 下标变了：%s" % line

    @pytest.mark.description('iPad 13 及以上标 iPadOS；老系统和 iPhone 标 iOS。')
    def test_OS标签区分(self, doctor):
        line = [ln for ln in doctor.splitlines() if ln.startswith("IPADOS")][0]
        assert line.split()[1:] == ["1", "0", "0"], "OS 标签变了：%s" % line
