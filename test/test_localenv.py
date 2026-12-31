# Offline guards for the machine-local ini reader.
#
# AGENTS.local.md is gitignored and absent in CI, so the reader's nesting and quote-stripping
# rules are checked against synthetic block text through localenv._parse; load() still owns the
# file lookup on a real machine.

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import localenv  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 本机配置（small）"),
    pytest.mark.epic("本机配置读取"),
    pytest.mark.feature("本机配置读取"),
    pytest.mark.suite("本机配置读取"),
]

BLOCK = """# a comment line
ipad.host = 192.0.2.10
ipad.greeting = "hi there"
ipad.port = '22'
plain = bare

this line has no equals
"""


@pytest.mark.title("点号键嵌套，引号剥除，注释/空行/缺等号跳过")
@pytest.mark.description(
    "喂一段合成 ini 文本。期望：ipad.host/ipad.greeting/ipad.port 收进嵌套 dict；"
    "双引号与单引号都剥掉；含空格的值靠引号保住；plain 留在顶层；注释行、空行、缺等号行被跳过。"
    "失败会怎样：本地配置读成扁平键或带上引号，设备连接拿不到正确的地址与端口。")
def test_parse_nests_dots_and_strips_quotes():
    cfg = localenv._parse(BLOCK)
    assert cfg["ipad"] == {"host": "192.0.2.10", "greeting": "hi there", "port": "22"}
    assert cfg["plain"] == "bare"


@pytest.mark.title("空文本或 None 给空表，不抛")
@pytest.mark.description(
    "期望：None 与空串都解析成空字典。失败会怎样：缺配置被当成解析崩溃，而不是走环境变量兜底。")
def test_parse_empty():
    assert localenv._parse(None) == {}
    assert localenv._parse("") == {}


@pytest.mark.title("点号路径撞上已有的非字典值，原地换成字典再挂子键")
@pytest.mark.description(
    "先把 ipad 写成标量，再给 ipad.greeting。期望：旧标量被替换成字典并挂上 greeting，"
    "不抛类型错误。失败会怎样：配置文件里键位前后不一致时直接崩，台架跳过原因丢失。")
def test_parse_replaces_scalar_node():
    cfg = localenv._parse("ipad = old\nipad.greeting = y")
    assert cfg == {"ipad": {"greeting": "y"}}
