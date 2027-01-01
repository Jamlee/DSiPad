# Offline guards for the machine-local `.env` reader.
#
# `.env` is gitignored and absent in CI, so the reader's rules are checked against synthetic text
# through localenv._parse, and the shipped `.env.example` is checked against the key list so the
# two cannot drift. load() still owns the file lookup on a real machine.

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
IPAD_IP=192.0.2.10
IPAD_PASSWORD="hi there"
MAC_PORT='22'
PLAIN=bare
export EXPORTED=ok

this line has no equals
"""


@pytest.mark.title("扁平键、引号剥除、注释/空行/缺等号跳过")
@pytest.mark.description(
    "喂一段合成 `.env` 文本。期望：每个 `KEY=value` 收成扁平键；双引号与单引号都剥掉；"
    "含空格的值靠引号保住；`export ` 前缀不算键名；注释行、空行、缺等号行被跳过。"
    "失败会怎样：地址与口令读成带引号的值或读不到，设备连接用错地址，报错还指不到名字。")
def test_parse_reads_flat_keys_and_strips_quotes():
    cfg = localenv._parse(BLOCK)
    assert cfg["IPAD_IP"] == "192.0.2.10"
    assert cfg["IPAD_PASSWORD"] == "hi there"
    assert cfg["MAC_PORT"] == "22"
    assert cfg["PLAIN"] == "bare"
    assert cfg["EXPORTED"] == "ok"
    assert "IPAD_IP=192.0.2.10" not in cfg


@pytest.mark.title("空文本或 None 给空表，不抛")
@pytest.mark.description(
    "期望：None 与空串都解析成空字典。失败会怎样：缺配置被当成解析崩溃，读配置的脚本直接红，"
    "而不是照设计退到环境变量、再由门禁报「缺哪一项」。")
def test_parse_empty():
    assert localenv._parse(None) == {}
    assert localenv._parse("") == {}


@pytest.mark.title(".env.example 与代码读取的键一一对应")
@pytest.mark.description(
    "拿仓库里那份 `.env.example` 与 `localenv.KEYS` 比。期望：两份键集合完全相同，"
    "也就是说新机器拷一份填满就能跑，代码里也不会有没人读的键。"
    "失败会怎样：有人加了配置项却没进示例，或删了读取代码而示例还留着，下一次换机器就漏配。")
def test_example_lists_exactly_the_keys():
    example = Path(HERE).parent / ".env.example"
    listed = localenv._parse(example.read_text(encoding="utf-8"))
    assert set(listed) == set(localenv.KEYS), (
        "只在 KEYS：%s；只在 .env.example：%s"
        % (", ".join(sorted(set(localenv.KEYS) - set(listed))),
           ", ".join(sorted(set(listed) - set(localenv.KEYS)))))


@pytest.mark.title("示例文件里没有一个真实值")
@pytest.mark.description(
    "读 `.env.example` 的每个值。期望：全为空串 —— 它是键的清单，不是配置。"
    "失败会怎样：有人把真实地址或口令写进示例并提交，秘密就跟着仓库走了。")
def test_example_carries_no_values():
    example = Path(HERE).parent / ".env.example"
    filled = {k: v for k, v in localenv._parse(example.read_text(encoding="utf-8")).items() if v}
    assert filled == {}, "示例里有值：%s" % ", ".join(sorted(filled))
