# Offline guards for the build-tool helpers test_apk owns.
#
# tool() resolves the build-tools executable by extension, cmdline() wraps Windows batch files in
# `cmd /c`, and newest_build_tools() picks the highest SDK build-tools by numeric version. These
# run on a temp dir, so no real SDK or APK is needed.

import sys
import tempfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import test_apk  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 构建工具解析（small）"),
    pytest.mark.epic("构建工具定位"),
    pytest.mark.feature("构建工具定位"),
    pytest.mark.suite("构建工具定位"),
]


@pytest.mark.title("Windows 批处理走 cmd /c，可执行文件直调")
@pytest.mark.description(
    "cmdline 把 .bat / .cmd 包进 cmd /c，.exe 与裸二进制直接作为命令。期望：参数原样透传。"
    "失败会怎样：Windows 上批处理被当成可执行文件直接起，apksigner/aapt 一步跑不起来。"
    "非 Windows 上不包 cmd，按平台分支断言。")
def test_cmdline_wraps_batch_only_on_windows():
    if test_apk.NT:
        assert test_apk.cmdline("a.bat", "verify") == ["cmd", "/c", "a.bat", "verify"]
        assert test_apk.cmdline("a.cmd", "x", "y") == ["cmd", "/c", "a.cmd", "x", "y"]
        assert test_apk.cmdline("a.exe", "v") == ["a.exe", "v"]
    else:
        assert test_apk.cmdline("a.bat", "verify") == ["a.bat", "verify"]
    assert test_apk.cmdline("/a/bin/a", "v") == ["/a/bin/a", "v"]


@pytest.mark.title("工具可执行文件按 .exe / .bat / 原名顺序解析")
@pytest.mark.description(
    "临时目录里：只有 .exe 时取 .exe；只有 .bat 时取 .bat；都没有时退回平台默认后缀。"
    "失败会怎样：优先序反了，同名 .bat 盖住 .exe，或缺失工具时返回错误后缀导致后面找不到。")
def test_tool_resolves_extension_order():
    with tempfile.TemporaryDirectory() as td:
        d = Path(td)
        (d / "aapt.exe").touch()
        assert test_apk.tool(d, "aapt").name == "aapt.exe"

    with tempfile.TemporaryDirectory() as td:
        d = Path(td)
        (d / "aapt.bat").touch()
        assert test_apk.tool(d, "aapt").name == "aapt.bat"

    with tempfile.TemporaryDirectory() as td:
        d = Path(td)
        fallback = test_apk.tool(d, "aapt").name
        assert fallback == ("aapt.exe" if test_apk.NT else "aapt")


@pytest.mark.title("build-tools 按数字段取最新版，缺目录退回固定版")
@pytest.mark.description(
    "造 29.0.0 / 30.0.3 / 37.0.0 三个目录，期望取 37.0.0；没有 build-tools 目录时退回 30.0.3。"
    "失败会怎样：版本按字符串比，37.0.0 排到 30.0.3 后面；或缺目录时抛错而不是给默认版。")
def test_newest_build_tools_picks_numeric_max():
    with tempfile.TemporaryDirectory() as td:
        root = Path(td)
        for v in ("29.0.0", "30.0.3", "37.0.0"):
            (root / "build-tools" / v).mkdir(parents=True)
        assert test_apk.newest_build_tools(root).name == "37.0.0"

    with tempfile.TemporaryDirectory() as td:
        fallback = test_apk.newest_build_tools(Path(td))
        assert fallback.name == "30.0.3"