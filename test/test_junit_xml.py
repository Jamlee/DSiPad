# JUnit XML 怎么写。离线用例：喂几行假的合并结果，断言 XML 里「没跑」和「跑了没过」分得开。
#
# 为什么要有：CI、IDE 和任何统计脚本读的是 XML，读不懂我们控制台打的那段字。两者混成一个
# 状态，最坏的形状是「红的一路绿灯合并」。所以这里有三种写法各一条：失败、跳过（带原因）、
# 声明了但这一轮没有结果（NOT_RUN）。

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


def write(tmp_path, rows):
    path = tmp_path / "junit.xml"
    testresults.write_junit(rows, path=path, level="pre-commit")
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