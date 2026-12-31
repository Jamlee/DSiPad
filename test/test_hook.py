# 自点口子的报告怎么读。离线用例：喂四种形状的报告，再确认 Pad.tap 默认把关。
#
# 为什么单独一组：iPad 没有测试目标，界面全靠「写 tap.json 按 accessibilityIdentifier 找控件」
# 这个口子。钩子找不到控件时不抛错、只写 found: 0，调用方忘了看就变成一条「没崩」的绿——
# 26 条 UI 数字好看，证据为零。判断写成一个纯函数，并且由 Pad.tap 默认调用。
#
# 放在 test/ 而不是 test/bdd/：这些一条设备都不碰，要进 pre-commit 那几秒，不能等到跑真机才轮到。

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE / "bdd") not in sys.path:
    sys.path.insert(0, str(HERE / "bdd"))

import paddev  # noqa: E402
from domain import Pad, tap_verdict, ui_verdict  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 自点口子（small）"),
    pytest.mark.epic("iPad 自点钩子"),
    pytest.mark.feature("iPad 自点钩子"),
    pytest.mark.suite("iPad 自点钩子"),
]


@pytest.mark.title("找不到控件要当场红，不能当没事")
@pytest.mark.description(
    "钩子对不存在的 identifier 回 found: 0。期望：读报告的那一步给出失败原因并点名 identifier。"
    "失败会怎样：identifier 改名之后 26 条 UI 全绿，实际上一个按钮都没按到。")
def test_找不到控件要红():
    why = tap_verdict({"id": "themeBtn", "found": 0, "landed": False, "sent": False}, "themeBtn")
    assert "themeBtn" in why and "找不到" in why, "找不到控件时必须红，并且说清是哪个：%r" % why


@pytest.mark.title("控件在、但被别的东西盖住要红")
@pytest.mark.description(
    "全屏弹层盖在按钮上时，点击落到顶层视图：found 是 1、landed 是 false。"
    "期望：失败信息里带上最上层是谁，照着这个去看是哪个弹层没关。"
    "失败会怎样：点击被吞掉，场景里后面的断言失败，看起来像功能坏了。")
def test_被盖住要红():
    why = tap_verdict({"found": 1, "landed": False, "topmost": "ThemeSheet"}, "themeBtn")
    assert "ThemeSheet" in why and "没落到" in why, "被盖住时必须点名最上层：%r" % why


@pytest.mark.title("控件在、也点到了，但没有处理函数要红")
@pytest.mark.description(
    "sent: false 表示控件存在也能命中，却没挂点击处理。期望：失败信息说明是「没有处理函数」。"
    "失败会怎样：界面上按下去什么都不发生，而用例以为按过了。")
def test_没处理函数要红():
    why = tap_verdict({"found": 1, "landed": True, "sent": False}, "gear")
    assert "处理函数" in why, "sent: false 必须红：%r" % why


@pytest.mark.title("真按到了就放行")
@pytest.mark.description(
    "found / landed / sent 都为真时，读报告的那一步不许多话。"
    "失败会怎样：一次正常点击被报成失败，人会开始无视这条断言。")
def test_按到了就放行():
    assert tap_verdict({"found": 1, "landed": True, "sent": True, "modal": ""}, "gear") == ""


@pytest.mark.title("Pad.tap 默认就用这条判断")
@pytest.mark.description(
    "把 paddev.tap 换成一份「找不到」的报告，调 Pad.tap 不带额外参数。期望：直接抛错并点名 identifier。"
    "失败会怎样：判断函数存在但没人调，等于没写——这正是这个洞原来的形状。")
def test_pad_tap_默认把关(monkeypatch):
    # This case is offline on purpose: the documents directory is a device fact, so it is faked
    # here instead of letting Pad.tap resolve it over ssh (which a runner without the iPad cannot).
    monkeypatch.setattr(paddev, "ipad_docs", lambda: "/tmp/dsi")
    monkeypatch.setattr(paddev, "tap",
                        lambda docs, ident, segment=None: {"found": 0, "landed": False})
    with pytest.raises(AssertionError) as err:
        Pad().tap("themeBtn")
    assert "themeBtn" in str(err.value), "报错里要点名是哪个控件：%s" % err.value


@pytest.mark.title("点到了但探针没变，也要红")
@pytest.mark.description(
    "钩子报 found / landed / sent 全真，可 App 自己写的 renderedTheme 前后一样。期望：判红，"
    "并说清是哪个字段没变。失败会怎样：这 26 条 UI 就是 26 条「没崩」——按钮点得到、界面什么都没发生。")
def test_第二次来源没变就红():
    rep = {"found": 1, "landed": True, "sent": True}
    why = ui_verdict(rep, "tile:ink", "ink", "ink", "renderedTheme")
    assert "renderedTheme" in why and "没变" in why, "探针没变必须红：%r" % why


@pytest.mark.title("钩子说成了、探针也变了，才放行")
@pytest.mark.description(
    "同一次点击，探针从 ink 变成 dusk。期望：判定为空，场景继续。"
    "失败会怎样：真做成了也报错，人会开始无视这条断言，等于把守卫关掉。")
def test_两个来源都对才放行():
    rep = {"found": 1, "landed": True, "sent": True}
    assert ui_verdict(rep, "tile:dusk", "ink", "dusk", "renderedTheme") == ""


@pytest.mark.title("钩子自己没算过，别提探针")
@pytest.mark.description(
    "回一份 found: 0 的报告。期望：判定用的是「找不到控件」，而不是「探针没变」——"
    "两个原因混成一句，看报的人会去翻探针，而真正的问题是 identifier 写错了。")
def test_钩子没过就先报钩子():
    why = ui_verdict({"found": 0}, "themeBtn", "ink", "ink", "renderedTheme")
    assert "找不到" in why and "没变" not in why, "先报钩子那一层：%r" % why


@pytest.mark.title("钩子根本没回报告，要红并说明没在跑")
@pytest.mark.description(
    "回 None 或空字典：App 没在跑、或这一版没有自点口子。期望：判定给出「没有报告」的原因，"
    "而不是走到 found 分支空指针。失败会怎样：没报告被当成普通找不到控件，排查方向跑偏。")
def test_空报告要红():
    assert "没有报告" in tap_verdict(None, "gear"), "None 报告要说明没在跑：%r"
    assert "没有报告" in tap_verdict({}, "gear"), "空字典报告要说明没在跑：%r"


@pytest.mark.title("探针文本取第一个 JSON 对象，坏行跳过、取不到给空表")
@pytest.mark.description(
    "探针文件一行一个 JSON。期望：None / 空串给 {}；前面的日志行跳过，取到其后的对象；"
    "形如 {bad} 的坏 JSON 也跳过而不抛。失败会怎样：解析把坏行当探针读成 None，场景误判成「没变化」。")
def test_probe_json_picks_first_object_or_empty():
    assert paddev._json_of(None) == {}, "None 文本应给空表"
    assert paddev._json_of("") == {}, "空文本应给空表"
    assert paddev._json_of("log line\n{\"on\": 1}") == {"on": 1}, "跳过日志行取后面的对象"
    assert paddev._json_of("{bad json}") == {}, "坏 JSON 应跳过并给空表"