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


@case("左半配右半，合并成一张整只手柄卡",
      "前置：bench 第 1 槽 Joy-Con 左半、第 2 槽 Joy-Con 右半。期望：合成一张「Joy-Con (L+R)」整只卡，"
      "副标题「实体手柄」，屏上不再有单独右半行。失败会怎样：左右各占一张卡，位号被半柄占走，"
      "游戏里缺半边输入。")
def test_halves_merge_into_one_card():
    """左右半柄合并成整只卡。"""


@case("单独一只右半只作备用行，不能提升为主卡",
      "前置：bench 上只插一只 Joy-Con 右半。期望：作为「右半 · 等左手柄」静默行出现，不占位号芯片、"
      "不画成实体手柄大卡。失败会怎样：右半被当成整只手柄占住一位，游戏只收到半边按钮。")
def test_right_half_is_a_quiet_spare_row():
    """右半只作备用行。"""


@case("一对之外多一只右半，卡片上可以选右半",
      "前置：bench 上左半、右半一合成对，再多插一只右半备用。期望：成对卡上出现「选右」按钮，"
      "弹层标题「这对用哪只右手柄」，清空行「清空，回到没选过」。失败会怎样：两只右半争同一槽，"
      "或选右入口不出现，换柄只能拔线。")
def test_spare_right_can_be_picked():
    """成对卡上选右半。"""
