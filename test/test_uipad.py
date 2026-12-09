"""Cases for the simulated pads: what the *system* sees, not what the tool says it sent.

These run against a real kernel device on an emulator. Without one they skip with a reason — an
absent laboratory is never a pass, and the reason names which piece is missing.

What they deliberately do not do: read the tool's own readback as evidence. `Slots.state()` only
proves bytes were written; `classify`, `key_state` and `abs_state` are what the system believes, and
that is what the product would see.
"""
import pytest

import pads

pytestmark = [
    pytest.mark.epic("设备 · 模拟手柄（medium）"),
    pytest.mark.medium,
]


@pytest.fixture(scope="module")
def lab():
    try:
        yield pads.lab()
    except pads.Absent as e:
        pytest.skip(str(e))


@pytest.mark.description(
    "前提：一个 ds4 槽被建起来。期望：系统把它算作 GAMEPAD|JOYSTICK，套的是 "
    "Vendor_054c_Product_09cc.kl，并给它一个自己的 ControllerNumber。失败会怎样：手柄看起来在场"
    "却没有按键 —— 产品那边表现为「卡片在线，按什么都没反应」。")
def test_ds4_is_classified_as_its_own_model(lab):
    with lab.slot("ds4", 1) as pad:
        dev = lab.classify("ds4")
        assert dev is not None, "建了槽，系统里却没有这只手柄"
        assert "GAMEPAD" in dev["Classes"], dev["Classes"]
        assert "JOYSTICK" in dev["Classes"], dev["Classes"]
        assert dev["KeyLayoutFile"].endswith(pads.LAYOUT["ds4"]), dev["KeyLayoutFile"]
        assert int(dev["ControllerNumber"]) >= 1


@pytest.mark.description(
    "前提：ds4 和 xbox 各建一槽。期望：两只手柄套各自的键表，ControllerNumber 不同。失败会怎样："
    "两只手柄被系统当成同一只，第二个槽的按键落到第一个槽上。")
def test_two_models_do_not_collide(lab):
    with lab.slot("ds4", 1) as first, lab.slot("xbox", 2):
        ds4 = lab.classify("ds4")
        xbox = lab.classify("xbox")
        assert ds4 and xbox, "两槽都建了，系统里只见到 %r" % [ds4, xbox]
        assert ds4["KeyLayoutFile"].endswith(pads.LAYOUT["ds4"])
        assert xbox["KeyLayoutFile"].endswith(pads.LAYOUT["xbox"])
        assert ds4["ControllerNumber"] != xbox["ControllerNumber"]


@pytest.mark.description(
    "前提：四个槽全部建起（DS4 与 Xbox 各两只）。期望：系统里就是四只设备，各自的 Location 不同。"
    "失败会怎样：四只手柄被合并成两只 —— 界面上四个槽、屏幕上只有两行，按键也分不清是哪一只。")
def test_four_slots_are_four_devices(lab):
    with lab.slot("ds4", 1), lab.slot("xbox", 2), lab.slot("ds4", 3), lab.slot("xbox", 4):
        holders = lab.pads("ds4") + lab.pads("xbox")
        assert len(holders) == 4, "建了四只，系统里只有 %d 只：%r" % (
            len(holders), [d.get("Location") for d in holders])
        locations = [d.get("Location", "") for d in holders]
        assert len(set(locations)) == 4, "同类手柄的 Location 撞了：%r" % locations


@pytest.mark.description(
    "前提：ds4 槽上按住 ✕ 再松开。期望：按住时内核看到 BTN_EAST（0x131），松开后没有按键。"
    "失败会怎样：✕ 到不了产品 —— 0x131 正是这份键表翻成 KEYCODE_BUTTON_A 的那个码，"
    "少一格就变成「按 ✕ 出 □」。")
def test_cross_reaches_the_kernel(lab):
    with lab.slot("ds4", 1) as pad:
        pad.press("cross")
        held = lab.classify("ds4").get("KeyState (pressed)", "")
        pad.release("cross")
        released = lab.classify("ds4").get("KeyState (pressed)", "")
        assert "BTN_EAST" in held or "BTN_B" in held, "按住 ✕ 时内核里没有这个键：%r" % held
        assert held != released, "松开 ✕ 之后内核状态没变：%r" % released


@pytest.mark.description(
    "前提：ds4 槽的左摇杆推到最下、L2 拉满、十字键向右。期望：内核里 ABS_Y=-32768、ABS_RX=255、"
    "ABS_HAT0X=1。失败会怎样：摇杆和扳机到了产品手里是错的量或错的轴 —— 走不动、扳机一直按着。")
def test_sticks_and_triggers_reach_the_kernel(lab):
    with lab.slot("ds4", 1) as pad:
        pad.stick(ly=-1)
        pad.trigger(left=1)
        pad.hat(1, 0)
        abs_state = lab.classify("ds4").get("AbsState", "")
        assert "ABS_Y=-32768" in abs_state, abs_state
        assert "ABS_RX=255" in abs_state, abs_state
        assert "ABS_HAT0X=1" in abs_state, abs_state


@pytest.mark.description(
    "前提：建起再拆掉一个 ds4 槽。期望：系统里这只手柄消失。失败会怎样：幽灵手柄留在系统里，"
    "下一条用例看到两张卡，而这台机器上只有一只手柄。")
def test_detach_removes_the_device(lab):
    with lab.slot("ds4", 3):
        assert lab.classify("ds4") is not None, "建了槽，系统里没有这只手柄"
    assert lab.classify("ds4", wait=2.0) is None, "拆掉之后系统里还留着这只手柄"