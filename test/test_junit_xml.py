# JUnit XML 怎么写。离线用例：喂几行假的合并结果，断言 XML 里「没跑」和「跑了没过」分得开。
#
# 为什么要有：CI、IDE 和任何统计脚本读的是 XML，读不懂我们控制台打的那段字。三者混成一个
# 状态，最坏的形状是「46 条恒跳过揉进 457 的分母」，看数字的人以为覆盖了，其实那 46 条一次
# 都没开过 socket。所以这里有三种写法各一条：失败、跳过（带原因）、没执行（NOT_RUN）。

import xml.etree.ElementTree as ET

import pytest

import testresults

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 报告（small）"),
    pytest.mark.epic("JUnit XML 报告"),
    pytest.mark.feature("JUnit XML 报告"),
    pytest.mark.suite("JUnit XML 报告"),
]


def row(case_id, status="passed", layer="unit", skip_reason=None, error=None):
    return testresults.record(case_id, "用例 %s" % case_id, status=status, layer=layer,
                              skip_reason=skip_reason, error=error, description="说明")


def write(tmp_path, rows, ledger=None):
    path = tmp_path / "junit.xml"
    testresults.write_junit(rows, path=path, ledger=ledger, level="pre-commit")
    return ET.parse(str(path)).getroot()


@pytest.mark.title("失败写成 failure，不是 skipped")
@pytest.mark.description(
    "一行 failed 的记录。期望：<failure> 带着错误文本，且没有任何 <skipped>。"
    "失败会怎样：CI 把红的读成跳过，红的构建一路绿灯合并。")
def test_failure_stays_failure(tmp_path):
    root = write(tmp_path, [row("a::b", status="failed", error="java.lang.AssertionError: 报文第 3 位不对")])
    case = root.find("./testsuite/testcase")
    assert case.find("failure") is not None, "failed 必须写 <failure>"
    assert "报文第 3 位不对" in case.find("failure").get("message"), "错误文本要带上"
    assert case.find("skipped") is None, "失败不许同时是跳过"


@pytest.mark.title("跳过带原因，且不算通过")
@pytest.mark.description(
    "一行 skipped、写了原因。期望：<skipped> 的 message 就是那句原因，套件的 skipped 计数是 1、failures 是 0。"
    "失败会怎样：跳过显示成通过，或者只剩一个光秃秃的 skipped 让人不知道为什么没跑。")
def test_skip_keeps_the_reason(tmp_path):
    root = write(tmp_path, [row("a::c", status="skipped", layer="bdd-single",
                                skip_reason="手机不在 adb 上")])
    suite = root.find("./testsuite")
    assert suite.get("skipped") == "1" and suite.get("failures") == "0"
    assert suite.find("./testcase/skipped").get("message") == "手机不在 adb 上"


@pytest.mark.title("没拿到结果的那条写 NOT_RUN")
@pytest.mark.description(
    "一行 pending（用例声明了但这一轮没有结果）。期望：<skipped> 的 message 以 NOT_RUN 开头。"
    "失败会怎样：没跑的和跳过的混成一种灰色，谁也说不清是机器不在还是用例没写。")
def test_pending_is_not_run(tmp_path):
    root = write(tmp_path, [row("a::d", status="pending", layer="ui")])
    message = root.find("./testsuite/testcase/skipped").get("message")
    assert message.startswith("NOT_RUN"), "pending 要写成 NOT_RUN：%r" % message


@pytest.mark.title("零用例的套件自己进「未执行」，不进分母的绿色里")
@pytest.mark.description(
    "台账里有一个 n=0 的套件（本阶段没跑）和一个 n=0 的套件（压根没有用例）。"
    "期望：两条都写在名为「未执行」的 suite 里，message 分别说明是阶段未到还是没写用例。"
    "失败会怎样：这就是「457 里有 46 条恒跳过」那个形状——分母虚高，缺口看不见。")
def test_empty_suites_are_not_run(tmp_path):
    ledger = [
        {"id": "DEV-01", "name": "真机应答", "n": 0, "state": "scope", "stage": "pre-release"},
        {"id": "XXX-01", "name": "没人写的套件", "n": 0, "state": "gap", "stage": ""},
    ]
    root = write(tmp_path, [row("a::e")], ledger=ledger)
    suite = [s for s in root.findall("./testsuite") if s.get("name") == "未执行"][0]
    messages = [c.find("skipped").get("message") for c in suite.findall("testcase")]
    assert len(messages) == 2 and all(m.startswith("NOT_RUN") for m in messages), messages
    assert any("本阶段未执行" in m for m in messages), "阶段未到的要说清是哪一档"
    assert any("还没有用例" in m for m in messages), "真缺用例的要说清是缺用例"