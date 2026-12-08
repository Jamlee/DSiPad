# BDD, small: the phone's home screen acting on itself — the slot chip, the blackout layer, the
# mapping page and the settings language switch. One machine decides all of them, so a red one here
# is the phone's UI, not the network.
#
# The six scenarios are declared one at a time instead of through `scenarios()`. A phone that is not
# on adb skips inside a step fixture, before `pytest_bdd_after_scenario` runs, and that hook is where
# the title, the story and the description normally come from — so a skipped run used to carry none
# of them and the report could not say what had been skipped. Declared here, the metadata exists
# from collection time on.

import pytest
from pytest_bdd import scenario

FEATURE = "features/phone_ui.feature"

pytestmark = [
    pytest.mark.small,
    pytest.mark.phone,
    pytest.mark.parent_suite("BDD · 单机（small）"),
    pytest.mark.epic("界面"),
    pytest.mark.feature("手机首页上的位号和熄屏"),
    pytest.mark.sub_suite("手机首页上的位号和熄屏"),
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


@case("熄屏是一层挡住输入的黑幕，长按两秒退回首页",
      "前置：手机停在首页，首页上能看到「重设」。期望：点「熄屏」之后出现「按住屏幕 2 秒退出」，"
      "此时点「重设」原来的位置什么都不会发生（黑幕挡住输入、绑定还在），按住两秒以上退回首页、"
      "提示消失。失败会怎样：黑幕挡不住点击，手机揣在口袋里就把手柄重设掉了；或者黑幕退不出去，"
      "这台卡在支架上的手机只能用最近任务清掉。")
def test_blackout_layer_blocks_taps():
    """黑幕既挡输入，也退得出去。"""


@case("改一格映射再保存，退出重进还在；最后改回原来那一格",
      "前置：手机在映射页，第一行是 ✕。期望：点第一行选 R1、点「保存」退回首页，再进映射页第一格仍是 R1；"
      "然后点回 ✕ 再保存一次，把它改回原样。判据是 App 自己报的十二格，不是截图。"
      "失败会怎样：保存只改了页面没写盘，用户调完整套映射，重启一次全变回旧的。")
def test_saved_mapping_survives_reentry():
    """保存过的那一格，重进还在。"""


@case("改了映射但没点保存，退出去重进就没了",
      "前置：手机在映射页，第一行原本是 ✕。期望：改成 R2 之后不点「保存」直接返回首页，再进来第一格又是 ✕。"
      "失败会怎样：不保存也生效，等于「取消」没有用，改错了没法放弃。")
def test_unsaved_mapping_is_dropped():
    """没点保存的改动，退出就丢。"""


@case("卡片上的「关闭」会把它收起来，「恢复」能把它弄回来",
      "前置：首页有一支手柄卡片，右下角是「关闭」。期望：点「关闭」之后卡片写「已关闭」、按钮变成「恢复」、"
      "这一路让出位号；点「恢复」回到原样，「已关闭」消失。关的是正在用的手柄，所以这条自己把它恢复，"
      "恢复不回来算失败。失败会怎样：卡片关掉就回不来，用户只能重装 App 或者重新绑一支手柄。")
def test_card_closes_and_restores():
    """卡片关得掉，也恢复得回来。"""


@case("点另一张卡片就换成主卡，它跑到列表最前面",
      "前置：首页两支手柄，一支实体的，再开一支虚拟的当陪衬。期望：点「虚拟手柄」这张卡，它跑到列表最上面，"
      "最后把测试加的这张收回去。失败会怎样：点的不是主卡，用户以为换了手柄，实际发出去的还是另一支的输入。")
def test_tapping_a_card_promotes_it():
    """点哪张卡，哪张卡成为主卡。"""


@case("手机设置页切成 English 并保存，杀掉重进还是英文；最后切回中文",
      "前置：App 在前台，界面语言三档轮转，点那一行只改这一页的字，按「保存」才写盘并重建首页。"
      "期望：切 English、保存，首页分区标题变 Controllers、prefs 里 lang 是 en，杀掉重进仍是英文；"
      "最后切回中文，prefs 和首页一起回去。失败会怎样：语言只在当次会话生效，重开机又变回中文；"
      "或者切到英文之后回不来，中文用户在自家界面里迷路。")
def test_language_survives_restart():
    """语言切过去、落盘、再切回来。"""