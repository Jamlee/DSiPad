# Drift guard for the two getevent parsers.
#
# uipad.py (standalone CLI) and pads.py (bench) each carry a copy of the `getevent -pl` parser.
# They serve different CLIs, so the copies have no shared module; this keeps their keys/axes
# extraction in agreement on a synthetic sample. The path line only pads.py records, so the
# comparison is limited to keys and axes.

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))
if str(HERE / "bdd") not in sys.path:
    sys.path.insert(0, str(HERE / "bdd"))

import pads  # noqa: E402
import uipad  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 解析器一致性（small）"),
    pytest.mark.epic("台架解析器"),
    pytest.mark.feature("台架解析器"),
    pytest.mark.suite("台架解析器"),
]

SAMPLE = """add device 1: /dev/input/event3
  name:     "Wireless Controller"
  /dev/input/event3
    KEY (0001): BTN_SOUTH
    BTN_EAST  BTN_WEST
    ABS (0003): ABS_X  ABS_Y
"""


def _compare(text):
    left = uipad.parse_getevent(text)
    right = pads.parse_getevent(text)
    assert list(left) == list(right), "两台解析出的设备名要一致：%r vs %r" % (list(left), list(right))
    for name in left:
        assert left[name]["keys"] == right[name]["keys"], \
            "keys 漂移（%s）：%r vs %r" % (name, left[name]["keys"], right[name]["keys"])
        assert left[name]["axes"] == right[name]["axes"], \
            "axes 漂移（%s）：%r vs %r" % (name, left[name]["axes"], right[name]["axes"])


@pytest.mark.title("两个 getevent 解析器在同一样本上 keys/axes 一致")
@pytest.mark.description(
    "合成 getevent -pl 输出：头部按键、续行按键、轴名。期望 uipad 与 pads 两份解析器给出相同的 "
    "keys 与 axes。失败会怎样：两份解析各自演化，台架按其中一台读数，漏掉或错位按键/轴。")
def test_parsers_agree_on_sample():
    _compare(SAMPLE)


@pytest.mark.title("空输入两份解析器都给空表")
@pytest.mark.description(
    "期望：空串下两边都返回空字典，不抛异常。失败会怎样：一台把空输出当解析崩溃，台架误判环境缺席。")
def test_parsers_agree_on_empty():
    _compare("")