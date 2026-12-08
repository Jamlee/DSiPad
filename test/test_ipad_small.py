# Small cases for the iPad-side pure logic, compiled with clang and run on the Mac.
#
# There is no Xcode project, so the cases are plain Objective-C against `ios/DsiPad/dslogic.h`
# (the app) and `ios/rdlogic.h` (the RetroArch tweak) — the same headers the product compiles.
# The Mac is the only host: it is the toolchain that compiles this code, and nothing here needs
# the iPad itself. No Mac answering is a skip with a reason, never a silent pass.

import re
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))

import localenv  # noqa: E402

SRC_DIR = ROOT / "ios" / "DsiPad"
TEST_SRC = ROOT / "ios" / "test" / "LogicTest.m"
AREAS = ["index:", "probe:", "lang:", "ips:", "pad:", "macro:", "hud:", "wire:"]

CFG = localenv.load()
MAC = CFG.get("mac") or {}
PLINK = Path(CFG.get("plink") or r"C:\Program Files\PuTTY\plink.exe")
PSCP = PLINK.with_name("pscp.exe")
SSH = shutil.which("ssh") or r"C:\Windows\System32\OpenSSH\ssh.exe"
SCP = shutil.which("scp") or r"C:\Windows\System32\OpenSSH\scp.exe"
MAC_DIR = "dsipad-logic"


def _key():
    """`mac.key` wins over `mac.password`: PuTTY 0.85 cannot read an OpenSSH key at all, so a key
    means the system ssh/scp, a password keeps the old plink/pscp path."""
    k = MAC.get("key")
    return str(k) if k else ""


def _run(argv, timeout):
    r = subprocess.run([str(a) for a in argv], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout)
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def _clean(text):
    return "\n".join(l for l in (text or "").splitlines()
                     if not re.search("authentication|prompts", l, re.I))


def mac_ssh(cmd, timeout=120):
    if _key():
        return _run([SSH, "-i", _key(), "-p", MAC.get("port", 22),
                     "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=accept-new",
                     "-o", "ConnectTimeout=10",
                     "%s@%s" % (MAC.get("user", "jamlee"), MAC["host"]), cmd], timeout)
    return _run([PLINK, "-ssh", "-batch", "-P", MAC.get("port", 22),
                 "-hostkey", MAC["hostkey"], "-l", MAC.get("user", "jamlee"),
                 "-pw", MAC["password"], MAC["host"], cmd], timeout)


def mac_push(local, remote):
    if _key():
        return _run([SCP, "-i", _key(), "-P", MAC.get("port", 22),
                     "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=accept-new",
                     str(local),
                     "%s@%s:%s" % (MAC.get("user", "jamlee"), MAC["host"], remote)], 120)
    return _run([PSCP, "-ssh", "-batch", "-P", MAC.get("port", 22),
                 "-hostkey", MAC["hostkey"], "-l", MAC.get("user", "jamlee"),
                 "-pw", MAC["password"], local,
                 "%s@%s:%s" % (MAC.get("user", "jamlee"), MAC["host"], remote)], 120)


def _mac_ready():
    if not MAC.get("host"):
        return False
    if _key():
        if not (Path(SSH).exists() and Path(SCP).exists()):
            return False
    elif not (PLINK.exists() and PSCP.exists()):
        return False
    rc, out = mac_ssh("uname -s", timeout=25)
    return rc == 0 and "Darwin" in out


def build_on_mac():
    """Compile once on the Mac; return a callable that runs one area there."""
    rc, out = mac_ssh("mkdir -p %s" % MAC_DIR, timeout=20)
    if rc != 0:
        raise AssertionError("Mac 上建不了目录：%s" % _clean(out)[-300:])
    for local, name in ((SRC_DIR / "dslogic.h", "dslogic.h"),
                        (ROOT / "ios" / "rdlogic.h", "rdlogic.h"),
                        (TEST_SRC, "LogicTest.m")):
        rc, out = mac_push(str(local), "%s/%s" % (MAC_DIR, name))
        if rc != 0:
            raise AssertionError("往 Mac 传 %s 失败：%s" % (name, _clean(out)[-300:]))
    rc, out = mac_ssh("cd %s && clang -fobjc-arc -framework Foundation LogicTest.m -o dsitest"
                      % MAC_DIR, timeout=180)
    if rc != 0:
        raise AssertionError("Mac 上编译失败：\n%s" % _clean(out)[-800:])
    return lambda area: mac_ssh("cd %s && ./dsitest --only '%s'" % (MAC_DIR, area), timeout=60)[1]


@pytest.fixture(scope="module")
def runner(request):
    """One compile per run on the Mac; no Mac means a skip with a reason."""
    if not MAC.get("host"):
        pytest.skip("AGENTS.local.md 里没有 mac.host：iPad 的纯逻辑用例在 Mac 上编译运行")
    if not PLINK.exists() or not PSCP.exists():
        pytest.skip("找不到 plink/pscp：%s" % PLINK)
    if not _mac_ready():
        pytest.skip("Mac %s:%s 连不上（SSH 隧道没开时就是这样）"
                    % (MAC.get("host"), MAC.get("port", 22)))
    request.node.add_marker(pytest.mark.parameter("host", "mac"))
    return build_on_mac()

@pytest.mark.parametrize("area", AREAS)
def test_ipad_pure_logic(runner, area, request):
    request.node.add_marker(pytest.mark.epic("iPad 纯逻辑"))
    request.node.add_marker(pytest.mark.story(area.rstrip(":")))
    body = _clean(runner(area))
    failed = [l for l in body.splitlines() if l.startswith("FAIL")]
    assert not failed, "%s 这组逻辑有 %d 条不成立：\n%s" % (area, len(failed), "\n".join(failed))
    m = re.search(r"ok (\d+)/(\d+)", body)
    assert m, "测试程序没打印结果行：\n%s" % body
    assert m.group(1) == m.group(2), "%s 这组有 %d 条没跑起来" % (
        area, int(m.group(2)) - int(m.group(1)))
