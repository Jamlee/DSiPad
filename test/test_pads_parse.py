# Offline guards for the adb-text parsers pads.py owns.
#
# Both parsers turn shell output into device dicts. They run only against a live AVD/device, so
# the samples here are synthetic getevent/dumpsys text; the cases pin the defensive branches:
# empty input, a synthetic "-1: Virtual" entry that must still count, and the end of the first
# Devices: section must not bleed into the next top-level section.

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import pads  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 台架解析（small）"),
    pytest.mark.epic("模拟手柄台架"),
    pytest.mark.feature("模拟手柄台架"),
    pytest.mark.suite("模拟手柄台架"),
]

GETEVENT_SAMPLE = """add device 1: /dev/input/event3
  name:     "Wireless Controller"
  /dev/input/event3
    KEY (0001): BTN_SOUTH
    BTN_EAST  BTN_WEST
    ABS (0003): ABS_X  ABS_Y
"""

DUMPSYS_SAMPLE = """Devices:
  -1: Virtual
    Keyboard Type: none
  3: Sony DualShock 4
    Vendor: 054c
    Product: 09cc
    KeyLayoutFile: Vendor_054c_Product_09cc.kl

4: Another section
"""


@pytest.mark.title("getevent 文本解析出设备名、节点、按键与轴")
@pytest.mark.description(
    "喂一段合成 getevent -pl 输出。期望：设备名作为键，节点路径、按键续行、轴名分别落到 "
    "keys / axes，续行上的 BTN_ 也收进 keys。失败会怎样：续行被漏掉，一只手柄看起来按键不全。")
def test_parse_getevent_device_keys_and_axes():
    found = pads.parse_getevent(GETEVENT_SAMPLE)
    assert list(found) == ["Wireless Controller"], "设备名应原样作为键：%r" % found
    dev = found["Wireless Controller"]
    assert dev["path"] == "/dev/input/event3", "节点路径要记下：%r" % dev
    assert dev["keys"] == ["BTN_SOUTH", "BTN_EAST", "BTN_WEST"], "续行按键也要收进 keys：%r" % dev["keys"]
    assert dev["axes"] == ["ABS_X", "ABS_Y"], "轴名落到 axes：%r" % dev["axes"]


@pytest.mark.title("getevent 空文本给空表，不抛")
@pytest.mark.description(
    "期望：空串解析成空字典。失败会怎样：工具读不到设备时抛异常，台架把环境缺席误判成代码崩。")
def test_parse_getevent_empty():
    assert pads.parse_getevent("") == {}


@pytest.mark.title("dumpsys 设备列表解析两台，合成 -1 仍计数，下一顶级段不并入")
@pytest.mark.description(
    "喂一段合成 dumpsys input。期望：-1: Virtual 这种合成项仍是一台设备；3 号设备的 Vendor / "
    "Product / KeyLayoutFile 字段落进字典；空行之后的 “4: Another section” 属于新顶级段，不被当成设备。"
    "失败会怎样：列表在合成项处截断，或把后段设备混进来比较，判成两端一致。")
def test_parse_dumpsys_devices_sections():
    devs = pads.parse_dumpsys_input(DUMPSYS_SAMPLE)
    assert [d["id"] for d in devs] == [-1, 3], "合成项不能截断列表：%r" % devs
    virtual, pad = devs
    assert virtual["name"] == "Virtual"
    assert pad["name"] == "Sony DualShock 4"
    assert pad["Vendor"] == "054c"
    assert pad["Product"] == "09cc"
    assert pad["KeyLayoutFile"] == "Vendor_054c_Product_09cc.kl"


@pytest.mark.title("dumpsys 空文本给空表")
@pytest.mark.description(
    "期望：空串解析成空列表。失败会怎样：缺席环境被当成解析崩溃。")
def test_parse_dumpsys_empty():
    assert pads.parse_dumpsys_input("") == []