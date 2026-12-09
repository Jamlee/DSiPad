# BDD, small: a physical pad appearing and disappearing. Tested with `android/simpad` because a real
# pad's cable cannot be pulled by a test — the bench creates a `/dev/uinput` device with a DS4's ids,
# and Android then reports it exactly as it reports a Bluetooth pad.
#
# Declared one at a time, like `test_phone_ui.py`: a missing bench skips inside a step fixture, which
# is before the hook that normally stamps the title and description.

import pytest
from pytest_bdd import scenario

FEATURE = "features/pad_hotplug.feature"

pytestmark = [
    pytest.mark.small,
    pytest.mark.phone,
    # The bench is four `/dev/uinput` devices, so the verdict is settled by whatever Android
    # reports and by the screen's texts — never by a pixel. That is why an emulator may run it,
    # and why it is allowed at `pre-push` instead of waiting for the release gate.
    pytest.mark.avd,
    pytest.mark.bench,
    pytest.mark.parent_suite("BDD · 单机（small）"),
    pytest.mark.epic("界面"),
    pytest.mark.feature("实体手柄的热插拔"),
    pytest.mark.sub_suite("实体手柄的热插拔"),
]


def case(name, description):
    """One scenario plus the title/story/description the report reads, fixed at import time."""
    def stamp(fn):
        fn = scenario(FEATURE, name)(fn)
        fn = pytest.mark.title(name)(fn)
        fn = pytest.mark.story(name)(fn)
        fn = pytest.mark.description(description)(fn)
        return fn
    return stamp


@case("拔掉实体手柄，卡片跟着消失；插回来还在同一位",
      "前置：手柄 bench 在 AVD 上备好（真机没 root，bench 备不出来时这条 skip 并写原因）。"
      "期望：插上手柄首页多一张「实体手柄」卡并占 P1；拔掉后卡片消失、首页写「还没有手柄」；"
      "再插一只，卡片回到 P1。失败会怎样：卡片赖在屏上，用户把一只不存在的手柄指到某一位，"
      "游戏里那一格再没收到包；或者插上手柄不出现，只能用「＋ 虚拟手柄」凑。")
def test_pad_unplug_hides_the_card():
    """拔掉卡片走，插上卡片回。"""


@case("两只手柄里拔掉一只，另一只的卡片不动",
      "前置：bench 上 P1 是 DS4、P2 是 Xbox，首页两张实体手柄卡。期望：拔掉 P1 那只之后只剩一张，"
      "位号仍是 P2。失败会怎样：拔一根线把整排卡片重建，P2 掉到 P1，游戏里换成另一只手柄在动。")
def test_unplug_one_leaves_the_other_alone():
    """拔一只，不动另一只。"""
