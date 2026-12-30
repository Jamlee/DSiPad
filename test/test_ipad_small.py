# Small cases for the iPad-side pure logic, compiled with clang and run on the Mac.
#
# These cases are plain Objective-C against `ios/DsiPad/dslogic.h` (the app) and `ios/rdlogic.h`
# (the RetroArch tweak) — the same headers the product compiles. The Xcode project builds the app
# and its XCUITest target; this suite sits below that, in a host binary, so a pure decision
# (theme index, language mode, probe fields) is answered in 15 s without a simulator.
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
# 黄金帧只有一个：安卓侧 PadFrameGoldenTest 逐字节钉它，iPad 侧解析器拿同一份文件核对字段。
# 传过去的是仓库里这一份，不是 Mac 上的副本。
GOLDEN = ROOT / "test" / "golden" / "pad_frame.txt"

# 每组有多少条 check。删掉 LogicTest.m 里任何一条，这里就会对不上——不然「ok n/n」里 n 和 m
# 一起变小，删断言永远是绿的。加用例就必须在这张表上也加一笔，diff 里看得见。
EXPECTED = {
    "index": 15,
    "probe": 3,
    "lang": 9,
    "ips": 4,
    "offline": 9,
    "pad": 39,
    "macro": 18,
    "hud": 14,
    "theme": 12,
}
# wire 组：每一行黄金帧 12 条（解析 + 位号 + 序号 + 位图 + 两个十字键 + 六个轴），G 行 1 条；
# 另有 14 条与黄金帧无关的固定检查（旧格式 2 条、越界 2 条、短包 / 空包 2 条、RTT 4 条、GONE 4 条）。
WIRE_PER_ROW = 12
WIRE_FIXED = 14
# 每一组逻辑各要一段说明：跳过（没有 Mac）时也要带着它进报告，所以说明挂在参数上，
# 不是写在函数体里——函数体在 setup 跳过时一行都不执行。
AREA_DOC = {
    "index": "主题下标：13 套主题的顺序与 iOS 侧一致，存下来的文本能解析回同一个下标。"
             "顺序错位会让一次换肤变成另一套皮肤。",
    "probe": "探针字段：state.json 里 theme / bg / langMode 的写法与测试读数一致。"
             "字段名或取值漂了，所有跨端断言就失去依据。",
    "lang": "语言档位：auto / zh / en 三档的解析与回写，存下的值能读回同一档。"
            "解析错会让界面语言不是用户选的那一档。",
    "ips": "收到的手机地址表：HELLO 记下的来源、去重与顺序。"
           "漏记会让主题发不到那台手机。",
    "offline": "离线两步：2 秒没包把卡标成灰，30 秒还没包就把卡摘掉。"
               "只灰不摘会让一张死卡永远占着一格，只摘不灰会让用户以为是拔了。",
    "pad": "设备表与收件人：位号与 hw: 状态键的对应，以及 THEME 该发给哪些人。"
           "发错人就是「iPad 切了、手机没跟」那次事故。",
    "macro": "连招串解析与回显：新旧写法都认、128 步上限、按端口保存。"
             "少认一种写法就是用户存过的连招按不出来。",
    "hud": "HUD 数值与上色门限：延迟与扳机的取值夹取、颜色档位边界。"
           "门限写错会长期显示绿灯，而操作已经拖影。",
    "theme": "主题页网格铺满：同一块屏横着拿与竖着拿，列数不同、最后一行都贴到底边。"
             "只按宽度算格子会让全屏页面上下各留一块空地板。",
    "wire": "报文拼装：DS4P 行的字段顺序与位图十六进制写法，与黄金帧同源。"
            "少补一位或多补一位都会被 iPad 侧解析成另一个按键。",
}

AREAS = [pytest.param(a, marks=pytest.mark.description(AREA_DOC[a.rstrip(":")]),
                      id=a.rstrip(":"))
         for a in ("index:", "probe:", "lang:", "ips:", "offline:", "pad:", "macro:", "hud:", "theme:", "wire:")]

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


def golden_rows():
    """黄金帧里的数据行（# 开头是注释）：[(变体, 位号), …]"""
    rows = []
    for line in GOLDEN.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        cols = line.split("|")
        if len(cols) >= 5:
            rows.append((cols[0], cols[1]))
    return rows


def expected_count(area):
    """这一组该跑多少条：wire 由黄金帧的行数算出，其余是上面那张表。"""
    if area != "wire":
        return EXPECTED[area]
    rows = golden_rows()
    return WIRE_FIXED + sum(1 if v == "G" else WIRE_PER_ROW for v, _p in rows)


def build_on_mac():
    """Compile once on the Mac; return a callable that runs one area there."""
    rc, out = mac_ssh("mkdir -p %s" % MAC_DIR, timeout=20)
    if rc != 0:
        raise AssertionError("Mac 上建不了目录：%s" % _clean(out)[-300:])
    for local, name in ((SRC_DIR / "dslogic.h", "dslogic.h"),
                        (ROOT / "ios" / "rdlogic.h", "rdlogic.h"),
                        (ROOT / "ios" / "proto.h", "proto.h"),
                        (TEST_SRC, "LogicTest.m"),
                        (GOLDEN, "pad_frame.txt")):
        rc, out = mac_push(str(local), "%s/%s" % (MAC_DIR, name))
        if rc != 0:
            raise AssertionError("往 Mac 传 %s 失败：%s" % (name, _clean(out)[-300:]))
    rc, out = mac_ssh("cd %s && clang -fobjc-arc -framework Foundation LogicTest.m -o dsitest"
                      % MAC_DIR, timeout=180)
    if rc != 0:
        raise AssertionError("Mac 上编译失败：\n%s" % _clean(out)[-800:])
    return lambda area: mac_ssh("cd %s && ./dsitest --only '%s' --golden ./pad_frame.txt"
                                % (MAC_DIR, area), timeout=60)[1]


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
    ran, all_ran = int(m.group(1)), int(m.group(2))
    assert ran == all_ran, "%s 这组有 %d 条没跑起来" % (area, all_ran - ran)

    want = expected_count(area.rstrip(":"))
    assert all_ran == want, (
        "%s 这组跑了 %d 条，表里写的是 %d 条。删掉的断言必须在这里也删一笔，"
        "否则「ok n/n」会随着断言一起变小，删了就永远绿：\n%s"
        % (area, all_ran, want, "\n".join(l for l in body.splitlines() if l.startswith("PASS"))[:1500]))

    if area.rstrip(":") == "wire":
        rows = len(golden_rows())
        assert ("rows %d" % rows) in body, (
            "解析器没有按黄金帧跑：命令行说该有 %d 行，实际输出里没有「rows %d」——"
            "文件没传过去或者没读着，19 条检查会变成对着空文件全过" % (rows, rows))
