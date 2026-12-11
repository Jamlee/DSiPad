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


def case(name, description, real=False):
    """One scenario plus the title/story/description the report reads, fixed at import time.

    `real=True` marks a scenario that needs a handset on the LAN to bind the iPad: the fixture
    scans for an answering iPad, which an emulator behind NAT cannot reach. It runs in the
    pre-release real-device section, not the pre-push AVD section.
    """
    def stamp(fn):
        fn = scenario(FEATURE, name)(fn)
        fn = pytest.mark.title(name)(fn)
        fn = pytest.mark.story(name)(fn)
        fn = pytest.mark.description(description)(fn)
        if real:
            fn = pytest.mark.real(fn)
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
      "失败会怎样：保存只改了页面没写盘，用户调完整套映射，重启一次全变回旧的。", real=True)
def test_saved_mapping_survives_reentry():
    """保存过的那一格，重进还在。"""


@case("改一格映射不用点保存，退出重进还在；最后改回原来那一格",
      "前置：手机在映射页，第一行原本是 ✕。期望：点第一行选 R2 之后不点「保存」直接返回首页，"
      "再进来第一格仍是 R2——这一页点了就落盘，保存按钮只是把「已保存」亮一下；最后点回 ✕。"
      "失败会怎样：用户改完按返回，页面当时是对的、回到游戏按键没变，只能靠再进一次页面才发现白改。",
      real=True)
def test_mapping_persists_without_save():
    """点一格就写盘，不必再点保存。"""


@case("映射按手柄存，这台换到别的位号之后还是它自己那张表",
      "前置：实体手柄占着 P1，第一格是 ✕。期望：第一格改成 R1、位号换成 P3，再进映射页第一格仍是 R1；"
      "然后改回 ✕、位号换回 P1。失败会怎样：表按位号存，换位号等于换了一张空表，"
      "页面上偏偏写着「映射与连招按手柄存」，用户按自己调好的表去按，游戏里全是错的键。", real=True)
def test_mapping_follows_the_controller():
    """换位号不掉表。"""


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


@case("无障碍关着的时候，首页挂着一条提示，点它跳到系统设置",
      "前置：开关关着，熄屏和切后台这两条路都读不到手柄，而卡片照样绿、心跳照样走。"
      "期望：那条「需要开启无障碍接受手柄消息」挂着、位置在「接上手柄就用」这行下面，"
      "点它离开本 App、停在系统无障碍页；App 自己那份判断（files/acc.json）与系统真值一致。"
      "失败会怎样：开关被系统清掉、界面一句不说，用户按着手柄没反应，只能靠猜；"
      "或者提示挤在说明上面被当标题读过去，没人把它当待办。"
      "开关只能人点、脚本改不动，所以开着时这条 skip 并说明。")
def test_acc_bar_when_service_is_off():
    """关着时有提示，点了跳设置。"""


@case("无障碍开着的时候，首页不该有那条提示",
      "前置：开关开着，后台通道本来就是通的。期望：一条提示都没有。"
      "失败会怎样：提示常驻，用户点进设置翻半天，最后发现开关本来就开着。")
def test_acc_bar_absent_when_service_is_on():
    """开着时没有提示。"""


@case("手机设置页切成 English 并保存，杀掉重进还是英文；最后切回中文",
      "前置：App 在前台，界面语言三档轮转，点那一行只改这一页的字，按「保存」才写盘并重建首页。"
      "期望：切 English、保存，首页分区标题变 Controllers、prefs 里 lang 是 en，杀掉重进仍是英文；"
      "最后切回中文，prefs 和首页一起回去。失败会怎样：语言只在当次会话生效，重开机又变回中文；"
      "或者切到英文之后回不来，中文用户在自家界面里迷路。")
def test_language_survives_restart():
    """语言切过去、落盘、再切回来。"""


@case("每条内置连招都能绑到 L1+✕ 上，退出重进还在",
      "前置：连招页第一格是空的。期望：点第一行、在招表里点这条招，第一格写成它；"
      "返回首页再进来仍是它——重进这一步才证明写进了盘，只看弹层关掉那一刻，页面对了盘上可能是空的。"
      "失败会怎样：用户挑了招、页面也写着，游戏里按 L1+✕ 没有任何动作。"
      "六条内置招逐个跑一遍，所以这一条有六次。", real=True)
def test_each_builtin_combo_binds():
    """六条内置招都能绑上，并留在盘上。"""


@case("四个槽各绑一条不同的招，四格互不串位",
      "前置：连招页四行都空着。期望：四行分别绑四条不同的招，四格报出来的名字各是各的。"
      "失败会怎样：四格指向同一条表——界面每一行都写着招名，按下去全是同一个动作，"
      "用户会以为是自己记错了哪一格。", real=True)
def test_four_slots_hold_four_combos():
    """四格各是各的。"""


@case("「清空全部」把四格都清回普通按键",
      "前置：四格各绑着一条招。期望：点「清空全部」、对话框点「清空」，四格都空着。"
      "失败会怎样：换角色、换游戏时清不掉，只能一格一格点「清除这一格」，漏掉的那一格"
      "在游戏里一直放旧招。", real=True)
def test_clear_all_wipes_every_slot():
    """清空全部真的清四格。"""