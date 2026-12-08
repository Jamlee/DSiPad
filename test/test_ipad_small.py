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
# 每一组逻辑各要一段说明：跳过（没有 Mac）时也要带着它进报告，所以说明挂在参数上，
# 不是写在函数体里——函数体在 setup 跳过时一行都不执行。
AREA_DOC = {
    "index": "主题下标：13 套主题的顺序与 iOS 侧一致，存下来的文本能解析回同一个下标。"
             "顺序错位会让一次换肤变成另一套皮肤。",
    "probe": "探针字段：state.json 里 theme / bg / langMode 的写法与测试读数一致。"
             "字段名或取值漂了，所有跨端断言就失去依据。",
    "lang": "语言档位：auto / zh / en 三档的解析与回写，杀掉重进仍是同一档。"
            "解析错会让界面语言在重启后跳回默认。",
    "ips": "收到的手机地址表：HELLO 记下的来源、去重与顺序。"
           "漏记会让刚重启的 iPad 不知道把主题发给谁。",
    "pad": "设备表与收件人：位号与 hw: 状态键的对应，以及 THEME 该发给哪些人。"
           "发错人就是「iPad 切了、手机没跟」那次事故。",
    "macro": "连招串解析与回显：新旧写法都认、128 步上限、按端口保存。"
             "少认一种写法就是用户存过的连招按不出来。",
    "hud": "HUD 数值与上色门限：延迟与扳机的取值夹取、颜色档位边界。"
           "门限写错会长期显示绿灯，而操作已经拖影。",
    "wire": "报文拼装：DS4P 行的字段顺序与位图十六进制写法，与黄金帧同源。"
            "少补一位或多补一位都会被 iPad 侧解析成另一个按键。",
}

AREAS = [pytest.param(a, marks=pytest.mark.description(AREA_DOC[a.rstrip(":")]),
                      id=a.rstrip(":"))
         for a in ("index:", "probe:", "lang:", "ips:", "pad:", "macro:", "hud:", "wire:")]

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
